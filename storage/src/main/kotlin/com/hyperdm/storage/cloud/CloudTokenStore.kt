package com.hyperdm.storage.cloud

import android.content.Context
import com.hyperdm.core.security.SecretCipher
import com.hyperdm.downloads.cloud.CloudAuthState
import com.hyperdm.downloads.cloud.CloudError
import com.hyperdm.downloads.cloud.CloudProvider
import com.hyperdm.downloads.cloud.CloudResult
import com.hyperdm.downloads.cloud.CloudTokenProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Base64

/**
 * Encrypted, Keystore-backed persistence for cloud provider credentials
 * (2.11.1, 2.11.3, 2.11.5).
 *
 * Each provider has at most one stored record. The complete [CloudTokenRecord] payload (including
 * every token and provider secret) is serialized and passed through [cipher] before it reaches
 * [persistence]; no token material is ever written in plaintext, logged, or included in errors.
 * The production wiring uses [DataStoreCloudTokenPersistence] and `KeystoreSecretCipher`; tests
 * inject an in-memory [CloudTokenPersistence] and a fake [SecretCipher] so no Android Keystore is
 * touched on the JVM.
 *
 * ## Semantics
 * - [save] **replaces** the record for `record.provider` (a previously blocked record becomes
 *   usable unless the new record carries [CloudTokenRecord.blockedReason]). Use [update] for
 *   read-modify-write merging (for example token refresh that keeps scopes/account label).
 * - [load], [authState] and token access are honest about expiry: a record is expired when
 *   `expiresAtEpochMillis <= 0` or `now >= expiresAtEpochMillis - expirySkewMillis`. Expiry is
 *   never treated as forever-valid, including for MEGA.
 * - [signOut] / [remove] delete the ciphertext for a provider; [clearAll] deletes every cloud
 *   provider's ciphertext (and leaves unrelated preference keys untouched). A removed token cannot
 *   be recovered by the store.
 * - **Corruption policy:** if a stored payload cannot be decrypted (wrong/invalidated Keystore
 *   key, tampering, truncated payload) or fails to parse, the store never crashes and never returns
 *   partial plaintext. That provider derives as [CloudAuthState.SignedOut] (so the UI honestly asks
 *   for sign-in), [load] returns `null`, and token access returns [CloudError.SignInRequired]. The
 *   unreadable ciphertext is left in place (non-destructive) until the next [save], [update],
 *   [remove], [signOut] or [clearAll] overwrites or deletes it. Corruption is isolated per
 *   provider.
 * - **Backup posture:** with the production DataStore only ciphertext is stored in app-private
 *   preference storage; the Keystore key never leaves the device, so a restored ciphertext cannot
 *   be decrypted elsewhere and derives as signed out. No plaintext secret is ever backup-eligible.
 *
 * ## Concurrency
 * All suspend operations are safe to call from multiple coroutines. Mutations are serialized with
 * a [Mutex] and each persistence write is one atomic DataStore edit. [authStateFlow] and
 * [metadataFlow] emit on stored changes; the auth state is derived with [clock] at emission time.
 *
 * This class performs no network or OAuth calls; the interactive sign-in flow is owned by the app
 * layer and only saves/refreshes records through this store.
 *
 * @param clock wall-clock time source in epoch milliseconds, injectable for tests.
 * @param expirySkewMillis grace window before the recorded deadline during which the token is
 *   already treated as expired (default 30 seconds). Must be non-negative.
 */
class CloudTokenStore(
    private val persistence: CloudTokenPersistence,
    private val cipher: SecretCipher,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val expirySkewMillis: Long = DEFAULT_EXPIRY_SKEW_MILLIS,
) : CloudTokenProvider {

    init {
        require(expirySkewMillis >= 0L) { "Cloud token expiry skew must not be negative" }
    }

    /**
     * Production constructor backed by the app's Preferences DataStore. [cipher] should be a
     * `KeystoreSecretCipher` with a cloud-specific alias so cloud credentials use their own key.
     */
    constructor(
        context: Context,
        cipher: SecretCipher,
        clock: () -> Long = { System.currentTimeMillis() },
        expirySkewMillis: Long = DEFAULT_EXPIRY_SKEW_MILLIS,
    ) : this(
        persistence = DataStoreCloudTokenPersistence(context),
        cipher = cipher,
        clock = clock,
        expirySkewMillis = expirySkewMillis,
    )

    private val mutationMutex = Mutex()

    // region CloudTokenProvider

    /**
     * Derives the honest auth state from the stored record without exposing token material.
     *
     * Mapping: no readable record (absent or undecryptable) -> [CloudAuthState.SignedOut];
     * non-null [CloudTokenRecord.blockedReason] -> [CloudAuthState.Blocked]; expired (see class
     * KDoc) -> [CloudAuthState.Expired] with `canRefresh = true` only when a non-blank refresh
     * token is stored; otherwise [CloudAuthState.TokenPresent] with the recorded expiry and scopes.
     */
    override suspend fun authState(provider: CloudProvider): CloudAuthState =
        deriveAuthState(provider, load(provider))

    // endregion

    // region Observation

    /**
     * Observes the provider's derived auth state. Emits on every stored change and on collection
     * (using the store's injected [clock] at emission time); it does not wake up on its own when
     * wall-clock time passes.
     */
    fun authStateFlow(provider: CloudProvider): Flow<CloudAuthState> =
        persistence.observe().map { ciphertexts -> deriveAuthState(provider, decodeStored(provider, ciphertexts)) }

    /**
     * Observes non-secret metadata for the provider, or `null` when there is no readable record.
     */
    fun metadataFlow(provider: CloudProvider): Flow<CloudTokenMetadata?> =
        persistence.observe().map { ciphertexts ->
            metadataFor(provider, decodeStored(provider, ciphertexts))
        }

    // endregion

    // region Records

    /**
     * Loads and decrypts the stored record for [provider], or `null` when absent or unreadable
     * (see the corruption policy in the class KDoc).
     *
     * The returned record contains secret token material. Never log it or pass it to diagnostics.
     */
    suspend fun load(provider: CloudProvider): CloudTokenRecord? =
        decodeStored(provider, persistence.readAll())

    /**
     * Non-secret metadata for [provider], or `null` when no readable record is stored.
     */
    suspend fun metadata(provider: CloudProvider): CloudTokenMetadata? =
        metadataFor(provider, load(provider))

    /**
     * Encrypts and stores [record], replacing any record previously stored for [record.provider].
     * Throws if the cipher cannot encrypt (for example a Keystore failure); the previous record is
     * left untouched in that case.
     */
    suspend fun save(record: CloudTokenRecord) {
        mutationMutex.withLock {
            persistence.write(record.provider, encryptRecord(record))
        }
    }

    /**
     * Atomically performs a read-modify-write for [provider]. [transform] receives the current
     * readable record (`null` when absent or unreadable) and returns the replacement record, or
     * `null` to remove the stored ciphertext. Returns the record that was stored, or `null` when
     * the entry was removed. The returned record contains secrets; never log it.
     *
     * @throws IllegalArgumentException if the transform returns a record for a different provider.
     */
    suspend fun update(
        provider: CloudProvider,
        transform: (CloudTokenRecord?) -> CloudTokenRecord?,
    ): CloudTokenRecord? = mutationMutex.withLock {
        val current = decodeStored(provider, persistence.readAll())
        val updated = transform(current)
        if (updated == null) {
            persistence.remove(provider)
            null
        } else {
            require(updated.provider == provider) {
                "Cloud token update must keep the requested provider"
            }
            persistence.write(provider, encryptRecord(updated))
            updated
        }
    }

    /**
     * Marks an existing readable record for [provider] as blocked with a short non-secret
     * [reason] (for example a provider-reported account block) and returns `true`. Returns `false`
     * (and stores nothing) when no readable record is stored.
     */
    suspend fun markBlocked(provider: CloudProvider, reason: String): Boolean {
        require(reason.isNotBlank()) { "Cloud token blocked reason must not be blank" }
        return mutationMutex.withLock {
            val current = decodeStored(provider, persistence.readAll()) ?: return@withLock false
            persistence.write(provider, encryptRecord(current.copy(blockedReason = reason)))
            true
        }
    }

    // endregion

    // region Clearing

    /**
     * Removes the stored ciphertext for [provider]. The token cannot be recovered afterward.
     */
    suspend fun remove(provider: CloudProvider) {
        mutationMutex.withLock {
            persistence.remove(provider)
        }
    }

    /**
     * Sign-out alias for [remove]: deletes the provider's ciphertext so the token cannot be
     * recovered, and subsequent state derives as [CloudAuthState.SignedOut].
     */
    suspend fun signOut(provider: CloudProvider) {
        remove(provider)
    }

    /**
     * Removes every stored cloud provider ciphertext (all providers, one atomic operation).
     * Unrelated preferences in the backing store are untouched.
     */
    suspend fun clearAll() {
        mutationMutex.withLock {
            persistence.clearAll()
        }
    }

    // endregion

    // region Token access

    /**
     * Returns the usable access token for [provider] wrapped in [CloudResult], or an honest typed
     * failure: absent/unreadable -> [CloudError.SignInRequired]; blocked ->
     * [CloudError.AccountBlocked]; expired with a refresh credential ->
     * [CloudError.SessionExpired] with `refreshAvailable = true`; expired without a refresh
     * credential -> [CloudError.SignInRequired] (matching the W12-01 error mapping honesty rule).
     *
     * The success value contains a secret; only [CloudAccessToken.toString] is safe for logs.
     */
    suspend fun accessToken(provider: CloudProvider): CloudResult<CloudAccessToken> {
        val record = load(provider)
            ?: return CloudResult.Failure(CloudError.SignInRequired(provider = provider))
        if (record.isBlocked) {
            return CloudResult.Failure(CloudError.AccountBlocked(provider = provider))
        }
        if (isExpired(record)) {
            return CloudResult.Failure(expiredError(provider, record))
        }
        return CloudResult.Success(
            CloudAccessToken(
                provider = provider,
                accessToken = record.accessToken,
                tokenType = record.tokenType,
                expiresAtEpochMillis = record.expiresAtEpochMillis,
            ),
        )
    }

    /**
     * Returns the stored refresh credential for [provider]. A refresh credential stays usable
     * while the access token is expired (that is its purpose); an absent/blank credential,
     * absent/unreadable record or unrefreshable session returns [CloudError.SignInRequired]; a
     * blocked account returns [CloudError.AccountBlocked].
     *
     * The success value is a secret; only [CloudRefreshToken.toString] is safe for logs.
     */
    suspend fun refreshToken(provider: CloudProvider): CloudResult<CloudRefreshToken> {
        val record = load(provider)
            ?: return CloudResult.Failure(CloudError.SignInRequired(provider = provider))
        if (record.isBlocked) {
            return CloudResult.Failure(CloudError.AccountBlocked(provider = provider))
        }
        val refresh = record.refreshToken?.takeIf { it.isNotBlank() }
            ?: return CloudResult.Failure(CloudError.SignInRequired(provider = provider))
        return CloudResult.Success(CloudRefreshToken(provider = provider, refreshToken = refresh))
    }

    /**
     * Returns a provider-specific opaque secret stored in [CloudTokenRecord.extraSecrets] for a
     * usable session. Absent/unreadable record or expired unrefreshable session ->
     * [CloudError.SignInRequired]; blocked -> [CloudError.AccountBlocked]; expired with refresh ->
     * [CloudError.SessionExpired]; session usable but key absent -> [CloudError.NotFound].
     *
     * The success value is a secret; only [CloudSecretValue.toString] is safe for logs.
     */
    suspend fun providerSecret(provider: CloudProvider, key: String): CloudResult<CloudSecretValue> {
        val record = load(provider)
            ?: return CloudResult.Failure(CloudError.SignInRequired(provider = provider))
        if (record.isBlocked) {
            return CloudResult.Failure(CloudError.AccountBlocked(provider = provider))
        }
        if (isExpired(record)) {
            return CloudResult.Failure(expiredError(provider, record))
        }
        val value = record.extraSecrets[key]
            ?: return CloudResult.Failure(CloudError.NotFound(provider = provider))
        return CloudResult.Success(CloudSecretValue(key = key, value = value))
    }

    // endregion

    // region Internals

    private fun encryptRecord(record: CloudTokenRecord): String =
        cipher.encrypt(CloudTokenCodec.encode(record))

    private fun decodeStored(provider: CloudProvider, ciphertexts: Map<CloudProvider, String>): CloudTokenRecord? {
        val ciphertext = ciphertexts[provider] ?: return null
        val payload = try {
            cipher.decrypt(ciphertext)
        } catch (e: Exception) {
            // Wrong/invalidated key or tampering. Never propagate, never expose partial plaintext.
            return null
        }
        val record = try {
            CloudTokenCodec.decode(payload)
        } catch (e: Exception) {
            return null
        }
        return if (record.provider == provider) record else null
    }

    private fun deriveAuthState(provider: CloudProvider, record: CloudTokenRecord?): CloudAuthState {
        if (record == null) return CloudAuthState.SignedOut(provider)
        if (record.isBlocked) return CloudAuthState.Blocked(provider)
        if (isExpired(record)) {
            return CloudAuthState.Expired(provider, canRefresh = record.hasRefreshToken)
        }
        return CloudAuthState.TokenPresent(
            provider = provider,
            expiresAtEpochMillis = record.expiresAtEpochMillis,
            scopes = record.scopes,
        )
    }

    private fun metadataFor(provider: CloudProvider, record: CloudTokenRecord?): CloudTokenMetadata? {
        if (record == null) return null
        return CloudTokenMetadata(
            provider = provider,
            authState = deriveAuthState(provider, record),
            accountLabel = record.accountLabel,
            expiresAtEpochMillis = record.expiresAtEpochMillis,
            obtainedAtEpochMillis = record.obtainedAtEpochMillis,
            scopes = record.scopes,
            tokenType = record.tokenType,
            hasRefreshToken = record.hasRefreshToken,
            blockedReason = record.blockedReason,
        )
    }

    private fun isExpired(record: CloudTokenRecord): Boolean {
        val expiresAt = record.expiresAtEpochMillis
        if (expiresAt <= 0L) return true
        val now = clock()
        // Both operands are non-negative here, so the subtraction cannot overflow.
        return now >= expiresAt - expirySkewMillis
    }

    private fun expiredError(provider: CloudProvider, record: CloudTokenRecord): CloudError =
        if (record.hasRefreshToken) {
            CloudError.SessionExpired(provider = provider, refreshAvailable = true)
        } else {
            CloudError.SignInRequired(provider = provider)
        }

    // endregion

    companion object {
        /** Default grace window applied before the recorded deadline (30 seconds). */
        const val DEFAULT_EXPIRY_SKEW_MILLIS: Long = 30_000L
    }
}

/**
 * Versioned, delimiter-safe codec for [CloudTokenRecord]. Every string field is Base64-encoded
 * so separators, newlines and control characters in token values cannot corrupt the layout. This
 * is an internal detail of [CloudTokenStore]; the encoded payload is always encrypted before it
 * is persisted.
 */
internal object CloudTokenCodec {

    private const val HEADER = "hyperdm-cloud-token-v1"
    private const val NULL_SENTINEL = "-"
    private const val ITEM_SEPARATOR = ","
    private const val KV_SEPARATOR = ":"
    private const val FIELD_SEPARATOR = "\n"

    private val EXPECTED_FIELDS = setOf(
        "provider",
        "accessToken",
        "refreshToken",
        "tokenType",
        "expiresAtEpochMillis",
        "obtainedAtEpochMillis",
        "scopes",
        "accountLabel",
        "blockedReason",
        "extraSecrets",
    )

    fun encode(record: CloudTokenRecord): String = buildString {
        append(HEADER).append(FIELD_SEPARATOR)
        append("provider=").append(record.provider.name).append(FIELD_SEPARATOR)
        append("accessToken=").append(encodeString(record.accessToken)).append(FIELD_SEPARATOR)
        append("refreshToken=").append(encodeOptional(record.refreshToken)).append(FIELD_SEPARATOR)
        append("tokenType=").append(encodeString(record.tokenType)).append(FIELD_SEPARATOR)
        append("expiresAtEpochMillis=").append(record.expiresAtEpochMillis).append(FIELD_SEPARATOR)
        append("obtainedAtEpochMillis=").append(record.obtainedAtEpochMillis).append(FIELD_SEPARATOR)
        append("scopes=").append(record.scopes.joinToString(ITEM_SEPARATOR) { encodeString(it) })
            .append(FIELD_SEPARATOR)
        append("accountLabel=").append(encodeOptional(record.accountLabel)).append(FIELD_SEPARATOR)
        append("blockedReason=").append(encodeOptional(record.blockedReason)).append(FIELD_SEPARATOR)
        append("extraSecrets=").append(
            record.extraSecrets.entries.joinToString(ITEM_SEPARATOR) { (key, value) ->
                encodeString(key) + KV_SEPARATOR + encodeString(value)
            },
        )
    }

    fun decode(payload: String): CloudTokenRecord {
        val lines = payload.split(FIELD_SEPARATOR)
        require(lines.firstOrNull() == HEADER) { "Unsupported cloud token payload" }
        val fields = HashMap<String, String>(EXPECTED_FIELDS.size)
        for (line in lines.drop(1)) {
            if (line.isEmpty()) continue
            val separator = line.indexOf('=')
            require(separator > 0) { "Malformed cloud token field" }
            val name = line.substring(0, separator)
            val value = line.substring(separator + 1)
            require(fields.put(name, value) == null) { "Duplicate cloud token field" }
        }
        require(fields.keys == EXPECTED_FIELDS) { "Unexpected cloud token fields" }

        val providerName = fields.getValue("provider")
        val provider = CloudProvider.entries.firstOrNull { it.name == providerName }
            ?: throw IllegalArgumentException("Unknown cloud provider")
        val expiresAt = fields.getValue("expiresAtEpochMillis").toLongOrNull()
            ?: throw IllegalArgumentException("Malformed cloud token expiry")
        val obtainedAt = fields.getValue("obtainedAtEpochMillis").toLongOrNull()
            ?: throw IllegalArgumentException("Malformed cloud token obtained time")

        return CloudTokenRecord(
            provider = provider,
            accessToken = decodeRequired(fields.getValue("accessToken")),
            refreshToken = decodeOptional(fields.getValue("refreshToken")),
            tokenType = decodeRequired(fields.getValue("tokenType")),
            expiresAtEpochMillis = expiresAt,
            obtainedAtEpochMillis = obtainedAt,
            scopes = decodeList(fields.getValue("scopes")),
            accountLabel = decodeOptional(fields.getValue("accountLabel")),
            blockedReason = decodeOptional(fields.getValue("blockedReason")),
            extraSecrets = decodeMap(fields.getValue("extraSecrets")),
        )
    }

    private fun encodeString(value: String): String =
        Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun encodeOptional(value: String?): String =
        if (value == null) NULL_SENTINEL else encodeString(value)

    private fun decodeRequired(value: String): String {
        require(value != NULL_SENTINEL) { "Missing required cloud token field" }
        return String(Base64.getDecoder().decode(value), Charsets.UTF_8)
    }

    private fun decodeOptional(value: String): String? =
        if (value == NULL_SENTINEL) null else String(Base64.getDecoder().decode(value), Charsets.UTF_8)

    private fun decodeList(value: String): List<String> {
        if (value.isEmpty()) return emptyList()
        return value.split(ITEM_SEPARATOR).map { decodeRequired(it) }
    }

    private fun decodeMap(value: String): Map<String, String> {
        if (value.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (item in value.split(ITEM_SEPARATOR)) {
            val separator = item.indexOf(KV_SEPARATOR)
            require(separator > 0 && separator < item.length - 1) { "Malformed cloud token extra secret" }
            val key = decodeRequired(item.substring(0, separator))
            val secret = decodeRequired(item.substring(separator + 1))
            require(result.put(key, secret) == null) { "Duplicate cloud token extra secret key" }
        }
        return result
    }
}
