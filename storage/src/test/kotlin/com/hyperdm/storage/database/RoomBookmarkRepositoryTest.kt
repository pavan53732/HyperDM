package com.hyperdm.storage.database

import com.google.common.truth.Truth.assertThat
import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.BookmarkStore
import com.hyperdm.browser.session.IdGenerator
import org.junit.Test

class RoomBookmarkRepositoryTest {

    private class FakeBookmarkDao : BookmarkDao {
        val rows = linkedMapOf<String, BookmarkEntity>()

        override suspend fun upsert(bookmark: BookmarkEntity) {
            rows[bookmark.id] = bookmark
        }

        override suspend fun getAll(): List<BookmarkEntity> = rows.values.toList()

        override suspend fun delete(id: String): Int = if (rows.remove(id) != null) 1 else 0

        override suspend fun clear() = rows.clear()

        override suspend fun count(): Int = rows.size
    }

    private fun bookmark(id: String = "bm-1") = Bookmark(
        id = id,
        tabId = "tab-1",
        title = "Example",
        urlLabel = "example.com/…",
        savedAtEpochMs = 42L,
        sourceUrl = "https://example.com/page",
    )

    @Test
    fun `round trips a bookmark through the dao`() {
        val dao = FakeBookmarkDao()
        val repository = RoomBookmarkRepository(dao)
        val source = bookmark()

        repository.upsert(source)

        assertThat(dao.rows.getValue("bm-1").sourceUrl).isEqualTo("https://example.com/page")
        assertThat(repository.loadAll()).containsExactly(source)

        assertThat(repository.remove("bm-1")).isTrue()
        assertThat(repository.remove("bm-1")).isFalse()
        assertThat(repository.loadAll()).isEmpty()

        repository.upsert(source)
        repository.clear()
        assertThat(dao.rows).isEmpty()
    }

    @Test
    fun `a new store over the same database sees persisted bookmarks`() {
        val dao = FakeBookmarkDao()
        val first = BookmarkStore(
            ids = IdGenerator.sequential("bm"),
            clock = { 1L },
            persistence = RoomBookmarkRepository(dao),
        )
        first.add("tab-1", "https://a.example.com", "Alpha")
        first.add("tab-2", "https://b.example.com", "Beta")

        val restarted = BookmarkStore(
            ids = IdGenerator.sequential("bm-restart"),
            clock = { 2L },
            persistence = RoomBookmarkRepository(dao),
        )

        assertThat(restarted.size()).isEqualTo(2)
        assertThat(restarted.list().map { it.sourceUrl })
            .containsExactly("https://a.example.com", "https://b.example.com")
    }
}
