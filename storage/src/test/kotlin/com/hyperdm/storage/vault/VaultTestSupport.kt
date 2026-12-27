package com.hyperdm.storage.vault

import com.hyperdm.core.security.SecretCipher
import java.util.Base64
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * Deterministic in-JVM [SecretCipher] for the vault repository tests (no Android Keystore in
 * pure-JVM unit tests). It is reversible, prepends a recognizable marker and a per-call counter
 * so the same plaintext never produces the same ciphertext twice, and it can be told to fail.
 */
internal class FakeSecretCipher(private val prefix: String = "enc:v1:") : SecretCipher {

    var failEncrypt: (String) -> Boolean = { false }
    var failDecrypt: (String) -> Boolean = { false }
    private var encryptCalls = 0

    override fun encrypt(plaintext: String): String {
        if (failEncrypt(plaintext)) throw IllegalStateException("simulated keystore encrypt failure")
        encryptCalls += 1
        val body = Base64.getEncoder().encodeToString(plaintext.toByteArray(Charsets.UTF_8))
        return "$prefix$encryptCalls:$body"
    }

    override fun decrypt(ciphertext: String): String {
        if (failDecrypt(ciphertext)) throw IllegalStateException("simulated keystore decrypt failure")
        require(ciphertext.startsWith(prefix)) { "not produced by this cipher" }
        val body = ciphertext.removePrefix(prefix).substringAfter(':')
        return String(Base64.getDecoder().decode(body), Charsets.UTF_8)
    }
}

/**
 * In-memory [VaultDao] following the W11-05 pattern: `:storage` unit tests have no Robolectric
 * or Room runtime test dependencies, so repository tests run against a fake DAO whose queries
 * mirror the SQL declared in [VaultDao]. Sorting uses lowercase() (ASCII-equivalent to SQLite
 * `COLLATE NOCASE` for the ASCII fixtures used here).
 */
internal class FakeVaultDao : VaultDao() {

    val entriesById = linkedMapOf<String, VaultEntryEntity>()
    val foldersById = linkedMapOf<String, VaultFolderEntity>()
    private val revision = MutableStateFlow(0L)

    private fun bump() {
        revision.value = revision.value + 1
    }

    private fun sortedEntries(): List<VaultEntryEntity> = entriesById.values.sortedWith(
        compareBy<VaultEntryEntity>(
            { it.site.lowercase() },
            { it.title.lowercase() },
            { it.id },
        ),
    )

    private fun sortedFolders(): List<VaultFolderEntity> = foldersById.values.sortedWith(
        compareBy<VaultFolderEntity>({ it.name.lowercase() }, { it.id }),
    )

    override fun observeEntries(): Flow<List<VaultEntryEntity>> = revision.map { sortedEntries() }

    override fun observeFolders(): Flow<List<VaultFolderEntity>> = revision.map { sortedFolders() }

    override fun observeEntry(entryId: String): Flow<VaultEntryEntity?> =
        revision.map { entriesById[entryId] }

    override suspend fun getEntries(): List<VaultEntryEntity> = sortedEntries()

    override suspend fun getEntry(entryId: String): VaultEntryEntity? = entriesById[entryId]

    override suspend fun getExistingEntryIds(entryIds: List<String>): List<String> =
        entryIds.filter { entriesById.containsKey(it) }

    override suspend fun searchBySiteOrTitle(query: String): List<VaultEntryEntity> {
        val needle = query.lowercase()
        return sortedEntries().filter { row ->
            row.site.lowercase().contains(needle) || row.title.lowercase().contains(needle)
        }
    }

    override suspend fun countEntries(): Int = entriesById.size

    override suspend fun countFolders(): Int = foldersById.size

    override suspend fun upsertEntry(entry: VaultEntryEntity) {
        entriesById[entry.id] = entry
        bump()
    }

    override suspend fun deleteEntry(entryId: String): Int {
        val removed = entriesById.remove(entryId)
        if (removed != null) bump()
        return if (removed == null) 0 else 1
    }

    override suspend fun deleteEntries(entryIds: List<String>): Int {
        val removed = entryIds.count { entriesById.remove(it) != null }
        if (removed > 0) bump()
        return removed
    }

    override suspend fun updateLastUsed(entryId: String, usedAtEpochMillis: Long): Int {
        val row = entriesById[entryId] ?: return 0
        entriesById[entryId] = row.copy(lastUsedAtEpochMillis = usedAtEpochMillis)
        bump()
        return 1
    }

    override suspend fun updateFolderForEntries(entryIds: List<String>, folderId: String?): Int {
        var updated = 0
        for (id in entryIds) {
            val row = entriesById[id] ?: continue
            entriesById[id] = row.copy(folderId = folderId)
            updated += 1
        }
        if (updated > 0) bump()
        return updated
    }

    override suspend fun unfileEntriesInFolder(folderId: String): Int {
        var updated = 0
        for ((id, row) in entriesById.entries.toList()) {
            if (row.folderId == folderId) {
                entriesById[id] = row.copy(folderId = null)
                updated += 1
            }
        }
        if (updated > 0) bump()
        return updated
    }

    override suspend fun getFolders(): List<VaultFolderEntity> = sortedFolders()

    override suspend fun getFolder(folderId: String): VaultFolderEntity? = foldersById[folderId]

    override suspend fun upsertFolder(folder: VaultFolderEntity) {
        foldersById[folder.id] = folder
        bump()
    }

    override suspend fun deleteFolderRow(folderId: String): Int {
        val removed = foldersById.remove(folderId)
        if (removed != null) bump()
        return if (removed == null) 0 else 1
    }
}
