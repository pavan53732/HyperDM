package com.hyperdm.storage.cloud

import com.hyperdm.downloads.cloud.CloudAuthState
import com.hyperdm.downloads.cloud.CloudProvider
import kotlinx.coroutines.flow.Flow

/**
 * Encrypted cloud provider credential record stored by [CloudTokenStore].
 *
 * All token material ([accessToken], [refreshToken], every value in [extraSecrets]) is stored only
 * inside the `SecretCipher`-encrypted payload; nothing here is ever written to DataStore or a file
 * as plaintext, and the generated [toString] redacts every secret value. Do not log instances of
 * this class or pass them to diagnostics.
 *
 * Expiry policy: [expiresAtEpochMillis] is a finite wall-clock deadline. A non-positive value
 * (`<= 0`) is treated as already expired (malformed or unknown expiry is never treated as a
 * forever-valid token). This applies to every provider, including MEGA; a MEGA session must be
 * saved with a finite deadline chosen by the MEGA auth flow.
 *
 * Blocked policy: [blockedReason] is `null` for a usable record. Any non-null reason marks the
 * provider account as blocked (e.g. a provider-reported account block); [CloudAuthState.Blocked]
 * is derived from it and token access is refused. [blockedReason] is a short non-secret provider
 * code/description and must never contain token material or personal data.
 */
data class CloudTokenRecord(
    val provider: CloudProvider,
    /** OAuth access token or provider session token. Secret: never log. */
    val accessToken: String,
    /** OAuth refresh token or provider refresh/session-continuation credential. Secret: never log. */
    val refreshToken: String? = null,
    /** Authorization scheme for [accessToken], e.g. `Bearer`. Non-secret. */
    val tokenType: String = DEFAULT_TOKEN_TYPE,
    /**
     * Wall-clock expiry in epoch milliseconds. Values `<= 0` are treated as expired by
     * [CloudTokenStore] (never as forever-valid).
     */
    val expiresAtEpochMillis: Long,
    /** Wall-clock time the token was obtained, in epoch milliseconds. */
    val obtainedAtEpochMillis: Long,
    /** Provider scope ids granted to the token. Non-secret. */
    val scopes: List<String> = emptyList(),
    /** Non-secret display label for the signed-in account (for example an account name). */
    val accountLabel: String? = null,
    /** Non-null when the provider account is blocked, suspended or disabled. */
    val blockedReason: String? = null,
    /**
     * Provider-specific opaque secret values keyed by a non-secret key name (for example a MEGA
     * session token). Keys are identifiers; every value is a secret and is redacted from
     * [toString] and encrypted at rest.
     */
    val extraSecrets: Map<String, String> = emptyMap(),
) {
    init {
        require(accessToken.isNotBlank()) { "Cloud access token must not be blank" }
        require(tokenType.isNotBlank()) { "Cloud token type must not be blank" }
        require(scopes.none { it.isBlank() }) { "Cloud token scopes must not contain blank entries" }
        require(accountLabel == null || accountLabel.isNotBlank()) {
            "Cloud token account label must be null or non-blank"
        }
        require(blockedReason == null || blockedReason.isNotBlank()) {
            "Cloud token blocked reason must be null or non-blank"
        }
        require(extraSecrets.keys.none { it.isBlank() }) {
            "Cloud token extra secret keys must not be blank"
        }
        require(extraSecrets.values.none { it.isBlank() }) {
            "Cloud token extra secret values must not be blank"
        }
    }

    /** True when [blockedReason] marks the provider account as blocked. */
    val isBlocked: Boolean get() = blockedReason != null

    /** True when a non-blank refresh credential is stored. */
    val hasRefreshToken: Boolean get() = refreshToken?.isNotBlank() == true

    override fun toString(): String =
        "CloudTokenRecord(provider=$provider, tokenType=$tokenType, " +
            "expiresAtEpochMillis=$expiresAtEpochMillis, obtainedAtEpochMillis=$obtainedAtEpochMillis, " +
            "scopes=$scopes, hasAccountLabel=${accountLabel != null}, blockedReason=$blockedReason, " +
            "accessToken=<redacted>, refreshToken=${if (refreshToken != null) "<redacted>" else "null"}, " +
            "extraSecretKeys=${extraSecrets.keys.sorted()})"

    companion object {
        const val DEFAULT_TOKEN_TYPE = "Bearer"
    }
}

/**
 * Non-secret metadata for a stored cloud token, safe to hand to UI and logs.
 *
 * Never contains access tokens, refresh tokens or provider secrets. [authState] is derived at the
 * time the metadata was created using the store's clock and expiry skew.
 */
data class CloudTokenMetadata(
    val provider: CloudProvider,
    val authState: CloudAuthState,
    val accountLabel: String?,
    val expiresAtEpochMillis: Long?,
    val obtainedAtEpochMillis: Long?,
    val scopes: List<String>,
    val tokenType: String?,
    val hasRefreshToken: Boolean,
    val blockedReason: String?,
) {
    override fun toString(): String =
        "CloudTokenMetadata(provider=$provider, authState=$authState, expiresAtEpochMillis=$expiresAtEpochMillis, " +
            "obtainedAtEpochMillis=$obtainedAtEpochMillis, scopes=$scopes, tokenType=$tokenType, " +
            "hasRefreshToken=$hasRefreshToken, hasAccountLabel=${accountLabel != null}, " +
            "blockedReason=$blockedReason)"
}

/**
 * Result of a successful token access through [CloudTokenStore.accessToken].
 *
 * The token value is secret: [toString] redacts it. Callers must never log the instance or put the
 * value in an error, URL, analytics field or crash report.
 */
data class CloudAccessToken(
    val provider: CloudProvider,
    val accessToken: String,
    val tokenType: String,
    val expiresAtEpochMillis: Long,
) {
    override fun toString(): String =
        "CloudAccessToken(provider=$provider, tokenType=$tokenType, " +
            "expiresAtEpochMillis=$expiresAtEpochMillis, accessToken=<redacted>)"
}

/**
 * Result of a successful refresh-credential access through [CloudTokenStore.refreshToken].
 * The value is secret; [toString] redacts it.
 */
data class CloudRefreshToken(
    val provider: CloudProvider,
    val refreshToken: String,
) {
    override fun toString(): String =
        "CloudRefreshToken(provider=$provider, refreshToken=<redacted>)"
}

/**
 * Result of a successful provider-specific secret lookup through [CloudTokenStore.providerSecret].
 * The value is secret; [toString] redacts it. [key] is the non-secret lookup key.
 */
data class CloudSecretValue(
    val key: String,
    val value: String,
) {
    override fun toString(): String = "CloudSecretValue(key=$key, value=<redacted>)"
}

/**
 * Storage seam used by [CloudTokenStore] to persist encrypted token payloads. Implementations only
 * ever see ciphertext produced by `SecretCipher`; plaintext records never reach this layer.
 *
 * The production implementation is [DataStoreCloudTokenPersistence]; tests use an in-memory
 * implementation (or a real JVM Preferences DataStore) over the same contract.
 */
interface CloudTokenPersistence {
    /** Returns the stored ciphertext for every provider that currently has one. */
    suspend fun readAll(): Map<CloudProvider, String>

    /** Atomically stores [ciphertext] for [provider], replacing any previous value. */
    suspend fun write(provider: CloudProvider, ciphertext: String)

    /** Atomically removes any stored ciphertext for [provider]. */
    suspend fun remove(provider: CloudProvider)

    /** Atomically removes stored ciphertext for every cloud provider. */
    suspend fun clearAll()

    /** Emits the stored ciphertext map on every change. */
    fun observe(): Flow<Map<CloudProvider, String>>
}
