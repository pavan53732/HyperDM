package com.hyperdm.core.vault

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Contract tests for [PasswordVaultRepository] using an in-memory fake. The fake implements only
 * the abstract storage operations, so `search`, `entriesForUrl`, `observeEntry` and
 * `observeFolder` exercise the interface's default implementations.
 */
class PasswordVaultRepositoryContractTest {

    private class InMemoryVaultRepository : PasswordVaultRepository {
        private val entryState = MutableStateFlow<List<VaultEntry>>(emptyList())
        private val folderState = MutableStateFlow<List<VaultFolder>>(emptyList())

        override val entries: Flow<List<VaultEntry>> = entryState
        override val folders: Flow<List<VaultFolder>> = folderState

        override suspend fun snapshot(): VaultSnapshot =
            VaultSnapshot(entryState.value, folderState.value)

        override suspend fun entry(entryId: String): VaultEntry? =
            entryState.value.firstOrNull { it.id == entryId }

        override suspend fun upsertEntry(entry: VaultEntry): VaultEntry {
            val current = entryState.value
            val index = current.indexOfFirst { it.id == entry.id }
            entryState.value = if (index >= 0) {
                current.toMutableList().also { it[index] = entry }
            } else {
                current + entry
            }
            return entry
        }

        override suspend fun deleteEntry(entryId: String): Boolean {
            val current = entryState.value
            val next = current.filterNot { it.id == entryId }
            if (next.size == current.size) return false
            entryState.value = next
            return true
        }

        override suspend fun markEntryUsed(entryId: String, usedAtEpochMillis: Long): Boolean {
            val current = entryState.value
            val index = current.indexOfFirst { it.id == entryId }
            if (index < 0) return false
            entryState.value = current.toMutableList().also {
                it[index] = it[index].copy(lastUsedAtEpochMillis = usedAtEpochMillis)
            }
            return true
        }

        override suspend fun folder(folderId: String): VaultFolder? =
            folderState.value.firstOrNull { it.id == folderId }

        override suspend fun upsertFolder(folder: VaultFolder): VaultFolder {
            val current = folderState.value
            val index = current.indexOfFirst { it.id == folder.id }
            folderState.value = if (index >= 0) {
                current.toMutableList().also { it[index] = folder }
            } else {
                current + folder
            }
            return folder
        }

        override suspend fun deleteFolder(folderId: String): Boolean {
            val current = folderState.value
            if (current.none { it.id == folderId }) return false
            folderState.value = current.filterNot { it.id == folderId }
            entryState.value = entryState.value.map { entry ->
                if (entry.folderId == folderId) entry.copy(folderId = null) else entry
            }
            return true
        }

        override suspend fun applyBulk(
            action: VaultBulkAction,
            entryIds: Collection<String>,
        ): VaultBulkResult {
            if (action is VaultBulkAction.MoveToFolder && action.folderId != null) {
                require(folderState.value.any { it.id == action.folderId }) {
                    "Target folder does not exist."
                }
            }
            val requested = entryIds.toSet()
            val current = entryState.value
            val existingIds = current.map { it.id }.toSet()
            val succeeded = requested.filter { it in existingIds }.toSet()
            val missing = requested - succeeded
            when (action) {
                VaultBulkAction.Delete ->
                    entryState.value = current.filterNot { it.id in succeeded }
                is VaultBulkAction.MoveToFolder ->
                    entryState.value = current.map { entry ->
                        if (entry.id in succeeded) entry.copy(folderId = action.folderId) else entry
                    }
            }
            return VaultBulkResult(action, succeeded, missing)
        }
    }

    private fun entry(
        id: String,
        site: String = "example.com",
        title: String = id,
        folderId: String? = null,
        lastUsed: Long? = null,
    ) = VaultEntry(
        id = id,
        site = site,
        title = title,
        username = "user-$id",
        password = "secret-$id",
        folderId = folderId,
        lastUsedAtEpochMillis = lastUsed,
    )

    private val folder = VaultFolder(id = "f1", name = "Work")

    @Test
    fun `repository starts empty`() = runTest {
        val repo = InMemoryVaultRepository()
        assertThat(repo.entries.first()).isEmpty()
        assertThat(repo.folders.first()).isEmpty()
        assertThat(repo.snapshot()).isEqualTo(VaultSnapshot())
        assertThat(repo.entry("missing")).isNull()
        assertThat(repo.folder("missing")).isNull()
        assertThat(repo.observeEntry("missing").first()).isNull()
        assertThat(repo.observeFolder("missing").first()).isNull()
    }

    @Test
    fun `entry upsert replaces by id and delete reports existence`() = runTest {
        val repo = InMemoryVaultRepository()
        val first = entry("e1", title = "Original")
        repo.upsertEntry(first)
        assertThat(repo.entry("e1")).isEqualTo(first)
        assertThat(repo.observeEntry("e1").first()).isEqualTo(first)

        val updated = first.copy(title = "Renamed", password = "new-secret")
        repo.upsertEntry(updated)
        assertThat(repo.entries.first()).hasSize(1)
        assertThat(repo.entry("e1")?.title).isEqualTo("Renamed")
        assertThat(repo.entry("e1")?.password).isEqualTo("new-secret")

        assertThat(repo.deleteEntry("e1")).isTrue()
        assertThat(repo.deleteEntry("e1")).isFalse()
        assertThat(repo.entry("e1")).isNull()
        assertThat(repo.entries.first()).isEmpty()
        assertThat(repo.observeEntry("e1").first()).isNull()
    }

    @Test
    fun `multiple accounts on the same site coexist and match by URL`() = runTest {
        val repo = InMemoryVaultRepository()
        repo.upsertEntry(entry("work", site = "example.com", title = "Work"))
        repo.upsertEntry(entry("personal", site = "https://www.example.com/login", title = "Personal"))
        repo.upsertEntry(entry("bank", site = "bank.example.co.uk", title = "Bank"))
        repo.upsertEntry(entry("other", site = "other.org", title = "Other"))

        val matches = repo.entriesForUrl("https://example.com/account")
        assertThat(matches.map { it.entry.id }).containsExactly("work", "personal").inOrder()
        assertThat(matches.map { it.kind }).containsExactly(
            VaultMatchKind.EXACT_HOST,
            VaultMatchKind.REGISTRABLE_DOMAIN,
        ).inOrder()

        assertThat(repo.entriesForUrl("https://login.example.co.uk/").map { it.entry.id })
            .containsExactly("bank")
        assertThat(repo.entriesForUrl("https://other.org/").map { it.entry.id })
            .containsExactly("other")
        assertThat(repo.entriesForUrl("https://unknown.test/")).isEmpty()

        val searched = repo.search(VaultSearchQuery(siteKey = "example.com"))
        assertThat(searched.entries.map { it.id }).containsExactly("personal", "work").inOrder()
    }

    @Test
    fun `entriesForUrl respects match policy and rejects non-web URLs`() = runTest {
        val repo = InMemoryVaultRepository()
        repo.upsertEntry(entry("sub", site = "accounts.example.com", title = "Sub"))
        repo.upsertEntry(entry("root", site = "example.com", title = "Root"))

        assertThat(repo.entriesForUrl("https://example.com/").map { it.entry.id })
            .containsExactly("root", "sub").inOrder()
        assertThat(
            repo.entriesForUrl("https://example.com/", VaultMatchPolicy.EXACT_HOST)
                .map { it.entry.id },
        ).containsExactly("root")
        assertThat(repo.entriesForUrl("javascript:alert(1)")).isEmpty()
        assertThat(repo.entriesForUrl("not a url")).isEmpty()
    }

    @Test
    fun `markEntryUsed updates recency and drives autofill ordering`() = runTest {
        val repo = InMemoryVaultRepository()
        repo.upsertEntry(entry("mail", site = "example.com", title = "Mail"))
        repo.upsertEntry(entry("shop", site = "https://example.com/login", title = "Shop"))

        assertThat(repo.markEntryUsed("missing", 1L)).isFalse()
        assertThat(repo.markEntryUsed("shop", 100L)).isTrue()
        assertThat(repo.entry("shop")?.lastUsedAtEpochMillis).isEqualTo(100L)
        assertThat(repo.entriesForUrl("https://example.com/").map { it.entry.id })
            .containsExactly("shop", "mail").inOrder()

        assertThat(repo.markEntryUsed("mail", 200L)).isTrue()
        assertThat(repo.entriesForUrl("https://example.com/").map { it.entry.id })
            .containsExactly("mail", "shop").inOrder()
    }

    @Test
    fun `folder crud and deleting a folder unfiles its entries`() = runTest {
        val repo = InMemoryVaultRepository()
        repo.upsertFolder(folder)
        assertThat(repo.folder("f1")).isEqualTo(folder)
        assertThat(repo.observeFolder("f1").first()).isEqualTo(folder)

        val renamed = folder.copy(name = "Work Accounts", updatedAtEpochMillis = 123L)
        repo.upsertFolder(renamed)
        assertThat(repo.folders.first()).hasSize(1)
        assertThat(repo.folder("f1")).isEqualTo(renamed)

        repo.upsertEntry(entry("e1", folderId = "f1"))
        repo.upsertEntry(entry("e2", folderId = null))

        assertThat(repo.deleteFolder("f1")).isTrue()
        assertThat(repo.deleteFolder("f1")).isFalse()
        assertThat(repo.folder("f1")).isNull()
        assertThat(repo.observeFolder("f1").first()).isNull()
        assertThat(repo.entry("e1")?.folderId).isNull()
        assertThat(repo.entry("e2")?.folderId).isNull()
        assertThat(repo.search(VaultSearchQuery(folder = VaultFolderFilter.Unfiled)).count)
            .isEqualTo(2)
    }

    @Test
    fun `search default implementation filters and sorts`() = runTest {
        val repo = InMemoryVaultRepository()
        repo.upsertEntry(entry("a", site = "alpha.example", title = "Zeta"))
        repo.upsertEntry(entry("b", site = "beta.example", title = "Alpha"))
        repo.upsertEntry(entry("c", site = "alpha.example", title = "Middle", folderId = "f1"))

        assertThat(repo.search(VaultSearchQuery()).entries.map { it.id })
            .containsExactly("b", "c", "a").inOrder()
        assertThat(repo.search(VaultSearchQuery(text = "alpha.example")).entries.map { it.id })
            .containsExactly("c", "a").inOrder()
        assertThat(
            repo.search(
                VaultSearchQuery(
                    folder = VaultFolderFilter.InFolder("f1"),
                    sortOrder = VaultSortOrder.TITLE_DESC,
                ),
            ).entries.map { it.id },
        ).containsExactly("c")
    }

    @Test
    fun `bulk move and delete report missing ids`() = runTest {
        val repo = InMemoryVaultRepository()
        repo.upsertFolder(folder)
        repo.upsertEntry(entry("e1"))
        repo.upsertEntry(entry("e2"))
        repo.upsertEntry(entry("e3"))

        val moved = repo.applyBulk(VaultBulkAction.MoveToFolder("f1"), listOf("e1", "missing", "e1"))
        assertThat(moved.action).isEqualTo(VaultBulkAction.MoveToFolder("f1"))
        assertThat(moved.succeededIds).containsExactly("e1")
        assertThat(moved.missingIds).containsExactly("missing")
        assertThat(moved.isComplete).isFalse()
        assertThat(repo.entry("e1")?.folderId).isEqualTo("f1")
        assertThat(repo.entry("e2")?.folderId).isNull()

        val unfiled = repo.applyBulk(VaultBulkAction.MoveToFolder(null), listOf("e1"))
        assertThat(unfiled.isComplete).isTrue()
        assertThat(repo.entry("e1")?.folderId).isNull()

        val deleted = repo.applyBulk(VaultBulkAction.Delete, listOf("e1", "e2", "missing"))
        assertThat(deleted.succeededIds).containsExactly("e1", "e2")
        assertThat(deleted.missingIds).containsExactly("missing")
        assertThat(repo.entries.first().map { it.id }).containsExactly("e3")

        val empty = repo.applyBulk(VaultBulkAction.Delete, emptyList())
        assertThat(empty.isComplete).isTrue()
        assertThat(empty.succeededCount).isEqualTo(0)
        assertThat(repo.entries.first().map { it.id }).containsExactly("e3")
    }

    @Test
    fun `bulk move to a missing folder fails without changing entries`() = runTest {
        val repo = InMemoryVaultRepository()
        repo.upsertEntry(entry("e1"))
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                repo.applyBulk(VaultBulkAction.MoveToFolder("missing"), listOf("e1"))
            }
        }
        assertThat(repo.entry("e1")?.folderId).isNull()
    }

    @Test
    fun `snapshot returns entries and folders together`() = runTest {
        val repo = InMemoryVaultRepository()
        repo.upsertFolder(folder)
        repo.upsertEntry(entry("e1", folderId = "f1"))
        val snapshot = repo.snapshot()
        assertThat(snapshot.folders).containsExactly(folder)
        assertThat(snapshot.entries.map { it.id }).containsExactly("e1")
        assertThat(snapshot.toString()).doesNotContain("secret-e1")
        assertThat(snapshot.toString()).doesNotContain("user-e1")
    }
}
