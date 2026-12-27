package com.hyperdm.core.vault

import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Assert.assertThrows
import org.junit.Test

class VaultSearchTest {

    private val e1 = VaultEntry(
        id = "e1",
        site = "https://www.example.com/login",
        title = "Example Mail",
        username = "alice@example.com",
        password = "pw1-secret",
        notes = "work account",
        folderId = "f1",
        createdAtEpochMillis = 10,
        updatedAtEpochMillis = 100,
        lastUsedAtEpochMillis = 50,
    )
    private val e2 = VaultEntry(
        id = "e2",
        site = "example.com",
        title = "Example Shop",
        username = "alice@example.com",
        password = "pw2-secret",
        notes = "personal",
        folderId = null,
        createdAtEpochMillis = 20,
        updatedAtEpochMillis = 300,
        lastUsedAtEpochMillis = 500,
    )
    private val e3 = VaultEntry(
        id = "e3",
        site = "bank.example.co.uk",
        title = "Bank",
        username = "bob",
        password = "pw3-secret",
        notes = "recovery code zzz",
        folderId = "f2",
        createdAtEpochMillis = 30,
        updatedAtEpochMillis = 200,
        lastUsedAtEpochMillis = null,
    )
    private val e4 = VaultEntry(
        id = "e4",
        site = "192.168.1.10",
        title = "Router",
        username = "admin",
        password = "pw4-secret",
        notes = "",
        folderId = null,
        createdAtEpochMillis = 40,
        updatedAtEpochMillis = 50,
        lastUsedAtEpochMillis = 20,
    )
    private val e5 = VaultEntry(
        id = "e5",
        site = "accounts.google.com",
        title = "Google",
        username = "alice@example.com",
        password = "pw5-secret",
        notes = "2FA backup",
        folderId = "f1",
        createdAtEpochMillis = 50,
        updatedAtEpochMillis = 250,
        lastUsedAtEpochMillis = 500,
    )
    private val all = listOf(e1, e2, e3, e4, e5)

    private fun ids(query: VaultSearchQuery, entries: List<VaultEntry> = all): List<String> =
        VaultSearch.filter(entries, query).entries.map { it.id }

    @Test
    fun `default query returns everything in case-insensitive title order`() {
        val result = VaultSearch.filter(all, VaultSearchQuery.all())
        assertThat(result.query).isEqualTo(VaultSearchQuery())
        assertThat(result.entries.map { it.id }).containsExactly("e3", "e1", "e2", "e5", "e4").inOrder()
        assertThat(result.count).isEqualTo(5)
        assertThat(result.isEmpty).isFalse()
        assertThat(VaultSearch.filter(emptyList(), VaultSearchQuery.all()).isEmpty).isTrue()
    }

    @Test
    fun `text search matches title site username and notes case-insensitively`() {
        assertThat(ids(VaultSearchQuery(text = "EXAMPLE")))
            .containsExactly("e3", "e1", "e2", "e5")
            .inOrder()
        assertThat(ids(VaultSearchQuery(text = "example mail"))).containsExactly("e1")
        assertThat(ids(VaultSearchQuery(text = "bob"))).containsExactly("e3")
        assertThat(ids(VaultSearchQuery(text = "192.168"))).containsExactly("e4")
        assertThat(ids(VaultSearchQuery(text = "work account"))).containsExactly("e1")
        assertThat(ids(VaultSearchQuery(text = "recovery"))).containsExactly("e3")
        assertThat(ids(VaultSearchQuery(text = "no-such-value"))).isEmpty()
    }

    @Test
    fun `multiple search terms must all match the same entry`() {
        assertThat(ids(VaultSearchQuery(text = "  example   work  "))).containsExactly("e1")
        assertThat(ids(VaultSearchQuery(text = "example alice")))
            .containsExactly("e1", "e2", "e5")
            .inOrder()
        assertThat(ids(VaultSearchQuery(text = "example zzz"))).containsExactly("e3")
    }

    @Test
    fun `notes are excluded from text search when includeNotes is false`() {
        assertThat(ids(VaultSearchQuery(text = "work", includeNotes = false))).isEmpty()
        assertThat(ids(VaultSearchQuery(text = "recovery", includeNotes = false))).isEmpty()
        assertThat(ids(VaultSearchQuery(text = "example", includeNotes = false)))
            .containsExactly("e3", "e1", "e2", "e5")
            .inOrder()
    }

    @Test
    fun `folder filter distinguishes all unfiled and a specific folder`() {
        assertThat(ids(VaultSearchQuery(folder = VaultFolderFilter.All))).hasSize(5)
        assertThat(ids(VaultSearchQuery(folder = VaultFolderFilter.Unfiled)))
            .containsExactly("e2", "e4")
            .inOrder()
        assertThat(ids(VaultSearchQuery(folder = VaultFolderFilter.InFolder("f1"))))
            .containsExactly("e1", "e5")
            .inOrder()
        assertThat(ids(VaultSearchQuery(folder = VaultFolderFilter.InFolder("f2"))))
            .containsExactly("e3")
        assertThat(ids(VaultSearchQuery(folder = VaultFolderFilter.InFolder("missing")))).isEmpty()
    }

    @Test
    fun `siteKey filter uses registrable domain normalization`() {
        assertThat(ids(VaultSearchQuery(siteKey = "example.com")))
            .containsExactly("e1", "e2")
            .inOrder()
        assertThat(ids(VaultSearchQuery(siteKey = "https://www.example.com/login")))
            .containsExactly("e1", "e2")
            .inOrder()
        assertThat(ids(VaultSearchQuery(siteKey = "google.com"))).containsExactly("e5")
        assertThat(ids(VaultSearchQuery(siteKey = "192.168.1.10"))).containsExactly("e4")
        assertThat(ids(VaultSearchQuery(siteKey = "unknown.example"))).isEmpty()
    }

    @Test
    fun `sort orders are deterministic`() {
        assertThat(ids(VaultSearchQuery(sortOrder = VaultSortOrder.TITLE_ASC)))
            .containsExactly("e3", "e1", "e2", "e5", "e4")
            .inOrder()
        assertThat(ids(VaultSearchQuery(sortOrder = VaultSortOrder.TITLE_DESC)))
            .containsExactly("e4", "e5", "e2", "e1", "e3")
            .inOrder()
        assertThat(ids(VaultSearchQuery(sortOrder = VaultSortOrder.SITE_ASC)))
            .containsExactly("e4", "e3", "e1", "e2", "e5")
            .inOrder()
        assertThat(ids(VaultSearchQuery(sortOrder = VaultSortOrder.RECENTLY_UPDATED)))
            .containsExactly("e2", "e5", "e3", "e1", "e4")
            .inOrder()
        assertThat(ids(VaultSearchQuery(sortOrder = VaultSortOrder.RECENTLY_USED)))
            .containsExactly("e2", "e5", "e1", "e4", "e3")
            .inOrder()
    }

    @Test
    fun `sorting is independent of the default Turkish locale`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val entries = listOf(
                VaultEntry("1", "example.com", "I", "u", "p"),
                VaultEntry("2", "example.com", "i", "u", "p"),
            )
            // Locale.ROOT lowercases both "I" and "i" to "i"; the default Turkish locale would
            // map "I" to dotless "ı" and reverse the expected order.
            assertThat(ids(VaultSearchQuery(sortOrder = VaultSortOrder.TITLE_ASC), entries))
                .containsExactly("1", "2")
                .inOrder()
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `combined query filters then sorts`() {
        val query = VaultSearchQuery(
            text = "example",
            folder = VaultFolderFilter.InFolder("f1"),
            sortOrder = VaultSortOrder.TITLE_DESC,
        )
        assertThat(ids(query)).containsExactly("e5", "e1").inOrder()
    }

    @Test
    fun `groupBySite groups multi-account entries and preserves order`() {
        val invalidSite = VaultEntry(
            id = "e6",
            site = "Not A Host",
            title = "Invalid",
            username = "u",
            password = "p",
        )
        val groups = groupEntriesBySite(all + invalidSite)
        assertThat(groups.keys).containsExactly(
            "example.com",
            "example.co.uk",
            "192.168.1.10",
            "google.com",
            "not a host",
        ).inOrder()
        assertThat(groups.getValue("example.com").map { it.id }).containsExactly("e1", "e2").inOrder()
        assertThat(groups.getValue("example.co.uk").map { it.id }).containsExactly("e3")
        assertThat(groups.getValue("192.168.1.10").map { it.id }).containsExactly("e4")
        assertThat(groups.getValue("google.com").map { it.id }).containsExactly("e5")
        assertThat(VaultSearch.groupBySite(emptyList())).isEmpty()
    }

    @Test
    fun `queries and folder filters validate blank identifiers`() {
        assertThrows(IllegalArgumentException::class.java) { VaultSearchQuery(siteKey = " ") }
        assertThrows(IllegalArgumentException::class.java) {
            VaultSearchQuery(folder = VaultFolderFilter.InFolder(""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            VaultSearchQuery(folder = VaultFolderFilter.InFolder("  "))
        }
    }
}
