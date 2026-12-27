package com.hyperdm.app.features.cloud

import com.hyperdm.app.settings.SafeJson
import com.hyperdm.downloads.cloud.CloudProvider
import com.hyperdm.storage.cloud.CloudTokenRecord
import com.hyperdm.storage.cloud.CloudTokenStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Fixed Google OAuth 2.0 endpoints used by [DriveAuthHelper]. These are compile-time constants so
 * no user- or caller-supplied URL is ever contacted (H4: mock HTTP fixtures only in tests; live
 * OAuth is not exercised in this build).
 */
object DriveOAuthEndpoints {
    /** Google authorization endpoint opened in a Custom Tab / browser tab. */
    const val AUTHORIZATION_ENDPOINT: String = "https://accounts.google.com/o/oauth2/v2/auth"

    /** Google token endpoint for authorization-code exchange and refresh-token exchange. */
    const val TOKEN_ENDPOINT: String = "https://oauth2.googleapis.com/token"
}

/**
 * Immutable Google Drive OAuth configuration.
 *
 * The client ID is injected by the integrator (BuildConfig / resource / constructor) — no client
 * ID, client secret or refresh token is hardcoded in this class. The redirect URI is the app's
 * registered custom-scheme (or https app-link) callback; see the W12-04 handoff report for the
 * manifest intent-filter placeholder text.
 *
 * [toString] redacts both values so the configuration cannot leak into logs.
 */
data class DriveAuthConfig(
    val clientId: String,
    val redirectUri: String,
) {
    init {
        require(clientId.isNotBlank()) { "Drive OAuth client ID must not be blank" }
        require(clientId.length <= MAX_CLIENT_ID_LENGTH) { "Drive OAuth client ID is too long" }
        require(clientId.none { it.isWhitespace() || it.isISOControl() }) {
            "Drive OAuth client ID must not contain whitespace or control characters"
        }
        require(isValidRedirectUri(redirectUri)) {
            "Drive OAuth redirect URI must be an absolute custom-scheme reverse-domain or https URI without query or fragment"
        }
    }

    override fun toString(): String = "DriveAuthConfig(clientId=<redacted>, redirectUri=<redacted>)"

    companion object {
        private const val MAX_CLIENT_ID_LENGTH = 512
    }
}

/**
 * One HTTP request issued by [DriveAuthHelper]. [url] is always one of [DriveOAuthEndpoints]'
 * constants, but it is still redacted from [toString] along with the form [body] (which carries
 * the authorization code, PKCE verifier or refresh token). Headers never include tokens: the
 * helper uses a public client with PKCE and sends no `Authorization` header.
 */
class DriveHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
) {
    override fun toString(): String =
        "DriveHttpRequest(method=$method, url=<redacted>, headerKeys=${headers.keys.sorted()}, hasBody=${body != null})"
}

/**
 * Raw HTTP response from [DriveAuthTransport]. [body] may contain OAuth tokens, so [toString]
 * redacts it; the helper never places the raw body in a state, outcome or error.
 */
class DriveHttpResponse(
    val statusCode: Int,
    val body: String,
) {
    override fun toString(): String = "DriveHttpResponse(statusCode=$statusCode, body=<redacted>)"
}

/**
 * Injectable HTTP transport seam. The production adapter is a small OkHttp/HttpURLConnection
 * wrapper that is only allowed to call [DriveOAuthEndpoints]; tests inject a deterministic fake
 * that returns canned JSON (including malformed bodies) without any network access.
 */
interface DriveAuthTransport {
    /** Executes [request] and returns its status/body, or throws on transport failure. */
    suspend fun execute(request: DriveHttpRequest): DriveHttpResponse
}

/**
 * Token holder handed to/from [DriveTokenStore]. All token material is secret: [toString]
 * redacts the access token, the refresh token, every scope URI and the account label.
 */
data class DriveStoredTokens(
    val accessToken: String,
    val refreshToken: String? = null,
    val tokenType: String = "Bearer",
    val expiresAtEpochMillis: Long,
    val obtainedAtEpochMillis: Long,
    val scopes: List<String> = emptyList(),
    val accountLabel: String? = null,
    val blockedReason: String? = null,
) {
    /** True when a non-blank refresh credential is stored. */
    val hasRefreshToken: Boolean get() = refreshToken?.isNotBlank() == true

    override fun toString(): String =
        "DriveStoredTokens(tokenType=$tokenType, expiresAtEpochMillis=$expiresAtEpochMillis, " +
            "obtainedAtEpochMillis=$obtainedAtEpochMillis, scopeCount=${scopes.size}, " +
            "hasRefreshToken=$hasRefreshToken, hasAccountLabel=${accountLabel != null}, " +
            "hasBlockedReason=${blockedReason != null}, accessToken=<redacted>, " +
            "refreshToken=${if (refreshToken != null) "<redacted>" else "null"})"
}

/**
 * Secure token-store port used by [DriveAuthHelper]. Production adapts W12-02's
 * [CloudTokenStore] through [CloudTokenStoreDriveTokenStore]; tests use an in-memory fake.
 * Token material crosses this seam only and is never logged.
 */
interface DriveTokenStore {
    /** Returns the stored Drive tokens, or `null` when no readable record exists. */
    suspend fun load(): DriveStoredTokens?

    /** Replaces the stored Drive tokens (clears any previous blocked marker). */
    suspend fun save(tokens: DriveStoredTokens)

    /** Removes the stored Drive tokens (sign-out / revocation). */
    suspend fun clear()
}

/**
 * Adapts W12-02's encrypted [CloudTokenStore] to [DriveTokenStore] for the `google_drive`
 * provider. The store's primary constructor is pure JVM; persistence/encryption stay inside it.
 * Saves go through [CloudTokenStore.update] so an existing account label is preserved and a fresh
 * authorization clears any previous blocked marker. Exceptions (for example Keystore failures)
 * propagate to [DriveAuthHelper], which maps them to [DriveAuthFailure.SECURE_STORAGE_ERROR].
 */
class CloudTokenStoreDriveTokenStore(
    private val store: CloudTokenStore,
) : DriveTokenStore {

    override suspend fun load(): DriveStoredTokens? {
        val record = store.load(CloudProvider.GOOGLE_DRIVE) ?: return null
        return DriveStoredTokens(
            accessToken = record.accessToken,
            refreshToken = record.refreshToken,
            tokenType = record.tokenType,
            expiresAtEpochMillis = record.expiresAtEpochMillis,
            obtainedAtEpochMillis = record.obtainedAtEpochMillis,
            scopes = record.scopes,
            accountLabel = record.accountLabel,
            blockedReason = record.blockedReason,
        )
    }

    override suspend fun save(tokens: DriveStoredTokens) {
        store.update(CloudProvider.GOOGLE_DRIVE) { existing ->
            CloudTokenRecord(
                provider = CloudProvider.GOOGLE_DRIVE,
                accessToken = tokens.accessToken,
                refreshToken = tokens.refreshToken?.takeIf { it.isNotBlank() },
                tokenType = tokens.tokenType,
                expiresAtEpochMillis = tokens.expiresAtEpochMillis,
                obtainedAtEpochMillis = tokens.obtainedAtEpochMillis,
                scopes = tokens.scopes,
                accountLabel = tokens.accountLabel ?: existing?.accountLabel,
                blockedReason = null,
            )
        }
    }

    override suspend fun clear() {
        store.remove(CloudProvider.GOOGLE_DRIVE)
    }
}

/**
 * Pure-Kotlin Google Drive OAuth 2.0 authorization-code + PKCE helper (2.11.3).
 *
 * ## Flow
 * 1. [authorize] creates a single-use PKCE `code_verifier` (S256 challenge) and CSRF `state`
 *    nonce, moves [state] to [DriveAuthState.Authorizing], invokes the caller's `openBrowser`
 *    callback with the fixed-endpoint authorization URL, then moves to
 *    [DriveAuthState.AwaitingCallback] and suspends.
 * 2. The Activity forwards the redirect intent to [handleRedirectUri]. The helper matches the
 *    configured redirect URI, validates `state` (constant-time), maps `error` (for example
 *    `access_denied`), rejects a missing `code`, moves to [DriveAuthState.ExchangingCode], posts
 *    the code + verifier to [DriveOAuthEndpoints.TOKEN_ENDPOINT] through [transport], validates
 *    the token response and saves the tokens through [tokenStore] only. The outcome completes
 *    the suspended [authorize] call.
 * 3. [restore] derives the state from the token store ([Authorized], [Expired], [Revoked]/
 *    [Failed] when blocked, or [Idle]).
 * 4. [refreshSession] exchanges the stored refresh token at the fixed token endpoint. Refresh
 *    failures that mean "revoked" clear the stored tokens and enter [Revoked]; network/storage
 *    failures keep the stored tokens for a retry; owner-disabled, quota and blocked-account
 *    conditions are typed [DriveAuthFailure]s with `promptsSignIn = false`.
 *
 * ## Privacy
 * Tokens, authorization codes, PKCE verifiers and raw URLs are never logged and never stored in
 * [state] or [DriveAuthOutcome]; every holder's [toString] redacts them. The helper emits no log
 * calls at all. The token endpoint is fixed (no user-supplied URL), and no client secret is used
 * (public installed-app client with PKCE).
 *
 * ## Live-service status (H4)
 * Only mock HTTP fixtures exercise this code; live Google OAuth/Drive behaviour is unverified.
 *
 * @param clock injectable wall-clock source in epoch milliseconds (used for token expiry).
 * @param expirySkewMillis grace window before the recorded deadline during which the access
 *   token is already treated as expired (default 30 seconds, matching W12-02). Must be >= 0.
 * @param randomBytes injectable cryptographically secure random source for PKCE/state material.
 */
class DriveAuthHelper(
    private val config: DriveAuthConfig,
    private val transport: DriveAuthTransport,
    private val tokenStore: DriveTokenStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val expirySkewMillis: Long = DEFAULT_EXPIRY_SKEW_MILLIS,
    private val randomBytes: (Int) -> ByteArray = ::secureRandomBytes,
) {
    init {
        require(expirySkewMillis >= 0L) { "Drive token expiry skew must not be negative" }
    }

    private val stateMutex = Mutex()
    private val refreshMutex = Mutex()

    private val _state = MutableStateFlow<DriveAuthState>(DriveAuthState.Idle)

    /** Observable auth state machine; see [DriveAuthState]. */
    val state: StateFlow<DriveAuthState> = _state.asStateFlow()

    private class PendingAuthorization(
        val stateNonce: String,
        val codeVerifier: String,
        val codeChallenge: String,
        val outcome: CompletableDeferred<DriveAuthOutcome>,
    )

    private var pending: PendingAuthorization? = null

    // region Authorization

    /**
     * Starts the authorization-code + PKCE flow. [openBrowser] is invoked once with the
     * authorization URL (open it in a Custom Tab / browser tab) and may throw if no browser can
     * handle it, which becomes [DriveAuthFailure.BROWSER_UNAVAILABLE].
     *
     * Suspends until [handleRedirectUri] (or [cancelAuthorization]/[signOut]/a superseding
     * [authorize]) completes the pending request, then returns the typed outcome. Cancelling the
     * calling coroutine does not discard the pending request: a redirect arriving later is still
     * validated and its tokens stored, and [state] stays accurate.
     */
    suspend fun authorize(openBrowser: (String) -> Unit): DriveAuthOutcome {
        val verifier = createCodeVerifier(randomBytes)
        val challenge = createCodeChallenge(verifier)
        val nonce = createStateNonce(randomBytes)
        val pendingAuth = PendingAuthorization(
            stateNonce = nonce,
            codeVerifier = verifier,
            codeChallenge = challenge,
            outcome = CompletableDeferred(),
        )
        val superseded: PendingAuthorization?
        stateMutex.withLock {
            superseded = pending
            pending = pendingAuth
            _state.value = DriveAuthState.Authorizing(
                stateNonce = nonce,
                codeChallenge = challenge,
                codeVerifier = verifier,
            )
        }
        superseded?.outcome?.complete(DriveAuthOutcome.Failed(DriveAuthFailure.CANCELLED))

        try {
            openBrowser(buildAuthorizationUrl(config, nonce, challenge))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val outcome = DriveAuthOutcome.Failed(DriveAuthFailure.BROWSER_UNAVAILABLE)
            clearPendingIfCurrent(pendingAuth)
            stateMutex.withLock {
                _state.value = DriveAuthState.Failed(
                    DriveAuthFailure.BROWSER_UNAVAILABLE,
                )
            }
            pendingAuth.outcome.complete(outcome)
            return outcome
        }

        stateMutex.withLock {
            if (pending === pendingAuth) {
                _state.value = DriveAuthState.AwaitingCallback(
                    stateNonce = nonce,
                    codeChallenge = challenge,
                )
            }
        }
        return pendingAuth.outcome.await()
    }

    /**
     * Handles the redirect URI delivered to the Activity (`onCreate` / `onNewIntent`).
     *
     * Returns `true` when [uri] targets the configured redirect URI and was consumed (valid or
     * not — a failed callback still completes the pending [authorize] with a typed failure).
     * Returns `false` for unrelated URIs so the Activity can ignore them without changing state.
     * A stale callback that arrives while no authorization is pending never overwrites an active
     * session; it only reports [DriveAuthState.Failed] with [DriveAuthFailure.STATE_MISMATCH]
     * when the helper is [DriveAuthState.Idle].
     */
    suspend fun handleRedirectUri(uri: String?): Boolean {
        if (uri == null) return false
        val callback = matchRedirectCallback(uri) ?: return false
        val params = callback.params
        val pendingAuth = stateMutex.withLock {
            val current = pending
            if (current == null) {
                if (_state.value is DriveAuthState.Idle) {
                    _state.value = DriveAuthState.Failed(DriveAuthFailure.STATE_MISMATCH)
                }
                null
            } else {
                pending = null
                current
            }
        } ?: return true

        if (params == null) {
            return failPending(pendingAuth, DriveAuthFailure.INVALID_RESPONSE)
        }
        val returnedState = params["state"]
        if (returnedState == null || !constantTimeEquals(returnedState, pendingAuth.stateNonce)) {
            return failPending(pendingAuth, DriveAuthFailure.STATE_MISMATCH)
        }
        val errorCode = params["error"]?.trim()?.takeIf { it.isNotEmpty() }
        if (errorCode != null) {
            return failPending(pendingAuth, mapCallbackError(errorCode))
        }
        val code = params["code"]?.takeIf { it.isNotBlank() }
        if (code == null) {
            return failPending(pendingAuth, DriveAuthFailure.MISSING_CODE)
        }

        stateMutex.withLock { _state.value = DriveAuthState.ExchangingCode }
        val outcome = exchangeAuthorizationCode(code, pendingAuth.codeVerifier)
        val terminalState = when (outcome) {
            is DriveAuthOutcome.Authorized -> DriveAuthState.Authorized(
                expiresAtEpochMillis = outcome.expiresAtEpochMillis,
                scopes = outcome.scopes,
                hasRefreshToken = outcome.hasRefreshToken,
                accountLabel = outcome.accountLabel,
            )
            is DriveAuthOutcome.Failed -> DriveAuthState.Failed(
                reason = outcome.reason,
                retryable = outcome.retryable,
                promptsSignIn = outcome.promptsSignIn,
            )
        }
        stateMutex.withLock { _state.value = terminalState }
        pendingAuth.outcome.complete(outcome)
        return true
    }

    /**
     * Cancels an in-flight authorization (for example when the user backs out of the Custom Tab):
     * the pending [authorize] returns [DriveAuthFailure.CANCELLED] and [state] returns to
     * [DriveAuthState.Idle]. Does nothing when no authorization is pending.
     */
    suspend fun cancelAuthorization() {
        val cancelled = stateMutex.withLock {
            val current = pending
            pending = null
            if (current != null) {
                _state.value = DriveAuthState.Idle
            }
            current
        }
        cancelled?.outcome?.complete(DriveAuthOutcome.Failed(DriveAuthFailure.CANCELLED))
    }

    // endregion

    // region Session state and refresh

    /**
     * Loads the stored Drive tokens and derives the corresponding [DriveAuthState]: [Idle] when
     * none exist, [Failed] `ACCOUNT_BLOCKED` for a blocked record, [Failed] `INSUFFICIENT_SCOPE`
     * when the recorded scopes miss the fixed Drive read scope, [Expired] when the token is
     * expired (see [expirySkewMillis]) and [Authorized] otherwise. Storage failures become
     * [DriveAuthFailure.SECURE_STORAGE_ERROR].
     */
    suspend fun restore(): DriveAuthState {
        val stored = try {
            tokenStore.load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return setState(DriveAuthState.Failed(DriveAuthFailure.SECURE_STORAGE_ERROR))
        }
        return setState(deriveStoredState(stored))
    }

    /**
     * Refreshes the stored session using its refresh token at the fixed token endpoint.
     *
     * - Success -> [DriveAuthState.Authorized] / [DriveAuthOutcome.Authorized] with
     *   `refreshed = true`; a rotated refresh token replaces the old one and an omitted
     *   `refresh_token` preserves the stored one.
     * - `invalid_grant` (revoked/expired refresh token) -> stored tokens are cleared and the
     *   result is [DriveAuthState.Revoked] / [DriveAuthFailure.REVOKED].
     * - Missing session or refresh token -> [DriveAuthFailure.SIGN_IN_REQUIRED] with
     *   [DriveAuthState.Expired] (`canRefresh = false`) when a session exists.
     * - Network/server/rate/quota/storage errors keep the stored tokens and return the typed
     *   failure so the caller can retry; owner-disabled/quota/blocked failures are never mapped
     *   to a sign-in prompt.
     */
    suspend fun refreshSession(): DriveAuthOutcome = refreshMutex.withLock {
        val stored = try {
            tokenStore.load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withLock failSession(DriveAuthFailure.SECURE_STORAGE_ERROR)
        }
        if (stored == null) {
            setState(DriveAuthState.Idle)
            return@withLock DriveAuthOutcome.Failed(DriveAuthFailure.SIGN_IN_REQUIRED)
        }
        if (stored.blockedReason != null) {
            return@withLock failSession(DriveAuthFailure.ACCOUNT_BLOCKED)
        }
        val refreshToken = stored.refreshToken?.takeIf { it.isNotBlank() }
        if (refreshToken == null) {
            setState(DriveAuthState.Expired(canRefresh = false))
            return@withLock DriveAuthOutcome.Failed(DriveAuthFailure.SIGN_IN_REQUIRED)
        }

        stateMutex.withLock { _state.value = DriveAuthState.Refreshing }
        val request = DriveHttpRequest(
            method = "POST",
            url = DriveOAuthEndpoints.TOKEN_ENDPOINT,
            headers = FORM_HEADERS,
            body = buildForm(
                "grant_type" to "refresh_token",
                "refresh_token" to refreshToken,
                "client_id" to config.clientId,
            ),
        )
        val response = executeTransport(request)
            ?: return@withLock failSession(DriveAuthFailure.NETWORK_ERROR)
        val now = clock()
        when (val parsed = parseTokenResponse(response, now, TokenGrant.REFRESH)) {
            is TokenParseResult.Failure -> {
                if (parsed.reason == DriveAuthFailure.REVOKED) {
                    clearStoredSafely()
                    setState(DriveAuthState.Revoked)
                    DriveAuthOutcome.Failed(DriveAuthFailure.REVOKED)
                } else if (parsed.reason == DriveAuthFailure.INSUFFICIENT_SCOPE) {
                    clearStoredSafely()
                    failSession(DriveAuthFailure.INSUFFICIENT_SCOPE)
                } else {
                    failSession(parsed.reason)
                }
            }
            is TokenParseResult.Success -> {
                val scopes = resolveScopes(parsed.scopes, stored.scopes)
                if (scopes == null) {
                    clearStoredSafely()
                    return@withLock failSession(DriveAuthFailure.INSUFFICIENT_SCOPE)
                }
                val updated = DriveStoredTokens(
                    accessToken = parsed.accessToken,
                    refreshToken = parsed.refreshToken ?: refreshToken,
                    tokenType = parsed.tokenType,
                    expiresAtEpochMillis = parsed.expiresAtEpochMillis,
                    obtainedAtEpochMillis = now,
                    scopes = scopes,
                    accountLabel = stored.accountLabel,
                    blockedReason = null,
                )
                if (!saveStoredSafely(updated)) {
                    return@withLock failSession(DriveAuthFailure.SECURE_STORAGE_ERROR)
                }
                val outcome = DriveAuthOutcome.Authorized(
                    expiresAtEpochMillis = updated.expiresAtEpochMillis,
                    scopes = updated.scopes,
                    hasRefreshToken = updated.hasRefreshToken,
                    accountLabel = updated.accountLabel,
                    refreshed = true,
                )
                setState(
                    DriveAuthState.Authorized(
                        expiresAtEpochMillis = outcome.expiresAtEpochMillis,
                        scopes = outcome.scopes,
                        hasRefreshToken = outcome.hasRefreshToken,
                        accountLabel = outcome.accountLabel,
                    ),
                )
                outcome
            }
        }
    }

    /**
     * Signs out locally: cancels any pending authorization, deletes the stored ciphertext through
     * [tokenStore] and returns [state] to [DriveAuthState.Idle]. Server-side revocation at Google
     * is not performed (H4: no live Google calls); the user can revoke the app in their Google
     * Account. A storage failure becomes [DriveAuthState.Failed] `SECURE_STORAGE_ERROR`.
     */
    suspend fun signOut() {
        val cancelled = stateMutex.withLock {
            val current = pending
            pending = null
            current
        }
        cancelled?.outcome?.complete(DriveAuthOutcome.Failed(DriveAuthFailure.CANCELLED))
        val cleared = clearStoredSafely()
        stateMutex.withLock {
            _state.value = if (cleared) {
                DriveAuthState.Idle
            } else {
                DriveAuthState.Failed(DriveAuthFailure.SECURE_STORAGE_ERROR)
            }
        }
    }

    // endregion

    // region Internals

    private suspend fun exchangeAuthorizationCode(code: String, codeVerifier: String): DriveAuthOutcome {
        val request = DriveHttpRequest(
            method = "POST",
            url = DriveOAuthEndpoints.TOKEN_ENDPOINT,
            headers = FORM_HEADERS,
            body = buildForm(
                "grant_type" to "authorization_code",
                "code" to code,
                "code_verifier" to codeVerifier,
                "client_id" to config.clientId,
                "redirect_uri" to config.redirectUri,
            ),
        )
        val response = executeTransport(request)
            ?: return DriveAuthOutcome.Failed(DriveAuthFailure.NETWORK_ERROR)
        val now = clock()
        return when (val parsed = parseTokenResponse(response, now, TokenGrant.EXCHANGE)) {
            is TokenParseResult.Failure -> DriveAuthOutcome.Failed(parsed.reason)
            is TokenParseResult.Success -> {
                val existing = loadStoredSafely()
                val scopes = resolveScopes(parsed.scopes, existing?.scopes)
                    ?: return DriveAuthOutcome.Failed(DriveAuthFailure.INSUFFICIENT_SCOPE)
                val stored = DriveStoredTokens(
                    accessToken = parsed.accessToken,
                    refreshToken = parsed.refreshToken
                        ?: existing?.refreshToken?.takeIf { it.isNotBlank() },
                    tokenType = parsed.tokenType,
                    expiresAtEpochMillis = parsed.expiresAtEpochMillis,
                    obtainedAtEpochMillis = now,
                    scopes = scopes,
                    accountLabel = existing?.accountLabel,
                    blockedReason = null,
                )
                if (!saveStoredSafely(stored)) {
                    DriveAuthOutcome.Failed(DriveAuthFailure.SECURE_STORAGE_ERROR)
                } else {
                    DriveAuthOutcome.Authorized(
                        expiresAtEpochMillis = stored.expiresAtEpochMillis,
                        scopes = stored.scopes,
                        hasRefreshToken = stored.hasRefreshToken,
                        accountLabel = stored.accountLabel,
                        refreshed = false,
                    )
                }
            }
        }
    }

    private suspend fun failPending(
        pendingAuth: PendingAuthorization,
        reason: DriveAuthFailure,
    ): Boolean {
        val outcome = DriveAuthOutcome.Failed(reason)
        stateMutex.withLock {
            _state.value = DriveAuthState.Failed(
                reason = outcome.reason,
                retryable = outcome.retryable,
                promptsSignIn = outcome.promptsSignIn,
            )
        }
        pendingAuth.outcome.complete(outcome)
        return true
    }

    private suspend fun failSession(reason: DriveAuthFailure): DriveAuthOutcome {
        val outcome = DriveAuthOutcome.Failed(reason)
        setState(DriveAuthState.Failed(reason, outcome.retryable, outcome.promptsSignIn))
        return outcome
    }

    private suspend fun setState(state: DriveAuthState): DriveAuthState {
        stateMutex.withLock { _state.value = state }
        return state
    }

    private suspend fun clearPendingIfCurrent(pendingAuth: PendingAuthorization) {
        stateMutex.withLock {
            if (pending === pendingAuth) {
                pending = null
            }
        }
    }

    private fun deriveStoredState(stored: DriveStoredTokens?): DriveAuthState {
        if (stored == null) return DriveAuthState.Idle
        if (stored.blockedReason != null) return DriveAuthState.Failed(DriveAuthFailure.ACCOUNT_BLOCKED)
        if (stored.scopes.isNotEmpty() && !stored.scopes.containsAll(REQUIRED_SCOPES)) {
            return DriveAuthState.Failed(DriveAuthFailure.INSUFFICIENT_SCOPE)
        }
        if (isExpired(stored.expiresAtEpochMillis)) {
            return DriveAuthState.Expired(canRefresh = stored.hasRefreshToken)
        }
        return DriveAuthState.Authorized(
            expiresAtEpochMillis = stored.expiresAtEpochMillis,
            scopes = stored.scopes,
            hasRefreshToken = stored.hasRefreshToken,
            accountLabel = stored.accountLabel,
        )
    }

    private fun isExpired(expiresAtEpochMillis: Long): Boolean {
        if (expiresAtEpochMillis <= 0L) return true
        val now = clock()
        return now >= expiresAtEpochMillis - expirySkewMillis
    }

    private fun resolveScopes(
        responseScopes: List<String>?,
        existingScopes: List<String>?,
    ): List<String>? {
        if (responseScopes != null) {
            return if (responseScopes.containsAll(REQUIRED_SCOPES)) responseScopes else null
        }
        val existing = existingScopes?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }
        if (existing != null) {
            return if (existing.containsAll(REQUIRED_SCOPES)) existing else null
        }
        // OAuth 2.0 (RFC 6749 §5.1): an omitted `scope` means the granted scope equals the requested scope.
        return REQUIRED_SCOPES
    }

    private suspend fun executeTransport(request: DriveHttpRequest): DriveHttpResponse? = try {
        transport.execute(request)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun loadStoredSafely(): DriveStoredTokens? = try {
        tokenStore.load()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun saveStoredSafely(tokens: DriveStoredTokens): Boolean = try {
        tokenStore.save(tokens)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    private suspend fun clearStoredSafely(): Boolean = try {
        tokenStore.clear()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    private class RedirectCallback(val params: Map<String, String>?)

    private fun matchRedirectCallback(uri: String): RedirectCallback? {
        if (uri.isEmpty() || uri.length > MAX_CALLBACK_URI_LENGTH) return null
        if (!uri.startsWith(config.redirectUri)) return null
        val remainder = uri.substring(config.redirectUri.length)
        if (remainder.isEmpty()) return RedirectCallback(emptyMap())
        return when (remainder[0]) {
            '?' -> {
                val query = remainder.substring(1)
                if ('#' in query) RedirectCallback(null) else RedirectCallback(parseQuery(query))
            }
            '#' -> RedirectCallback(null)
            else -> null
        }
    }

    private enum class TokenGrant { EXCHANGE, REFRESH }

    private sealed interface TokenParseResult {
        data class Success(
            val accessToken: String,
            val refreshToken: String?,
            val tokenType: String,
            val expiresAtEpochMillis: Long,
            val scopes: List<String>?,
        ) : TokenParseResult

        data class Failure(val reason: DriveAuthFailure) : TokenParseResult
    }

    private fun parseTokenResponse(
        response: DriveHttpResponse,
        now: Long,
        grant: TokenGrant,
    ): TokenParseResult {
        if (response.statusCode !in 100..599) {
            return TokenParseResult.Failure(DriveAuthFailure.INVALID_RESPONSE)
        }
        val json = when (val result = SafeJson.parseResult(response.body)) {
            is SafeJson.Result.Success -> result.value as? Map<*, *>
            is SafeJson.Result.Failure -> null
        }
        val errorCode = (json?.get("error") as? String)?.trim()?.takeIf { it.isNotEmpty() }
        if (response.statusCode != 200) {
            val reason = if (errorCode != null) {
                mapTokenError(errorCode, grant, response.statusCode)
            } else {
                mapHttpStatus(response.statusCode)
            }
            return TokenParseResult.Failure(reason)
        }
        if (errorCode != null) {
            return TokenParseResult.Failure(mapTokenError(errorCode, grant, response.statusCode))
        }
        if (json == null) {
            return TokenParseResult.Failure(DriveAuthFailure.INVALID_RESPONSE)
        }
        val accessToken = (json["access_token"] as? String)
            ?.takeIf { it.isNotBlank() && it.length <= MAX_TOKEN_LENGTH }
            ?: return TokenParseResult.Failure(DriveAuthFailure.INVALID_RESPONSE)
        val tokenType = when (val raw = json["token_type"]) {
            null -> DEFAULT_TOKEN_TYPE
            is String -> raw.trim().takeIf {
                it.isNotEmpty() && it.length <= MAX_TOKEN_TYPE_LENGTH &&
                    it.none { ch -> ch.isWhitespace() || ch.isISOControl() }
            } ?: return TokenParseResult.Failure(DriveAuthFailure.INVALID_RESPONSE)
            else -> return TokenParseResult.Failure(DriveAuthFailure.INVALID_RESPONSE)
        }
        val expiresInSeconds = parseExpiresIn(json["expires_in"])
            ?: return TokenParseResult.Failure(DriveAuthFailure.INVALID_RESPONSE)
        val expiresAt = now + expiresInSeconds * 1000L
        val refreshToken = (json["refresh_token"] as? String)
            ?.takeIf { it.isNotBlank() && it.length <= MAX_TOKEN_LENGTH }
            ?: if (json["refresh_token"] == null || json["refresh_token"] is String) {
                null
            } else {
                return TokenParseResult.Failure(DriveAuthFailure.INVALID_RESPONSE)
            }
        val scopes: List<String>? = when (val rawScope = json["scope"]) {
            null -> null
            is String -> rawScope.split(' ').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            else -> return TokenParseResult.Failure(DriveAuthFailure.INVALID_RESPONSE)
        }
        return TokenParseResult.Success(
            accessToken = accessToken,
            refreshToken = refreshToken,
            tokenType = tokenType,
            expiresAtEpochMillis = expiresAt,
            scopes = scopes,
        )
    }

    private fun parseExpiresIn(value: Any?): Long? {
        val seconds = when (value) {
            is Long -> value
            is Int -> value.toLong()
            is Double -> if (value.isFinite() && value == Math.rint(value)) value.toLong() else null
            else -> null
        } ?: return null
        return if (seconds in 1..MAX_EXPIRES_IN_SECONDS) seconds else null
    }

    private fun mapCallbackError(code: String): DriveAuthFailure =
        when (code.trim().lowercase()) {
            "access_denied" -> DriveAuthFailure.ACCESS_DENIED
            "invalid_scope" -> DriveAuthFailure.INVALID_SCOPE
            "insufficient_scope", "insufficientpermissions", "insufficient_permissions" ->
                DriveAuthFailure.INSUFFICIENT_SCOPE
            "invalid_client", "unauthorized_client" -> DriveAuthFailure.INVALID_CLIENT
            in OWNER_DISABLED_CODES -> DriveAuthFailure.OWNER_DISABLED
            in QUOTA_CODES -> DriveAuthFailure.QUOTA_EXCEEDED
            in RATE_LIMIT_CODES -> DriveAuthFailure.RATE_LIMITED
            in ACCOUNT_BLOCKED_CODES -> DriveAuthFailure.ACCOUNT_BLOCKED
            "server_error", "temporarily_unavailable" -> DriveAuthFailure.SERVER_ERROR
            else -> DriveAuthFailure.INVALID_RESPONSE
        }

    private fun mapTokenError(code: String, grant: TokenGrant, statusCode: Int): DriveAuthFailure =
        when (code.trim().lowercase()) {
            "invalid_grant" -> if (grant == TokenGrant.REFRESH) {
                DriveAuthFailure.REVOKED
            } else {
                DriveAuthFailure.INVALID_GRANT
            }
            "invalid_client", "unauthorized_client" -> DriveAuthFailure.INVALID_CLIENT
            "invalid_scope" -> DriveAuthFailure.INVALID_SCOPE
            "insufficient_scope", "insufficientpermissions", "insufficient_permissions" ->
                DriveAuthFailure.INSUFFICIENT_SCOPE
            "access_denied" -> DriveAuthFailure.ACCESS_DENIED
            in OWNER_DISABLED_CODES -> DriveAuthFailure.OWNER_DISABLED
            in QUOTA_CODES -> DriveAuthFailure.QUOTA_EXCEEDED
            in RATE_LIMIT_CODES -> DriveAuthFailure.RATE_LIMITED
            in ACCOUNT_BLOCKED_CODES -> DriveAuthFailure.ACCOUNT_BLOCKED
            "server_error", "temporarily_unavailable", "internal_failure", "backend_error" ->
                DriveAuthFailure.SERVER_ERROR
            "invalid_request", "unsupported_grant_type", "redirect_uri_mismatch", "invalid_token" ->
                DriveAuthFailure.TOKEN_REJECTED
            else -> if (statusCode == 429) {
                DriveAuthFailure.RATE_LIMITED
            } else if (statusCode in 500..599 || statusCode == 408 || statusCode == 425) {
                DriveAuthFailure.SERVER_ERROR
            } else {
                DriveAuthFailure.TOKEN_REJECTED
            }
        }

    private fun mapHttpStatus(statusCode: Int): DriveAuthFailure = when (statusCode) {
        429 -> DriveAuthFailure.RATE_LIMITED
        408, 425 -> DriveAuthFailure.SERVER_ERROR
        401 -> DriveAuthFailure.INVALID_CLIENT
        in 500..599 -> DriveAuthFailure.SERVER_ERROR
        in 200..299, in 300..399 -> DriveAuthFailure.INVALID_RESPONSE
        in 400..499 -> DriveAuthFailure.TOKEN_REJECTED
        else -> DriveAuthFailure.INVALID_RESPONSE
    }

    // endregion

    companion object {
        /** Fixed Drive scope set requested by the helper (read-only access to Drive content). */
        val REQUIRED_SCOPES: List<String> = listOf("https://www.googleapis.com/auth/drive.readonly")

        /** Default grace window before the recorded deadline (30 seconds, matching W12-02). */
        const val DEFAULT_EXPIRY_SKEW_MILLIS: Long = 30_000L

        private const val DEFAULT_TOKEN_TYPE = "Bearer"
        private const val MAX_TOKEN_LENGTH = 64 * 1024
        private const val MAX_TOKEN_TYPE_LENGTH = 64
        private const val MAX_CALLBACK_URI_LENGTH = 8 * 1024
        private const val MAX_EXPIRES_IN_SECONDS = 10L * 365L * 24L * 3600L // 10 years
        private const val VERIFIER_BYTES = 32 // 43 Base64url characters (RFC 7636 minimum length)
        private const val STATE_BYTES = 16 // 128-bit CSRF nonce

        private val FORM_HEADERS: Map<String, String> = mapOf(
            "Content-Type" to "application/x-www-form-urlencoded",
            "Accept" to "application/json",
        )

        private val OWNER_DISABLED_CODES = setOf(
            "owner_disabled",
            "ownerdisabled",
            "fileownerdisabled",
            "file_owner_disabled",
            "ownerdisableddownloads",
        )

        private val QUOTA_CODES = setOf(
            "quota_exceeded",
            "quotaexceeded",
            "downloadquotaexceeded",
            "download_quota_exceeded",
            "storagequotaexceeded",
            "storage_quota_exceeded",
        )

        private val RATE_LIMIT_CODES = setOf(
            "rate_limit_exceeded",
            "ratelimitexceeded",
            "userratelimitexceeded",
            "too_many_requests",
        )

        private val ACCOUNT_BLOCKED_CODES = setOf(
            "account_blocked",
            "accountblocked",
            "account_disabled",
            "accountdisabled",
            "account_suspended",
            "accountsuspended",
        )

        private val SECURE_RANDOM: SecureRandom by lazy { SecureRandom() }

        private fun secureRandomBytes(size: Int): ByteArray =
            ByteArray(size).also { SECURE_RANDOM.nextBytes(it) }

        private fun createCodeVerifier(randomBytes: (Int) -> ByteArray): String =
            base64UrlNoPadding(randomBytes(VERIFIER_BYTES))

        private fun createCodeChallenge(verifier: String): String =
            base64UrlNoPadding(
                MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.UTF_8)),
            )

        private fun createStateNonce(randomBytes: (Int) -> ByteArray): String =
            base64UrlNoPadding(randomBytes(STATE_BYTES))

        private fun base64UrlNoPadding(bytes: ByteArray): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        private fun buildAuthorizationUrl(
            config: DriveAuthConfig,
            stateNonce: String,
            codeChallenge: String,
        ): String {
            val query = buildForm(
                "client_id" to config.clientId,
                "redirect_uri" to config.redirectUri,
                "response_type" to "code",
                "scope" to REQUIRED_SCOPES.joinToString(" "),
                "state" to stateNonce,
                "code_challenge" to codeChallenge,
                "code_challenge_method" to "S256",
                "access_type" to "offline",
                "prompt" to "consent",
            )
            return DriveOAuthEndpoints.AUTHORIZATION_ENDPOINT + "?" + query
        }

        private fun buildForm(vararg fields: Pair<String, String>): String =
            fields.joinToString("&") { (name, value) ->
                percentEncode(name) + "=" + percentEncode(value)
            }

        private fun percentEncode(value: String): String {
            val bytes = value.toByteArray(Charsets.UTF_8)
            val sb = StringBuilder(bytes.size * 3)
            for (byte in bytes) {
                val ch = byte.toInt() and 0xFF
                val c = ch.toChar()
                if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '.' || c == '_' || c == '~') {
                    sb.append(c)
                } else {
                    sb.append('%')
                    sb.append(HEX_DIGITS[(ch shr 4) and 0xF])
                    sb.append(HEX_DIGITS[ch and 0xF])
                }
            }
            return sb.toString()
        }

        private const val HEX_DIGITS = "0123456789ABCDEF"

        private fun parseQuery(query: String): Map<String, String>? {
            if (query.isEmpty()) return emptyMap()
            val result = LinkedHashMap<String, String>()
            for (part in query.split('&')) {
                if (part.isEmpty()) continue
                val eq = part.indexOf('=')
                val rawName = if (eq >= 0) part.substring(0, eq) else part
                val rawValue = if (eq >= 0) part.substring(eq + 1) else ""
                val name = percentDecode(rawName) ?: return null
                val value = percentDecode(rawValue) ?: return null
                // First occurrence wins so duplicate parameters cannot override `state`/`code`.
                if (name.isNotEmpty() && name !in result) {
                    result[name] = value
                }
            }
            return result
        }

        private fun percentDecode(value: String): String? {
            val out = ByteArrayOutputStream(value.length)
            var i = 0
            while (i < value.length) {
                val c = value[i]
                when {
                    c == '+' -> {
                        out.write(' '.code)
                        i++
                    }
                    c == '%' -> {
                        if (i + 2 >= value.length) return null
                        val hi = hexDigit(value[i + 1]) ?: return null
                        val lo = hexDigit(value[i + 2]) ?: return null
                        out.write((hi shl 4) or lo)
                        i += 3
                    }
                    c.code < 0x20 || c.code == 0x7F -> return null
                    else -> {
                        val codePoint = value.codePointAt(i)
                        val chunk = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8)
                        out.write(chunk)
                        i += Character.charCount(codePoint)
                    }
                }
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        }

        private fun hexDigit(c: Char): Int? = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> null
        }

        private fun constantTimeEquals(a: String, b: String): Boolean =
            MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }
}

private val REDIRECT_SCHEME_REGEX = Regex("^[a-z][a-z0-9+.-]*$")

/**
 * Validates the configured redirect URI: an absolute custom reverse-domain scheme URI (for example
 * `com.hyperdm.app:/oauth2redirect`) or an https URI, with no query, fragment or user-info.
 */
private fun isValidRedirectUri(uri: String): Boolean {
    if (uri.isEmpty() || uri.length > 2048) return false
    if (uri.any { it.isWhitespace() || it.isISOControl() }) return false
    if ('?' in uri || '#' in uri) return false
    val colon = uri.indexOf(':')
    if (colon <= 0) return false
    val scheme = uri.substring(0, colon)
    if (!REDIRECT_SCHEME_REGEX.matches(scheme)) return false
    val remainder = uri.substring(colon + 1)
    if (remainder.isEmpty()) return false
    val authorityAndPath = if (remainder.startsWith("//")) remainder.substring(2) else remainder
    if (authorityAndPath.isEmpty()) return false
    if ('@' in authorityAndPath.substringBefore('/')) return false
    return when (scheme) {
        "https" -> remainder.startsWith("//") && authorityAndPath.substringBefore('/').isNotBlank()
        "http", "javascript", "data", "file", "content" -> false
        // Custom reverse-domain scheme, e.g. com.hyperdm.app:/oauth2redirect
        else -> '.' in scheme
    }
}
