package com.hyperdm.storage.vault

import com.hyperdm.core.security.SecretCipher
import com.hyperdm.core.vault.PasswordVaultRepository
import com.hyperdm.core.vault.VaultBulkAction
import com.hyperdm.core.vault.VaultBulkResult
import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.core.vault.VaultFolder
import com.hyperdm.core.vault.VaultSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Room + [SecretCipher] implementation of W13-01's [PasswordVaultRepository] (catalog 2.13.1).
 *
 * ## Encryption at rest
 * Every secret-bearing field of a `VaultEntry` (username, password, notes) is passed through
 * [cipher] before the [VaultEntryEntity] is handed to [dao]; only `id`, `site`, `title`,
 * `folderId` and timestamps are stored in clear for indexed lookup. Decryption happens on read,
 * after the ciphertext leaves Room. The production cipher is `KeystoreSecretCipher` with a
 * vault-specific alias (AES-GCM, key in the Android Keystore).
 *
 * ## Typed errors
 * Any cipher failure or structurally invalid stored row is mapped to [VaultCryptoException]
 * (reason, non-secret entry id and affected field only — never plaintext or ciphertext). A
 * failed encryption writes nothing: the row is only inserted after all three fields encrypt.
 * Because W13-01's contract has no result/error channel for reads, corrupt rows surface as that
 * typed exception from the read or flow that touched them; callers must catch it. The corrupt
 * ciphertext is left in place (non-destructive) until overwritten or deleted.
 *
 * ## Contract notes
 * - Multiple entries may share a `site` (multi-account): identity is the entry `id` only.
 * - [deleteFolder] unfiles entries in the folder in the same transaction and never deletes them.
 * - [applyBulk] with [VaultBulkAction.MoveToFolder] validates that a non-null target folder
 *   exists before touching any entry and throws [IllegalArgumentException] when it does not.
 *   Moving or deleting never changes `updatedAtEpochMillis`; [markEntryUsed] only changes
 *   `lastUsedAtEpochMillis`.
 * - `search`, `entriesForUrl` and `observeFolder` keep W13-01's default implementations, which
 *   run over the decrypted [entries]/[folders] flows. That is deliberate: `VaultSearch` matches
 *   username and notes too, and those columns are encrypted, so a SQL prefilter could not be
 *   exact. [VaultDao.searchBySiteOrTitle] exists for clear-column domain/name lookup.
 */
class RoomPasswordVaultRepository(
    private val dao: VaultDao,
    private val cipher: SecretCipher,
) : PasswordVaultRepository {

    override val entries: Flow<List<VaultEntry>> =
        dao.observeEntries().map { rows -> rows.map { row -> row.toDomain() } }

    override val folders: Flow<List<VaultFolder>> =
        dao.observeFolders().map { rows -> rows.map { row -> row.toDomain() } }

    override fun observeEntry(entryId: String): Flow<VaultEntry?> =
        dao.observeEntry(entryId).map { row -> row?.toDomain() }

    override suspend fun snapshot(): VaultSnapshot = VaultSnapshot(
        entries = dao.getEntries().map { row -> row.toDomain() },
        folders = dao.getFolders().map { row -> row.toDomain() },
    )

    override suspend fun entry(entryId: String): VaultEntry? = dao.getEntry(entryId)?.toDomain()

    override suspend fun upsertEntry(entry: VaultEntry): VaultEntry {
        dao.upsertEntry(entry.toEntity())
        return entry
    }

    override suspend fun deleteEntry(entryId: String): Boolean = dao.deleteEntry(entryId) > 0

    override suspend fun markEntryUsed(entryId: String, usedAtEpochMillis: Long): Boolean =
        dao.updateLastUsed(entryId, usedAtEpochMillis) > 0

    override suspend fun folder(folderId: String): VaultFolder? = dao.getFolder(folderId)?.toDomain()

    override suspend fun upsertFolder(folder: VaultFolder): VaultFolder {
        dao.upsertFolder(folder.toEntity())
        return folder
    }

    override suspend fun deleteFolder(folderId: String): Boolean = dao.deleteFolderAndUnfile(folderId)

    override suspend fun applyBulk(action: VaultBulkAction, entryIds: Collection<String>): VaultBulkResult {
        val requested = LinkedHashSet(entryIds)
        when (action) {
            VaultBulkAction.Delete -> Unit
            is VaultBulkAction.MoveToFolder -> {
                val target = action.folderId
                if (target != null && dao.getFolder(target) == null) {
                    throw IllegalArgumentException("Vault folder does not exist: $target")
                }
            }
        }
        if (requested.isEmpty()) return VaultBulkResult(action = action)
        val succeeded = when (action) {
            VaultBulkAction.Delete -> dao.bulkDelete(requested.toList())
            is VaultBulkAction.MoveToFolder -> dao.bulkMove(requested.toList(), action.folderId)
        }.toSet()
        return VaultBulkResult(
            action = action,
            succeededIds = succeeded,
            missingIds = requested - succeeded,
        )
    }

    private fun VaultEntry.toEntity(): VaultEntryEntity = VaultEntryEntity(
        id = id,
        site = site,
        title = title,
        usernameCipher = VaultCrypto.encrypt(cipher, username, id, VaultSecretField.USERNAME),
        passwordCipher = VaultCrypto.encrypt(cipher, password, id, VaultSecretField.PASSWORD),
        notesCipher = VaultCrypto.encrypt(cipher, notes, id, VaultSecretField.NOTES),
        folderId = folderId,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
        lastUsedAtEpochMillis = lastUsedAtEpochMillis,
    )

    private fun VaultFolder.toEntity(): VaultFolderEntity = VaultFolderEntity(
        id = id,
        name = name,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
    )

    private fun VaultFolderEntity.toDomain(): VaultFolder = try {
        VaultFolder(
            id = id,
            name = name,
            createdAtEpochMillis = createdAtEpochMillis,
            updatedAtEpochMillis = updatedAtEpochMillis,
        )
    } catch (_: IllegalArgumentException) {
        throw VaultCryptoException(
            VaultCryptoFailureReason.MALFORMED_RECORD,
            entryId = id.takeIf { it.isNotBlank() },
        )
    }

    private fun VaultEntryEntity.toDomain(): VaultEntry {
        val safeId = id.takeIf { it.isNotBlank() }
        if (safeId == null || site.isBlank()) {
            throw VaultCryptoException(VaultCryptoFailureReason.MALFORMED_RECORD, safeId)
        }
        val username = VaultCrypto.decrypt(cipher, usernameCipher, safeId, VaultSecretField.USERNAME)
        val password = VaultCrypto.decrypt(cipher, passwordCipher, safeId, VaultSecretField.PASSWORD)
        val notes = VaultCrypto.decrypt(cipher, notesCipher, safeId, VaultSecretField.NOTES)
        return try {
            VaultEntry(
                id = id,
                site = site,
                title = title,
                username = username,
                password = password,
                notes = notes,
                folderId = folderId,
                createdAtEpochMillis = createdAtEpochMillis,
                updatedAtEpochMillis = updatedAtEpochMillis,
                lastUsedAtEpochMillis = lastUsedAtEpochMillis,
            )
        } catch (_: IllegalArgumentException) {
            throw VaultCryptoException(VaultCryptoFailureReason.MALFORMED_RECORD, safeId)
        }
    }
}
