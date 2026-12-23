package com.hyperdm.browser.chrome

import com.hyperdm.browser.tabs.TabEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TabSwipeTest {

    private fun tabs(count: Int): List<TabEntry> =
        (1..count).map { TabEntry(tabId = "tab-$it", url = "https://$it.test") }

    @Test
    fun `next and previous cycle through the tab strip`() {
        val list = tabs(3)

        assertEquals("tab-2", adjacentTabId(list, "tab-1", TabSwipeDirection.NEXT))
        assertEquals("tab-1", adjacentTabId(list, "tab-3", TabSwipeDirection.NEXT))
        assertEquals("tab-2", adjacentTabId(list, "tab-3", TabSwipeDirection.PREVIOUS))
        assertEquals("tab-3", adjacentTabId(list, "tab-1", TabSwipeDirection.PREVIOUS))
    }

    @Test
    fun `fewer than two tabs never switches`() {
        assertNull(adjacentTabId(emptyList(), "tab-1", TabSwipeDirection.NEXT))
        assertNull(adjacentTabId(tabs(1), "tab-1", TabSwipeDirection.NEXT))
        assertNull(adjacentTabId(tabs(1), "tab-1", TabSwipeDirection.PREVIOUS))
    }

    @Test
    fun `no selection picks the first or last tab`() {
        val list = tabs(3)

        assertEquals("tab-1", adjacentTabId(list, null, TabSwipeDirection.NEXT))
        assertEquals("tab-3", adjacentTabId(list, null, TabSwipeDirection.PREVIOUS))
    }

    @Test
    fun `unknown selection falls back to the ends`() {
        val list = tabs(3)

        assertEquals("tab-1", adjacentTabId(list, "missing", TabSwipeDirection.NEXT))
        assertEquals("tab-3", adjacentTabId(list, "missing", TabSwipeDirection.PREVIOUS))
    }

    @Test
    fun `swipe direction requires the threshold`() {
        assertNull(tabSwipeDirection(0f))
        assertNull(tabSwipeDirection(71f))
        assertNull(tabSwipeDirection(-71f))
        assertEquals(TabSwipeDirection.NEXT, tabSwipeDirection(-72f))
        assertEquals(TabSwipeDirection.PREVIOUS, tabSwipeDirection(72f))
        assertEquals(TabSwipeDirection.NEXT, tabSwipeDirection(-200f, threshold = 50f))
    }
}
