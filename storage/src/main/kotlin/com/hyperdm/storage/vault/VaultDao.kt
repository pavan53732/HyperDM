package com.hyperdm.storage.vault

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Room access for the encrypted password vault (`vault_entries`, `vault_folders`).
 *
 * The DAO only sees [VaultEntryEntity] rows, i.e. ciphertext columns for username, password and
 * notes; plaintext never reaches this layer. Multi-row writes (folder deletion with unfiling,
 * bulk delete, bulk move) are [Transaction]-annotated methods so they are atomic on a real Room
 * database.
 *
 * Ordering for every listing is deterministic and locale-independent for ASCII: `site`
 * case-insensitive, then `title` case-insensitive, then `id` (folders: `name`, then `id`).
 */
@Dao
abstract class VaultDao {

    @Query(
        "SELECT * FROM vault_entries " +
            "ORDER BY site COLLATE NOCASE ASC, title COLLATE NOCASE ASC, id ASC",
    )
    abstract fun observeEntries(): Flow<List<VaultEntryEntity>>

    @Query("SELECT * FROM vault_folders ORDER BY name COLLATE NOCASE ASC, id ASC")
    abstract fun observeFolders(): Flow<List<VaultFolderEntity>>

    @Query("SELECT * FROM vault_entries WHERE id = :entryId LIMIT 1")
    abstract fun observeEntry(entryId: String): Flow<VaultEntryEntity?>

    @Query(
        "SELECT * FROM vault_entries " +
            "ORDER BY site COLLATE NOCASE ASC, title COLLATE NOCASE ASC, id ASC",
    )
    abstract suspend fun getEntries(): List<VaultEntryEntity>

    @Query("SELECT * FROM vault_entries WHERE id = :entryId LIMIT 1")
    abstract suspend fun getEntry(entryId: String): VaultEntryEntity?

    @Query("SELECT id FROM vault_entries WHERE id IN (:entryIds)")
    abstract suspend fun getExistingEntryIds(entryIds: List<String>): List<String>

    /**
     * Clear-column search over the non-secret index columns `site` and `title` (SQLite `LOWER`
     * folds ASCII only). Encrypted columns (username, password, notes) are intentionally not
     * searchable from SQL, so the repository keeps W13-01's `VaultSearch` semantics over the
     * decrypted entries; this query narrows by domain or display name for callers that only
     * need the clear columns.
     */
    @Query(
        "SELECT * FROM vault_entries WHERE " +
            "INSTR(LOWER(site), LOWER(:query)) > 0 OR " +
            "INSTR(LOWER(title), LOWER(:query)) > 0 " +
            "ORDER BY site COLLATE NOCASE ASC, title COLLATE NOCASE ASC, id ASC",
    )
    abstract suspend fun searchBySiteOrTitle(query: String): List<VaultEntryEntity>

    @Query("SELECT COUNT(*) FROM vault_entries")
    abstract suspend fun countEntries(): Int

    @Query("SELECT COUNT(*) FROM vault_folders")
    abstract suspend fun countFolders(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertEntry(entry: VaultEntryEntity)

    @Query("DELETE FROM vault_entries WHERE id = :entryId")
    abstract suspend fun deleteEntry(entryId: String): Int

    @Query("DELETE FROM vault_entries WHERE id IN (:entryIds)")
    abstract suspend fun deleteEntries(entryIds: List<String>): Int

    @Query("UPDATE vault_entries SET lastUsedAtEpochMillis = :usedAtEpochMillis WHERE id = :entryId")
    abstract suspend fun updateLastUsed(entryId: String, usedAtEpochMillis: Long): Int

    @Query("UPDATE vault_entries SET folderId = :folderId WHERE id IN (:entryIds)")
    abstract suspend fun updateFolderForEntries(entryIds: List<String>, folderId: String?): Int

    @Query("UPDATE vault_entries SET folderId = NULL WHERE folderId = :folderId")
    abstract suspend fun unfileEntriesInFolder(folderId: String): Int

    @Query("SELECT * FROM vault_folders ORDER BY name COLLATE NOCASE ASC, id ASC")
    abstract suspend fun getFolders(): List<VaultFolderEntity>

    @Query("SELECT * FROM vault_folders WHERE id = :folderId LIMIT 1")
    abstract suspend fun getFolder(folderId: String): VaultFolderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertFolder(folder: VaultFolderEntity)

    @Query("DELETE FROM vault_folders WHERE id = :folderId")
    abstract suspend fun deleteFolderRow(folderId: String): Int

    /**
     * Deletes the folder and unfiles every entry filed in it (entries are never deleted);
     * returns `true` when the folder existed.
     */
    @Transaction
    open suspend fun deleteFolderAndUnfile(folderId: String): Boolean {
        if (getFolder(folderId) == null) return false
        unfileEntriesInFolder(folderId)
        deleteFolderRow(folderId)
        return true
    }

    /** Atomically deletes every existing id; returns the ids that existed (succeeded ids). */
    @Transaction
    open suspend fun bulkDelete(entryIds: List<String>): List<String> {
        if (entryIds.isEmpty()) return emptyList()
        val existing = getExistingEntryIds(entryIds)
        if (existing.isNotEmpty()) deleteEntries(existing)
        return existing
    }

    /** Atomically files every existing id into [folderId] (null unfiles); returns existing ids. */
    @Transaction
    open suspend fun bulkMove(entryIds: List<String>, folderId: String?): List<String> {
        if (entryIds.isEmpty()) return emptyList()
        val existing = getExistingEntryIds(entryIds)
        if (existing.isNotEmpty()) updateFolderForEntries(existing, folderId)
        return existing
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertEntries(entries: List<VaultEntryEntity>)

    /** Removes all vault entries. Intended only for explicit user-confirmed key-invalidation recovery. */
    @Query("DELETE FROM vault_entries")
    abstract suspend fun clearAllEntries(): Int

    /**
     * Atomically replaces all stored vault entries with [entries] (used by transactional key
     * rotation so old ciphertexts remain readable if rotation is interrupted before commit).
     */
    @Transaction
    open suspend fun replaceAllEntries(entries: List<VaultEntryEntity>) {
        if (entries.isNotEmpty()) upsertEntries(entries)
    }
}

