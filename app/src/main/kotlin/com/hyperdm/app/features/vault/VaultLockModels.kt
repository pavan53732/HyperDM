package com.hyperdm.app.features.vault

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Vault lock models, ports and result types (catalog 2.13.1, ticket W13-03).
 *
 * Everything in this file is plain Kotlin/JVM: no Android framework types, so the lock state
 * machine ([VaultLockManager]) can be unit-tested on a bare JVM and later reused by W13-06's
 * `VaultViewModel` and W13-08's autofill unlock prompt.
 *
 * Secret hygiene: PINs, PIN salts and PIN hashes are never placed in a state, event, result or
 * `toString()` output. [VaultLockConfig] keeps the verifier but redacts it in `toString()`.
 */

/** How the vault was unlocked in the current session. */
enum class VaultUnlockMethod {
    /** The user typed the vault PIN. */
    PIN,

    /** The user passed the device biometric prompt via [BiometricAuthenticator]. */
    BIOMETRIC,
}

/** Why a candidate PIN was rejected by [VaultPinPolicy]. */
enum class VaultPinPolicyViolation {
    TOO_SHORT,
    TOO_LONG,
    NON_DIGIT,
    TRIVIAL,
}

/**
 * PIN length/content policy.
 *
 * Defaults: 4 to 12 ASCII digits, trivial-PIN rejection **off** so a user can pick e.g. `1234`
 * unless the product turns [rejectTrivialPins] on (W13-06 may expose this in onboarding).
 * "Trivial" means all digits identical (`1111`) or a strictly consecutive run (`1234`, `4321`).
 * Only digits `0`-`9` are accepted; any other character (spaces, symbols, non-ASCII digits) is
 * [VaultPinPolicyViolation.NON_DIGIT].
 */
data class VaultPinPolicy(
    val minLength: Int = DEFAULT_MIN_LENGTH,
    val maxLength: Int = DEFAULT_MAX_LENGTH,
    val rejectTrivialPins: Boolean = false,
) {
    init {
        require(minLength >= 1) { "minLength must be >= 1" }
        require(maxLength >= minLength) { "maxLength must be >= minLength" }
    }

    /**
     * Returns the first violated rule, or `null` when [pin] satisfies the policy.
     * Length is checked before characters, characters before triviality.
     */
    fun validate(pin: String): VaultPinPolicyViolation? {
        if (pin.length < minLength) return VaultPinPolicyViolation.TOO_SHORT
        if (pin.length > maxLength) return VaultPinPolicyViolation.TOO_LONG
        if (!pin.all { it in '0'..'9' }) return VaultPinPolicyViolation.NON_DIGIT
        if (rejectTrivialPins && isTrivial(pin)) return VaultPinPolicyViolation.TRIVIAL
        return null
    }

    private fun isTrivial(pin: String): Boolean {
        if (pin.length < 2) return true
        if (pin.all { it == pin.first() }) return true
        var ascending = true
        var descending = true
        for (index in 1 until pin.length) {
            val previous = pin[index - 1]
            val current = pin[index]
            if (current - previous != 1) ascending = false
            if (previous - current != 1) descending = false
        }
        return ascending || descending
    }

    companion object {
        const val DEFAULT_MIN_LENGTH = 4
        const val DEFAULT_MAX_LENGTH = 12
        val DEFAULT = VaultPinPolicy()
    }
}

/**
 * Persistent, non-secret lock configuration plus the salted PIN verifier.
 *
 * Persisted by [VaultLockStore]. The PIN itself is never stored; [pinHashBase64] is
 * PBKDF2-HMAC-SHA256([pinSaltBase64], [pinHashIterations]) and only serves for constant-time
 * verification. [toString] intentionally redacts the salt and hash so accidental logging cannot
 * leak the verifier.
 *
 * [autoLockTimeoutMillis] is `null` for "Never" (only ever chosen explicitly); otherwise the
 * elapsed background time before the session locks. [lockoutUntilEpochMillis] and
 * [failedPinAttempts] are persisted so killing the process cannot bypass lockout backoff.
 */
data class VaultLockConfig(
    val pinEnabled: Boolean = false,
    val pinSaltBase64: String? = null,
    val pinHashBase64: String? = null,
    val pinHashIterations: Int = Pbkdf2VaultPinHasher.DEFAULT_ITERATIONS,
    val biometricEnabled: Boolean = false,
    val failedPinAttempts: Int = 0,
    val lockoutUntilEpochMillis: Long? = null,
    val lockoutStage: Int = 0,
    val autoLockTimeoutMillis: Long? = VaultLockManager.DEFAULT_AUTO_LOCK_TIMEOUT_MILLIS,
) {
    /** True when at least one unlock method protects the vault. */
    val hasAnyLock: Boolean
        get() = pinEnabled || biometricEnabled

    /**
     * Drops an unusable PIN verifier (enabled flag without salt/hash) so a corrupt store cannot
     * leave the vault permanently un-unlockable while claiming a PIN is set.
     */
    internal fun sanitized(): VaultLockConfig {
        if (!pinEnabled) {
            return if (pinSaltBase64 == null && pinHashBase64 == null) {
                this
            } else {
                copy(pinSaltBase64 = null, pinHashBase64 = null)
            }
        }
        val salt = pinSaltBase64
        val hash = pinHashBase64
        if (salt.isNullOrEmpty() || hash.isNullOrEmpty()) {
            return copy(pinEnabled = false, pinSaltBase64 = null, pinHashBase64 = null)
        }
        return copy(
            failedPinAttempts = failedPinAttempts.coerceAtLeast(0),
            lockoutStage = lockoutStage.coerceAtLeast(0),
        )
    }

    override fun toString(): String =
        "VaultLockConfig(pinEnabled=$pinEnabled, biometricEnabled=$biometricEnabled, " +
            "failedPinAttempts=$failedPinAttempts, lockoutUntilEpochMillis=$lockoutUntilEpochMillis, " +
            "lockoutStage=$lockoutStage, autoLockTimeoutMillis=$autoLockTimeoutMillis, " +
            "verifier=[redacted])"
}

/**
 * Persistence port for [VaultLockConfig]. Synchronous by design so the state machine stays
 * deterministic; the recommended Android binding is [SharedPreferencesVaultLockStore] (small
 * key/value record written with `commit()`).
 *
 * The manager calls [save] on every state-changing mutation and [clear] when the last lock method
 * is removed.
 */
interface VaultLockStore {
    /** Returns the persisted config, or `null` when no lock has ever been configured. */
    fun load(): VaultLockConfig?

    /** Persists [config], replacing any previous record. */
    fun save(config: VaultLockConfig)

    /** Removes the persisted config (vault returns to [VaultLockState.Uninitialized]). */
    fun clear()
}

/**
 * Immutable snapshot of the vault lock state, exposed by [VaultLockManager.state].
 *
 * - [Uninitialized]: no PIN and no biometric are configured; the vault is not protected and W13-06
 *   decides whether to show onboarding.
 * - [Locked]: a PIN and/or biometric lock is configured and the vault requires authentication.
 *   The vault always starts here after process death, even if it was unlocked before.
 * - [Unlocked]: an authenticated session exists. [backgroundedAtEpochMillis] is non-null while the
 *   app is in the background; if the elapsed time reaches [autoLockTimeoutMillis] the manager
 *   transitions to [Locked].
 */
sealed interface VaultLockState {
    data object Uninitialized : VaultLockState

    data class Locked(
        val pinEnabled: Boolean,
        val biometricEnabled: Boolean,
        /** Consecutive wrong PINs since the last success; `0` while a lockout is active. */
        val failedAttempts: Int,
        /** Epoch millis until which every unlock method is blocked, or `null` when not locked out. */
        val lockoutUntilEpochMillis: Long?,
        /** Background auto-lock timeout; `null` means "Never". */
        val autoLockTimeoutMillis: Long?,
    ) : VaultLockState

    data class Unlocked(
        val method: VaultUnlockMethod,
        val unlockedAtEpochMillis: Long,
        val pinEnabled: Boolean,
        val biometricEnabled: Boolean,
        val autoLockTimeoutMillis: Long?,
        val backgroundedAtEpochMillis: Long?,
    ) : VaultLockState
}

/**
 * Typed outcome of every [VaultLockManager] operation. No variant carries a PIN or verifier value.
 */
sealed interface VaultLockResult {
    /** Configuration change applied (set/change/remove PIN, enable/disable biometric, timeout). */
    data object Success : VaultLockResult

    /** Vault is now unlocked. */
    data class Unlocked(
        val method: VaultUnlockMethod,
        val unlockedAtEpochMillis: Long,
    ) : VaultLockResult

    /** Wrong PIN; [remainingAttempts] more failures before lockout begins (always >= 1). */
    data class IncorrectPin(val remainingAttempts: Int) : VaultLockResult

    /** Every unlock method (PIN and biometric) is blocked until [untilEpochMillis]. */
    data class LockedOut(val untilEpochMillis: Long) : VaultLockResult

    /** Candidate PIN rejected by [VaultPinPolicy]; no attempt is counted. */
    data class PinPolicyViolation(val reason: VaultPinPolicyViolation) : VaultLockResult

    /** `setPin` was called but a PIN already exists; use `changePin(currentPin, newPin)`. */
    data object PinAlreadyConfigured : VaultLockResult

    /** The operation needs a configured PIN and none is set. */
    data object PinNotConfigured : VaultLockResult

    /** The vault has a lock and is locked; unlock first to change lock configuration. */
    data object VaultUnlockedRequired : VaultLockResult

    /** No lock is configured at all ([VaultLockState.Uninitialized]). */
    data object NotInitialized : VaultLockResult

    /** Biometric unlock was requested but the user has not enabled it. */
    data object BiometricNotEnabled : VaultLockResult

    /** No biometric authenticator is bound, or the device reports biometrics unavailable. */
    data object BiometricUnavailable : VaultLockResult

    /** The biometric prompt returned a failure or error; PIN remains available. */
    data object BiometricFailed : VaultLockResult

    /** The user dismissed the biometric prompt; PIN remains available. */
    data object BiometricCanceled : VaultLockResult
}

/**
 * Outcome of a device biometric prompt. Deliberately carries no biometric data.
 */
sealed interface BiometricResult {
    data object Succeeded : BiometricResult
    data object Failed : BiometricResult
    data object Canceled : BiometricResult
    data object Error : BiometricResult
    data object Unavailable : BiometricResult
}

/**
 * Narrow port over the platform biometric prompt.
 *
 * `androidx.biometric` is not a dependency of `:app` yet; the Captain binds a `:app` adapter
 * (snippet in `W13-03-report.md`) that wraps `BiometricPrompt` / `BiometricManager` and maps its
 * callbacks to [BiometricResult]. Tests use fakes. [isAvailable] must be cheap and synchronous;
 * [authenticate] shows the system prompt and suspends until the user responds.
 */
interface BiometricAuthenticator {
    /** True when the device has usable biometric hardware with at least one enrollment. */
    fun isAvailable(): Boolean

    /** Shows the system biometric prompt and returns its mapped outcome. */
    suspend fun authenticate(): BiometricResult
}

/**
 * Salted PIN verifier primitive. The production implementation is [Pbkdf2VaultPinHasher];
 * tests may inject a faster hasher, but the default keeps PBKDF2-HMAC-SHA256.
 */
interface VaultPinHasher {
    /** Iteration count used when creating a new verifier. */
    val iterations: Int

    /** Generates a fresh random salt, Base64-encoded. */
    fun newSalt(): String

    /** Returns Base64(PBKDF2-HMAC-SHA256([pin], Base64(salt), [iterations])). */
    fun hash(pin: String, saltBase64: String, iterations: Int): String

    /** Constant-time verification of [pin] against a stored hash. Never throws on corrupt input. */
    fun verify(pin: String, saltBase64: String, expectedHashBase64: String, iterations: Int): Boolean
}

/**
 * PBKDF2-HMAC-SHA256 PIN verifier using `javax.crypto.SecretKeyFactory`, available on both the
 * JVM and Android API 26+ (minSdk 26).
 *
 * Defaults: 120,000 iterations, 16-byte per-install random salt from [SecureRandom], 256-bit
 * derived key. Verification recomputes the hash and compares with `MessageDigest.isEqual`, which
 * is constant-time for equal-length digests. The PIN is never logged or persisted.
 */
class Pbkdf2VaultPinHasher(
    override val iterations: Int = DEFAULT_ITERATIONS,
    private val saltBytes: Int = DEFAULT_SALT_BYTES,
    private val keyLengthBits: Int = DEFAULT_KEY_LENGTH_BITS,
) : VaultPinHasher {
    init {
        require(iterations >= 1) { "iterations must be >= 1" }
        require(saltBytes >= 8) { "saltBytes must be >= 8" }
        require(keyLengthBits >= 128) { "keyLengthBits must be >= 128" }
    }

    private val random = SecureRandom()

    override fun newSalt(): String {
        val salt = ByteArray(saltBytes)
        random.nextBytes(salt)
        return Base64.getEncoder().encodeToString(salt)
    }

    override fun hash(pin: String, saltBase64: String, iterations: Int): String {
        val salt = Base64.getDecoder().decode(saltBase64)
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, keyLengthBits)
        try {
            val derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .encoded
            return Base64.getEncoder().encodeToString(derived)
        } finally {
            spec.clearPassword()
        }
    }

    override fun verify(
        pin: String,
        saltBase64: String,
        expectedHashBase64: String,
        iterations: Int,
    ): Boolean {
        return try {
            val expected = Base64.getDecoder().decode(expectedHashBase64)
            val actual = Base64.getDecoder().decode(hash(pin, saltBase64, iterations))
            MessageDigest.isEqual(actual, expected)
        } catch (corruptVerifier: IllegalArgumentException) {
            false
        } catch (cryptoFailure: java.security.GeneralSecurityException) {
            false
        }
    }

    companion object {
        const val DEFAULT_ITERATIONS = 120_000
        const val DEFAULT_SALT_BYTES = 16
        const val DEFAULT_KEY_LENGTH_BITS = 256
    }
}
