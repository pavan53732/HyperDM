package com.hyperdm.browser.tabs

import com.hyperdm.browser.session.PrivacyMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentlyClosedTest {

    private fun closed(id: String, index: Int = 0) = ClosedTab(
        tabId = id,
        url = "https://$id.test",
        title = "Tab $id",
        privacyMode = PrivacyMode.NORMAL,
        index = index,
    )

    @Test
    fun `recording a batch keeps newest first and enables undo`() {
        val list = RecentlyClosedTabs()
        list.record(listOf(closed("a"), closed("b")))

        assertEquals(listOf("b", "a"), list.all().map { it.tabId })
        assertTrue(list.canUndo)
        assertEquals(listOf("a", "b"), list.undoBatch().map { it.tabId })
    }

    @Test
    fun `undoLast returns the batch once and removes its entries`() {
        val list = RecentlyClosedTabs()
        list.record(listOf(closed("a"), closed("b")))

        val undone = list.undoLast()

        assertEquals(listOf("a", "b"), undone?.map { it.tabId })
        assertTrue(list.all().isEmpty())
        assertFalse(list.canUndo)
        assertNull(list.undoLast())
    }

    @Test
    fun `a later single close replaces the undo target`() {
        val list = RecentlyClosedTabs()
        list.record(listOf(closed("a")))
        list.record(listOf(closed("b")))

        assertEquals(listOf("b", "a"), list.all().map { it.tabId })
        assertEquals(listOf("b"), list.undoLast()?.map { it.tabId })
        assertEquals(listOf("a"), list.all().map { it.tabId })
        assertFalse(list.canUndo)
    }

    @Test
    fun `list is bounded and drops the oldest entries`() {
        val list = RecentlyClosedTabs(maxEntries = 3)
        list.record(listOf(closed("a")))
        list.record(listOf(closed("b")))
        list.record(listOf(closed("c")))
        list.record(listOf(closed("d")))

        assertEquals(listOf("d", "c", "b"), list.all().map { it.tabId })
    }

    @Test
    fun `take removes one entry from the list and undo batch`() {
        val list = RecentlyClosedTabs()
        list.record(listOf(closed("a"), closed("b")))

        val taken = list.take("b")

        assertEquals("b", taken?.tabId)
        assertEquals(listOf("a"), list.all().map { it.tabId })
        assertEquals(listOf("a"), list.undoBatch().map { it.tabId })
        assertNull(list.take("missing"))
    }

    @Test
    fun `re-recording the same tab id keeps one entry`() {
        val list = RecentlyClosedTabs()
        list.record(listOf(closed("a")))
        list.record(listOf(closed("a", index = 3)))

        assertEquals(1, list.all().size)
        assertEquals(3, list.all().single().index)
    }

    @Test
    fun `clear drops entries and the undo target`() {
        val list = RecentlyClosedTabs()
        list.record(listOf(closed("a")))
        list.clear()

        assertTrue(list.all().isEmpty())
        assertFalse(list.canUndo)
    }

    @Test
    fun `empty batches are ignored`() {
        val list = RecentlyClosedTabs()
        list.record(emptyList())

        assertTrue(list.all().isEmpty())
        assertFalse(list.canUndo)
    }
}
