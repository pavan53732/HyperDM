package com.hyperdm.storage.database

import com.google.common.truth.Truth.assertThat
import com.hyperdm.browser.manage.BrowserHistory
import com.hyperdm.browser.manage.HistoryEntry
import com.hyperdm.browser.session.IdGenerator
import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.session.TabSession
import org.junit.Test

class RoomHistoryRepositoryTest {

    private class FakeHistoryDao : HistoryDao {
        val rows = linkedMapOf<String, HistoryEntity>()

        override suspend fun insert(entry: HistoryEntity) {
            rows[entry.id] = entry
        }

        override suspend fun getAll(): List<HistoryEntity> = rows.values.toList()

        override suspend fun delete(id: String): Int = if (rows.remove(id) != null) 1 else 0

        override suspend fun clear() = rows.clear()

        override suspend fun count(): Int = rows.size
    }

    private fun entry(id: String = "h-1") = HistoryEntry(
        id = id,
        tabId = "tab-1",
        urlLabel = "example.com/…",
        title = "Example",
        visitedAtEpochMs = 42L,
        sourceUrl = "https://example.com/page",
    )

    private fun tab(id: String, isPrivate: Boolean = false, url: String = "https://example.com"): TabSession {
        val t = TabSession.create(
            tabId = id,
            privacyMode = if (isPrivate) PrivacyMode.PRIVATE else PrivacyMode.NORMAL,
        )
        t.onTopLevelNavigationCommitted(url)
        t.onTitleChanged("Title")
        return t
    }

    @Test
    fun `round trips a history entry through the dao`() {
        val dao = FakeHistoryDao()
        val repository = RoomHistoryRepository(dao)
        val source = entry()

        repository.insert(source)

        assertThat(dao.rows.getValue("h-1").sourceUrl).isEqualTo("https://example.com/page")
        assertThat(repository.loadAll()).containsExactly(source)

        assertThat(repository.remove("h-1")).isTrue()
        assertThat(repository.remove("h-1")).isFalse()
        assertThat(repository.loadAll()).isEmpty()

        repository.insert(source)
        repository.clear()
        assertThat(dao.rows).isEmpty()
    }

    @Test
    fun `a new recorder over the same database sees persisted ordinary visits`() {
        val dao = FakeHistoryDao()
        val first = BrowserHistory(
            ids = IdGenerator.sequential("h"),
            clock = { 1L },
            persistence = RoomHistoryRepository(dao),
        )
        first.recordCommittedVisit(tab("t1", url = "https://a.example.com"), "https://a.example.com")
        first.recordCommittedVisit(tab("t2", url = "https://b.example.com"), "https://b.example.com")
        first.recordCommittedVisit(
            tab("p", isPrivate = true, url = "https://secret.example.com"),
            "https://secret.example.com",
        )

        val restarted = BrowserHistory(
            ids = IdGenerator.sequential("h-restart"),
            clock = { 2L },
            persistence = RoomHistoryRepository(dao),
        )

        assertThat(restarted.size()).isEqualTo(2)
        assertThat(restarted.recent().map { it.sourceUrl })
            .containsExactly("https://b.example.com", "https://a.example.com")
        assertThat(dao.rows.values.map { it.sourceUrl }).doesNotContain("https://secret.example.com")
    }
}
