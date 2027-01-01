package com.hyperdm.storage.vault

import com.hyperdm.core.security.SecretCipher

/**
 * Outcome of [VaultKeyMigrator.rotateToAuthBound].
 */
sealed interface VaultKeyRotationResult {
    /** Rotation completed and [migratedCount] rows are now encrypted under the new key. */
    data class Migrated(val migratedCount: Int) : VaultKeyRotationResult

    /** No rotation was needed (already on the target key or device cannot create auth-bound keys). */
    data object NotNeeded : VaultKeyRotationResult
}

/**
 * Transactionally re-encrypts all vault rows from an unbound legacy [SecretCipher] to a new
 * auth-bound [SecretCipher].
 *
 * Guarantees:
 * - **Non-destructive / resumable:** All rows are decrypted under [oldCipher] and re-encrypted
 *   under [newCipher] in memory before any database write occurs. If any decrypt or encrypt
 *   fails (including `SecretKeyAuthRequiredException` or `SecretKeyInvalidatedException`), the
 *   database is untouched and all old ciphertexts remain readable under [oldCipher].
 * - **Atomic commit:** The re-encrypted rows are written in a single Room `@Transaction` via
 *   [VaultDao.replaceAllEntries]. The caller only marks the rotation complete after both the
 *   transaction and [onComplete] succeed.
 * - **Zero secret logging:** Never logs plaintext, ciphertext, or key material.
 */
object VaultKeyMigrator {

    /**
     * Re-encrypts every row returned by [dao.getEntries] from [oldCipher] to [newCipher] and
     * commits the batch transactionally. Propagates [VaultCryptoException] (including
     * `AUTH_REQUIRED` and `KEY_INVALIDATED`) without touching stored rows.
     */
    suspend fun rotateToAuthBound(
        dao: VaultDao,
        oldCipher: SecretCipher,
        newCipher: SecretCipher,
        onComplete: () -> Unit = {},
    ): VaultKeyRotationResult {
        val existing = dao.getEntries()
        val reencrypted = existing.map { row ->
            val safeId = row.id.takeIf { it.isNotBlank() }
                ?: throw VaultCryptoException(VaultCryptoFailureReason.MALFORMED_RECORD, null)
            val username = VaultCrypto.decrypt(oldCipher, row.usernameCipher, safeId, VaultSecretField.USERNAME)
            val password = VaultCrypto.decrypt(oldCipher, row.passwordCipher, safeId, VaultSecretField.PASSWORD)
            val notes = VaultCrypto.decrypt(oldCipher, row.notesCipher, safeId, VaultSecretField.NOTES)
            row.copy(
                usernameCipher = VaultCrypto.encrypt(newCipher, username, safeId, VaultSecretField.USERNAME),
                passwordCipher = VaultCrypto.encrypt(newCipher, password, safeId, VaultSecretField.PASSWORD),
                notesCipher = VaultCrypto.encrypt(newCipher, notes, safeId, VaultSecretField.NOTES),
            )
        }
        if (reencrypted.isNotEmpty()) {
            dao.replaceAllEntries(reencrypted)
        }
        onComplete()
        return VaultKeyRotationResult.Migrated(reencrypted.size)
    }
}
