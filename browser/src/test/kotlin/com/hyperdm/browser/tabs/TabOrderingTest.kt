package com.hyperdm.browser.tabs

import com.hyperdm.browser.session.PrivacyMode
import org.junit.Assert.assertEquals
import org.junit.Test

class TabOrderingTest {

    @Test
    fun `movedOrder moves forward and backward`() {
        val ids = listOf("a", "b", "c", "d")

        assertEquals(listOf("b", "c", "a", "d"), movedOrder(ids, 0, 2))
        assertEquals(listOf("a", "d", "b", "c"), movedOrder(ids, 3, 1))
        assertEquals(ids, movedOrder(ids, 1, 1))
    }

    @Test
    fun `movedOrder clamps out of range indexes and ignores invalid sources`() {
        val ids = listOf("a", "b", "c")

        assertEquals(listOf("b", "c", "a"), movedOrder(ids, 0, 99))
        assertEquals(listOf("c", "a", "b"), movedOrder(ids, 2, -5))
        assertEquals(ids, movedOrder(ids, 7, 0))
        assertEquals(emptyList<String>(), movedOrder(emptyList(), 0, 1))
    }

    @Test
    fun `orderAfterInsert inserts after the anchor or appends`() {
        val ids = listOf("a", "b", "c")

        assertEquals(listOf("a", "new", "b", "c"), orderAfterInsert(ids, "new", "a"))
        assertEquals(listOf("a", "b", "new", "c"), orderAfterInsert(ids, "new", "b"))
        assertEquals(listOf("a", "b", "c", "new"), orderAfterInsert(ids, "new", "missing"))
        assertEquals(listOf("a", "b", "c", "new"), orderAfterInsert(ids, "new", null))
    }

    @Test
    fun `tabLinksText lists non blank urls one per line`() {
        val tabs = listOf(
            TabEntry(tabId = "1", url = "https://a.test"),
            TabEntry(tabId = "2", url = "  "),
            TabEntry(tabId = "3", url = " https://b.test/x "),
        )

        assertEquals("https://a.test\nhttps://b.test/x", tabLinksText(tabs))
        assertEquals("", tabLinksText(emptyList()))
    }

    @Test
    fun `toClosedTab snapshots the restorable fields and position`() {
        val entry = TabEntry(
            tabId = "tab-4",
            url = "https://a.test",
            title = "A",
            privacyMode = PrivacyMode.PRIVATE,
            muted = true,
            desktopMode = true,
        )

        val closed = entry.toClosedTab(index = 2)

        assertEquals("tab-4", closed.tabId)
        assertEquals("https://a.test", closed.url)
        assertEquals("A", closed.title)
        assertEquals(PrivacyMode.PRIVATE, closed.privacyMode)
        assertEquals(true, closed.muted)
        assertEquals(true, closed.desktopMode)
        assertEquals(2, closed.index)
    }
}
