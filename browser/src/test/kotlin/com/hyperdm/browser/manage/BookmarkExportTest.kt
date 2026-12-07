package com.hyperdm.browser.manage

import com.hyperdm.browser.session.IdGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarkExportTest {

    private fun store(): BookmarkStore = BookmarkStore(IdGenerator.sequential("bm"))

    @Test
    fun `export contains no urls or credentials`() {
        val s = store()
        s.add("tab", "https://user:pw@example.com/a?token=secret#f", "Page")
        s.add("tab", "https://other.example.com/b", "Other")

        val exported = BookmarkExport.export(s.list())

        assertFalse(exported.contains("://"))
        assertFalse(exported.contains("@"))
        assertFalse(exported.contains("pw"))
        assertFalse(exported.contains("token=secret"))
        assertFalse(exported.contains("#f"))
        assertTrue(exported.contains("\"label\":\"example.com/…\""))
        assertTrue(exported.contains("\"label\":\"other.example.com/…\""))
        assertTrue(exported.contains("\"ts\":"))
    }

    @Test
    fun `import round-trips exported bookmarks`() {
        val s = store()
        val a = s.add("tab", "https://example.com/a", "Alpha")!!
        val b = s.add("tab", "https://example.com/b", "Beta")!!

        val imported = BookmarkExport.import(BookmarkExport.export(s.list()))

        assertEquals(2, imported.size)
        assertEquals(b.urlLabel, imported[0].urlLabel) // newest first, matching the store list
        assertEquals("Beta", imported[0].title)
        assertEquals(a.urlLabel, imported[1].urlLabel)
        assertEquals("Alpha", imported[1].title)
    }

    @Test
    fun `import skips malformed, oversized, and url-like lines`() {
        val good = """{"v":1,"label":"example.com/…","title":"T","ts":1}"""
        val malformed = """{"v":2,"label":"x","title":"y","ts":1}"""
        val urlLike = """{"v":1,"label":"https://evil.example/…","title":"y","ts":1}"""
        val credLike = """{"v":1,"label":"user@evil.example/…","title":"y","ts":1}"""
        val oversized = """{"v":1,"label":"example.com/…","title":"${"x".repeat(600)}","ts":1}"""
        val garbage = "not json at all"

        val imported = BookmarkExport.import(
            listOf(good, malformed, urlLike, credLike, oversized, garbage).joinToString("\n"),
        )

        assertEquals(1, imported.size)
        assertEquals("example.com/…", imported.single().urlLabel)
    }

    @Test
    fun `export is bounded to max rows`() {
        val s = store()
        repeat(BookmarkExport.MAX_ROWS + 10) { i ->
            s.add("tab", "https://$i.example.com", "P$i")
        }
        assertEquals(BookmarkExport.MAX_ROWS + 10, s.size())
        val lines = BookmarkExport.export(s.list()).lines().filter { it.isNotBlank() }
        assertEquals(BookmarkExport.MAX_ROWS, lines.size)
    }

    @Test
    fun `import of null or blank yields nothing`() {
        assertTrue(BookmarkExport.import(null).isEmpty())
        assertTrue(BookmarkExport.import("   \n  ").isEmpty())
    }
}
