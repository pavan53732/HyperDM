package com.hyperdm.browser.manage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchSelectionTest {

    @Test
    fun `selection respects the cap and retains existing rows`() {
        val sel = BatchSelection()
        for (i in 1..BatchSelection.DEFAULT_BATCH_CAP) {
            assertTrue(sel.select("id-$i"))
        }
        assertTrue(sel.isAtCap)
        assertEquals(BatchSelection.DEFAULT_BATCH_CAP, sel.count)

        // At the cap a new row is refused and existing rows stay selected.
        assertFalse(sel.select("id-over"))
        assertEquals(BatchSelection.DEFAULT_BATCH_CAP, sel.count)
        assertFalse("id-over" in sel.selectedIds)

        // Deselect then add.
        assertTrue(sel.deselect("id-1"))
        assertTrue(sel.select("id-over"))
        assertEquals(BatchSelection.DEFAULT_BATCH_CAP, sel.count)
        assertTrue("id-over" in sel.selectedIds)
    }

    @Test
    fun `confirm snapshots the selection explicitly and sends nothing`() {
        val sel = BatchSelection(clock = { 7L })
        sel.select("a")
        sel.select("b")

        val confirmed = sel.confirm()

        assertEquals(listOf("a", "b"), confirmed.ids)
        assertEquals(7L, confirmed.confirmedAtEpochMs)
        // Confirmation is review-only: the selection is untouched and nothing was enqueued.
        assertEquals(setOf("a", "b"), sel.selectedIds)
    }

    @Test
    fun `retainOnly narrows selection after review`() {
        val sel = BatchSelection()
        sel.select("a")
        sel.select("b")
        sel.select("c")

        sel.retainOnly(listOf("a", "c"))

        assertEquals(setOf("a", "c"), sel.selectedIds)
    }

    @Test
    fun `toggle and clear behave`() {
        val sel = BatchSelection()
        assertTrue(sel.toggle("a"))
        assertFalse(sel.toggle("a"))
        assertFalse("a" in sel.selectedIds)

        sel.select("b")
        sel.clear()
        assertTrue(sel.selectedIds.isEmpty())
        assertEquals(0, sel.count)
    }
}
