package com.hyperdm.app.features.vault

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.atomic.AtomicReference

/**
 * In-memory [VaultLockStore] for unit tests and previews. The reference swap is atomic; callers
 * needing transactional read-modify-write semantics (the production store) must serialize
 * externally, which [VaultLockManager] does. The vault lock record is a single small key/value
 * document, so [SharedPreferencesVaultLockStore] is the recommended `:app` binding.
 */
class InMemoryVaultLockStore(initial: VaultLockConfig? = null) : VaultLockStore {
    private val reference = AtomicReference(initial)

    override fun load(): VaultLockConfig? = reference.get()

    override fun save(config: VaultLockConfig) {
        reference.set(config.copy())
    }

    override fun clear() {
        reference.set(null)
    }
}

/**
 * Android [SharedPreferences]-backed [VaultLockStore], constructible from a plain [Context].
 *
 * The record contains only the non-secret lock settings plus the salted PBKDF2 verifier — the PIN
 * itself never reaches disk. Writes use `commit()` (synchronous) so a lockout that begins just
 * before the process is killed is already durable; `apply()` could lose it and let a restart skip
 * the backoff. The preferences file is private to the app (`MODE_PRIVATE`).
 *
 * Optional defence in depth: a later binding may wrap this store with a `SecretCipher`-encrypted
 * verifier without touching [VaultLockManager]; the default binding stores the salted verifier as
 * is, matching how `:storage` keeps other salted credentials.
 */
class SharedPreferencesVaultLockStore(
    context: Context,
    preferencesName: String = DEFAULT_PREFERENCES_NAME,
) : VaultLockStore {
    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)

    override fun load(): VaultLockConfig? {
        if (!preferences.contains(KEY_CONFIGURED)) return null
        val storedIterations = preferences.getInt(KEY_PIN_ITERATIONS, Pbkdf2VaultPinHasher.DEFAULT_ITERATIONS)
        val storedTimeoutPresent = preferences.contains(KEY_AUTO_LOCK_TIMEOUT)
        val storedTimeout = if (storedTimeoutPresent) {
            preferences.getLong(KEY_AUTO_LOCK_TIMEOUT, VALUE_TIMEOUT_NEVER).let { raw ->
                if (raw == VALUE_TIMEOUT_NEVER) null else raw
            }
        } else {
            VaultLockManager.DEFAULT_AUTO_LOCK_TIMEOUT_MILLIS
        }
        val lockoutUntil = if (preferences.contains(KEY_LOCKOUT_UNTIL)) {
            preferences.getLong(KEY_LOCKOUT_UNTIL, 0L)
        } else {
            null
        }
        return VaultLockConfig(
            pinEnabled = preferences.getBoolean(KEY_PIN_ENABLED, false),
            pinSaltBase64 = preferences.getString(KEY_PIN_SALT, null),
            pinHashBase64 = preferences.getString(KEY_PIN_HASH, null),
            pinHashIterations = if (storedIterations > 0) storedIterations else Pbkdf2VaultPinHasher.DEFAULT_ITERATIONS,
            biometricEnabled = preferences.getBoolean(KEY_BIOMETRIC_ENABLED, false),
            failedPinAttempts = preferences.getInt(KEY_FAILED_ATTEMPTS, 0),
            lockoutUntilEpochMillis = lockoutUntil,
            lockoutStage = preferences.getInt(KEY_LOCKOUT_STAGE, 0),
            autoLockTimeoutMillis = storedTimeout,
        ).sanitized()
    }

    override fun save(config: VaultLockConfig) {
        val clean = config.sanitized()
        val editor = preferences.edit()
            .putBoolean(KEY_CONFIGURED, true)
            .putBoolean(KEY_PIN_ENABLED, clean.pinEnabled)
            .putInt(KEY_PIN_ITERATIONS, clean.pinHashIterations)
            .putBoolean(KEY_BIOMETRIC_ENABLED, clean.biometricEnabled)
            .putInt(KEY_FAILED_ATTEMPTS, clean.failedPinAttempts)
            .putInt(KEY_LOCKOUT_STAGE, clean.lockoutStage)
            .putLong(KEY_AUTO_LOCK_TIMEOUT, clean.autoLockTimeoutMillis ?: VALUE_TIMEOUT_NEVER)
        putOrRemove(editor, KEY_PIN_SALT, clean.pinSaltBase64)
        putOrRemove(editor, KEY_PIN_HASH, clean.pinHashBase64)
        if (clean.lockoutUntilEpochMillis == null) {
            editor.remove(KEY_LOCKOUT_UNTIL)
        } else {
            editor.putLong(KEY_LOCKOUT_UNTIL, clean.lockoutUntilEpochMillis)
        }
        editor.commit()
    }

    override fun clear() {
        preferences.edit().clear().commit()
    }

    private fun putOrRemove(editor: SharedPreferences.Editor, key: String, value: String?) {
        if (value == null) editor.remove(key) else editor.putString(key, value)
    }

    companion object {
        const val DEFAULT_PREFERENCES_NAME = "hyperdm_vault_lock"

        private const val KEY_CONFIGURED = "configured"
        private const val KEY_PIN_ENABLED = "pin_enabled"
        private const val KEY_PIN_SALT = "pin_salt"
        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_PIN_ITERATIONS = "pin_iterations"
        private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
        private const val KEY_FAILED_ATTEMPTS = "failed_pin_attempts"
        private const val KEY_LOCKOUT_UNTIL = "lockout_until_epoch_millis"
        private const val KEY_LOCKOUT_STAGE = "lockout_stage"
        private const val KEY_AUTO_LOCK_TIMEOUT = "auto_lock_timeout_millis"

        /** Sentinel stored in [KEY_AUTO_LOCK_TIMEOUT] for the explicit "Never" choice. */
        private const val VALUE_TIMEOUT_NEVER = -1L
    }
}
