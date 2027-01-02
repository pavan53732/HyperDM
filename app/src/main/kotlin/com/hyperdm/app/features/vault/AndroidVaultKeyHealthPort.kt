package com.hyperdm.app.features.vault

import android.content.Context
import com.hyperdm.storage.security.KeystoreSecretCipher
import com.hyperdm.storage.vault.VaultDao
import com.hyperdm.storage.vault.VaultKeyMigrator
import com.hyperdm.storage.vault.VaultKeyRotationResult

/**
 * Android Keystore + Room implementation of [VaultKeyHealthPort] that also manages the one-time
 * resumable rotation from a legacy unbound `hyperdm_vault_key` to an auth-bound
 * `hyperdm_vault_key_v2`.
 */
class AndroidVaultKeyHealthPort(
    context: Context,
    private val dao: VaultDao,
) : VaultKeyHealthPort {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** The alias currently backing vault rows (`hyperdm_vault_key` or rotated `hyperdm_vault_key_v2`). */
    val activeAlias: String
        get() = prefs.getString(KEY_ACTIVE_ALIAS, LEGACY_ALIAS) ?: LEGACY_ALIAS

    fun activeCipher(): KeystoreSecretCipher =
        KeystoreSecretCipher(alias = activeAlias, requireUserAuth = true)

    override fun isDeviceAuthBound(): Boolean = activeCipher().isDeviceAuthBound()

    /**
     * Checks whether the vault is still using the legacy unbound alias while the device supports
     * auth-bound keys. If so, transactionally re-encrypts all rows under [ROTATED_ALIAS] and only
     * switches [KEY_ACTIVE_ALIAS] after the Room transaction commits. Safe to retry after a crash.
     */
    override suspend fun rotateIfUnbound(): VaultKeyRotationResult {
        if (activeAlias == ROTATED_ALIAS) return VaultKeyRotationResult.NotNeeded
        val legacyCipher = KeystoreSecretCipher(alias = LEGACY_ALIAS, requireUserAuth = true)
        if (!legacyCipher.hasKey() || legacyCipher.isDeviceAuthBound()) {
            return VaultKeyRotationResult.NotNeeded
        }
        val newCipher = KeystoreSecretCipher(alias = ROTATED_ALIAS, requireUserAuth = true)
        if (!newCipher.isDeviceAuthBound()) {
            // Device still has no lock screen / biometric enrolled; keep legacy alias until it does.
            return VaultKeyRotationResult.NotNeeded
        }
        return VaultKeyMigrator.rotateToAuthBound(
            dao = dao,
            oldCipher = legacyCipher,
            newCipher = newCipher,
            onComplete = {
                prefs.edit().putString(KEY_ACTIVE_ALIAS, ROTATED_ALIAS).apply()
            },
        )
    }

    override suspend fun resetInvalidatedVault() {
        val current = activeCipher()
        dao.clearAllEntries()
        current.deleteKey()
    }

    companion object {
        const val PREFS_NAME = "hyperdm_vault_key_state"
        private const val KEY_ACTIVE_ALIAS = "active_alias"
        const val LEGACY_ALIAS = "hyperdm_vault_key"
        const val ROTATED_ALIAS = "hyperdm_vault_key_v2"
    }
}
