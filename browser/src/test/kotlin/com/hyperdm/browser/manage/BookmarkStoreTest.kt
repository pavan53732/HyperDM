package com.hyperdm.browser.manage

import com.hyperdm.browser.session.IdGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarkStoreTest {

    private class FakeBookmarkPersistence : BookmarkPersistence {
        val rows = linkedMapOf<String, Bookmark>()

        override fun loadAll(): List<Bookmark> = rows.values.toList()

        override fun upsert(bookmark: Bookmark) {
            rows[bookmark.id] = bookmark
        }

        override fun remove(id: String): Boolean = rows.remove(id) != null

        override fun clear() = rows.clear()
    }

    private fun store(
        clock: () -> Long = { 0L },
        persistence: BookmarkPersistence? = null,
    ): BookmarkStore = BookmarkStore(IdGenerator.sequential("bm"), clock, persistence)

    @Test
    fun `add stores sanitized title and redacted label`() {
        val s = store()
        val b = s.add("tab-1", "https://user:pass@example.com/watch?v=1#frag", "My Page")!!
        assertEquals("example.com/…", b.urlLabel)
        assertEquals("My Page", b.title)
        assertEquals("https://example.com/watch?v=1", b.sourceUrl)
        assertFalse(b.urlLabel.contains("://"))
        assertFalse(b.urlLabel.contains("watch"))
        assertFalse(b.urlLabel.contains("user"))
        assertFalse(b.urlLabel.contains("pass"))
    }

    @Test
    fun `list returns newest first and filters by title and label`() {
        val s = store()
        val a = s.add("tab-1", "https://a.example.com", "Alpha")!!
        val b = s.add("tab-1", "https://b.example.com", "Beta")!!

        assertEquals(listOf(b.id, a.id), s.list().map { it.id })
        assertEquals(listOf(a.id), s.list("alpha").map { it.id })
        assertEquals(listOf(b.id), s.list("b.example").map { it.id })
    }

    @Test
    fun `add is idempotent for the same tab and page`() {
        val s = store()
        val a = s.add("tab-1", "https://example.com/a", "A")!!
        val again = s.add("tab-1", "https://example.com/a", "A")
        assertSame(a, again)
        assertEquals(1, s.size())
        // Same page from a different tab is a distinct record.
        val other = s.add("tab-2", "https://example.com/a", "A")!!
        assertFalse(a.id == other.id)
        assertEquals(2, s.size())
    }

    @Test
    fun `remove deletes the bookmark`() {
        val s = store()
        val a = s.add("tab-1", "https://example.com", "A")!!
        assertTrue(s.remove(a.id))
        assertFalse(s.remove(a.id))
        assertTrue(s.list().isEmpty())
    }

    @Test
    fun `store is bounded and drops oldest`() {
        var now = 0L
        val s = BookmarkStore(IdGenerator.sequential("bm"), clock = { ++now })
        repeat(BookmarkStore.MAX_BOOKMARKS + 5) { i ->
            s.add("tab-$i", "https://$i.example.com", "P$i")
        }
        assertEquals(BookmarkStore.MAX_BOOKMARKS, s.size())
        // The oldest (first-added) records were dropped to stay bounded.
        assertFalse(s.list().any { it.tabId == "tab-0" })
        assertTrue(s.list().any { it.tabId == "tab-${BookmarkStore.MAX_BOOKMARKS + 4}" })
    }

    @Test
    fun `non-http urls are rejected`() {
        assertNull(store().add("tab-1", "file:///tmp/x", "X"))
        assertNull(store().add("tab-1", "javascript:alert(1)", "X"))
        assertNull(store().add("tab-1", "", "X"))
    }

    @Test
    fun `titles are sanitized and bounded`() {
        val s = store()
        val long = "x".repeat(500)
        val b = s.add("tab-1", "https://example.com", "Line\nbreak\tctrl\u0001$long")!!
        assertFalse(b.title.contains('\n'))
        assertFalse(b.title.contains('\u0001'))
        assertTrue(b.title.length <= UrlSanitizer.MAX_TITLE_LENGTH)
    }

    @Test
    fun `bookmarks persist across store instances`() {
        val db = FakeBookmarkPersistence()
        val first = store(persistence = db)
        val a = first.add("tab-1", "https://a.example.com", "Alpha")!!
        first.add("tab-2", "https://b.example.com", "Beta")

        val restarted = store(persistence = db)

        assertEquals(2, restarted.size())
        assertEquals(listOf("b.example.com/…", "a.example.com/…"), restarted.list().map { it.urlLabel })
        assertEquals(a.sourceUrl, restarted.get(a.id)?.sourceUrl)
    }

    @Test
    fun `removal and clear are mirrored to persistence`() {
        val db = FakeBookmarkPersistence()
        val s = store(persistence = db)
        val a = s.add("tab-1", "https://a.example.com", "Alpha")!!
        s.add("tab-2", "https://b.example.com", "Beta")

        assertTrue(s.remove(a.id))
        assertEquals(1, db.rows.size)

        s.clear()
        assertTrue(db.rows.isEmpty())
        assertEquals(0, store(persistence = db).size())
    }

    @Test
    fun `bounded eviction also removes from persistence`() {
        var now = 0L
        val db = FakeBookmarkPersistence()
        val s = BookmarkStore(IdGenerator.sequential("bm"), clock = { ++now }, persistence = db)
        repeat(BookmarkStore.MAX_BOOKMARKS + 3) { i ->
            s.add("tab-$i", "https://$i.example.com", "P$i")
        }

        assertEquals(BookmarkStore.MAX_BOOKMARKS, db.rows.size)
        assertFalse(db.rows.values.any { it.tabId == "tab-0" })
        assertEquals(BookmarkStore.MAX_BOOKMARKS, store(persistence = db).size())
    }
}
