package com.hyperdm.app.features.cloud

/**
 * Typed failure reason for the Google Drive OAuth authorization-code flow (2.11.3).
 *
 * [retryable] says whether retrying the same operation can succeed without the user changing
 * anything; [promptsSignIn] is true only when the honest remedy is (re)authorizing with Google.
 * File-owner-disabled, quota, rate-limit and blocked-account conditions carry
 * `promptsSignIn = false`, so they are never presented as "sign in again" (matching the W12-01
 * cloud honesty rules).
 *
 * No failure carries token material, authorization codes, raw URLs or provider response bodies;
 * only the enum constant name leaves this object.
 */
enum class DriveAuthFailure(
    val retryable: Boolean,
    val promptsSignIn: Boolean,
) {
    /** The user declined consent, or Google answered `access_denied` for the authorization request. */
    ACCESS_DENIED(retryable = true, promptsSignIn = true),

    /** The callback's `state` was missing or did not match the pending authorization (CSRF guard). */
    STATE_MISMATCH(retryable = true, promptsSignIn = false),

    /** The callback carried neither an authorization code nor an error. */
    MISSING_CODE(retryable = true, promptsSignIn = false),

    /** A callback or token response was structurally invalid (malformed JSON, wrong field types). */
    INVALID_RESPONSE(retryable = true, promptsSignIn = false),

    /** The HTTP transport threw before a response was received. */
    NETWORK_ERROR(retryable = true, promptsSignIn = false),

    /** The token endpoint answered with a temporary server-side failure. */
    SERVER_ERROR(retryable = true, promptsSignIn = false),

    /** Google rate limited the token request. */
    RATE_LIMITED(retryable = true, promptsSignIn = false),

    /** Google reported a download/storage quota exhaustion; signing in again cannot fix it. */
    QUOTA_EXCEEDED(retryable = true, promptsSignIn = false),

    /** The encrypted token store failed to read/write; the session state is unknown/unchanged. */
    SECURE_STORAGE_ERROR(retryable = true, promptsSignIn = false),

    /** The Custom Tab / browser could not be opened to start authorization. */
    BROWSER_UNAVAILABLE(retryable = true, promptsSignIn = false),

    /** A pending authorization was superseded, cancelled by the user, or the flow was left. */
    CANCELLED(retryable = true, promptsSignIn = false),

    /** The token endpoint rejected the request with an unclassified 4xx error. */
    TOKEN_REJECTED(retryable = false, promptsSignIn = false),

    /** No usable session/refresh credential is stored; the user must authorize. */
    SIGN_IN_REQUIRED(retryable = false, promptsSignIn = true),

    /** The authorization code was rejected (`invalid_grant` during the code exchange). */
    INVALID_GRANT(retryable = false, promptsSignIn = true),

    /** The stored refresh token was revoked or expired (`invalid_grant` during refresh); tokens cleared. */
    REVOKED(retryable = false, promptsSignIn = true),

    /** The granted OAuth scopes do not cover the fixed Drive read scope required by the app. */
    INSUFFICIENT_SCOPE(retryable = false, promptsSignIn = true),

    /** The app's OAuth client/scope configuration was rejected (`invalid_scope`). */
    INVALID_SCOPE(retryable = false, promptsSignIn = false),

    /** The OAuth client ID / redirect URI pair was rejected (`invalid_client`/`unauthorized_client`). */
    INVALID_CLIENT(retryable = false, promptsSignIn = false),

    /** The file owner disabled downloads; this is a per-file restriction, never a sign-in prompt. */
    OWNER_DISABLED(retryable = false, promptsSignIn = false),

    /** Google disabled/suspended the account; signing in again does not lift the block. */
    ACCOUNT_BLOCKED(retryable = false, promptsSignIn = false),
}

/**
 * State machine snapshot of [DriveAuthHelper] (2.11.3).
 *
 * No state carries access tokens, refresh tokens, authorization codes or raw URLs:
 * - [Authorizing] and [AwaitingCallback] hold the PKCE/CSRF material for the in-flight request and
 *   redact it from [toString];
 * - [Authorized] exposes only expiry/scopes/has-refresh/label-presence metadata;
 * - [Failed] carries a typed [DriveAuthFailure] plus retry/sign-in flags.
 */
sealed interface DriveAuthState {
    /** No authorization in progress and no loaded session. */
    data object Idle : DriveAuthState

    /** The authorization request is being handed to the browser (PKCE verifier/challenge + state). */
    data class Authorizing(
        val stateNonce: String,
        val codeChallenge: String,
        val codeVerifier: String,
    ) : DriveAuthState {
        override fun toString(): String =
            "Authorizing(stateNonce=<redacted>, codeChallenge=<redacted>, codeVerifier=<redacted>)"
    }

    /** The browser was launched and the helper is waiting for the redirect callback. */
    data class AwaitingCallback(
        val stateNonce: String,
        val codeChallenge: String,
    ) : DriveAuthState {
        override fun toString(): String =
            "AwaitingCallback(stateNonce=<redacted>, codeChallenge=<redacted>)"
    }

    /** The callback was accepted and the code is being exchanged at the fixed token endpoint. */
    data object ExchangingCode : DriveAuthState

    /** A usable session is stored. Token values are intentionally absent from this state. */
    data class Authorized(
        val expiresAtEpochMillis: Long,
        val scopes: List<String>,
        val hasRefreshToken: Boolean,
        val accountLabel: String? = null,
    ) : DriveAuthState {
        override fun toString(): String =
            "Authorized(expiresAtEpochMillis=$expiresAtEpochMillis, scopeCount=${scopes.size}, " +
                "hasRefreshToken=$hasRefreshToken, hasAccountLabel=${accountLabel != null})"
    }

    /** A refresh-token exchange is in flight. */
    data object Refreshing : DriveAuthState

    /** The stored access token is expired; [canRefresh] says whether a refresh token is stored. */
    data class Expired(val canRefresh: Boolean) : DriveAuthState

    /** Google revoked the stored session; its tokens were cleared and the user must authorize again. */
    data object Revoked : DriveAuthState

    /** The last operation failed with a typed [reason]. */
    data class Failed(
        val reason: DriveAuthFailure,
        val retryable: Boolean = reason.retryable,
        val promptsSignIn: Boolean = reason.promptsSignIn,
    ) : DriveAuthState
}

/** Result of [DriveAuthHelper.authorize] and [DriveAuthHelper.refreshSession]. */
sealed interface DriveAuthOutcome {
    /** Whether retrying the same operation can succeed without the user changing anything. */
    val retryable: Boolean

    /** True only when the honest remedy is (re)authorizing with Google. */
    val promptsSignIn: Boolean

    /** A session is stored (freshly authorized or refreshed). Token values are never exposed here. */
    data class Authorized(
        val expiresAtEpochMillis: Long,
        val scopes: List<String>,
        val hasRefreshToken: Boolean,
        val accountLabel: String? = null,
        val refreshed: Boolean = false,
    ) : DriveAuthOutcome {
        override val retryable: Boolean get() = false
        override val promptsSignIn: Boolean get() = false

        override fun toString(): String =
            "Authorized(expiresAtEpochMillis=$expiresAtEpochMillis, scopeCount=${scopes.size}, " +
                "hasRefreshToken=$hasRefreshToken, hasAccountLabel=${accountLabel != null}, " +
                "refreshed=$refreshed)"
    }

    /** The operation failed; [reason] is typed and never contains token/URL/body material. */
    data class Failed(
        val reason: DriveAuthFailure,
        override val retryable: Boolean = reason.retryable,
        override val promptsSignIn: Boolean = reason.promptsSignIn,
    ) : DriveAuthOutcome
}
