package com.hyperdm.core.vault

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Persistence-agnostic contract for HyperDM's encrypted local password vault
 * (catalog 2.13.1 / 2.13.2). Implementations live in `:storage` and must persist credentials
 * encrypted at rest (Keystore-backed AES-GCM); this contract never exposes ciphertext or keys.
 *
 * Only [snapshot], entry/folder CRUD, bulk application and flow sources are abstract. Search,
 * URL matching and per-item observation have pure default implementations so a minimal
 * implementation is already correct; storage adapters may override them with indexed queries.
 */
interface PasswordVaultRepository {

    /** Emits every vault entry. Ordering is implementation-defined; use [VaultSearch] for display. */
    val entries: Flow<List<VaultEntry>>

    /** Emits every folder. Ordering is implementation-defined. */
    val folders: Flow<List<VaultFolder>>

    /** One consistent read of entries and folders, e.g. for export or backup. */
    suspend fun snapshot(): VaultSnapshot

    /** Returns the entry with [entryId], or `null` when absent. */
    suspend fun entry(entryId: String): VaultEntry?

    /**
     * Inserts [entry] or replaces the stored entry with the same id. Multiple entries may share
     * a site (multi-account). Returns the persisted entry.
     */
    suspend fun upsertEntry(entry: VaultEntry): VaultEntry

    /** Deletes the entry with [entryId]; returns `true` when it existed. */
    suspend fun deleteEntry(entryId: String): Boolean

    /**
     * Records when the entry was last used (autofill or manual copy); returns `false` when the
     * entry does not exist.
     */
    suspend fun markEntryUsed(entryId: String, usedAtEpochMillis: Long): Boolean

    /** Returns the folder with [folderId], or `null` when absent. */
    suspend fun folder(folderId: String): VaultFolder?

    /** Inserts [folder] or replaces the stored folder with the same id. Returns the persisted folder. */
    suspend fun upsertFolder(folder: VaultFolder): VaultFolder

    /**
     * Deletes the folder with [folderId] without deleting its entries: every entry filed in it
     * becomes unfiled (`folderId = null`). Returns `true` when the folder existed.
     */
    suspend fun deleteFolder(folderId: String): Boolean

    /**
     * Applies [action] atomically to every existing id in [entryIds]. Ids that do not exist are
     * reported in [VaultBulkResult.missingIds]. For [VaultBulkAction.MoveToFolder] with a
     * non-null target, the target folder must exist or the call throws [IllegalArgumentException]
     * without changing any entry.
     */
    suspend fun applyBulk(action: VaultBulkAction, entryIds: Collection<String>): VaultBulkResult

    /** Filters/sorts the current entries. Default implementation uses [VaultSearch.filter]. */
    suspend fun search(query: VaultSearchQuery): VaultSearchResult =
        VaultSearch.filter(entries.first(), query)

    /**
     * Returns entries matching [pageUrl] for autofill, exact-host matches first. Default
     * implementation uses [VaultDomainMatcher.matchEntries] over the current entries.
     */
    suspend fun entriesForUrl(
        pageUrl: String,
        policy: VaultMatchPolicy = VaultMatchPolicy.REGISTRABLE_DOMAIN,
        matcher: VaultDomainMatcher = VaultDomainMatcher.Default,
    ): List<VaultSiteMatch> = matcher.matchEntries(entries.first(), pageUrl, policy)

    /** Observes a single entry, or `null` when absent. Default derives from [entries]. */
    fun observeEntry(entryId: String): Flow<VaultEntry?> =
        entries.map { list -> list.firstOrNull { it.id == entryId } }

    /** Observes a single folder, or `null` when absent. Default derives from [folders]. */
    fun observeFolder(folderId: String): Flow<VaultFolder?> =
        folders.map { list -> list.firstOrNull { it.id == folderId } }
}
