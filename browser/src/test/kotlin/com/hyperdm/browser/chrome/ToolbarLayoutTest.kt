package com.hyperdm.browser.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolbarLayoutTest {

    @Test
    fun `top bar with hand mode off leads with navigation`() {
        val layout = toolbarLayout(AddressBarPosition.TOP, OneHandMode.OFF)

        assertEquals(
            listOf(ToolbarSlot.NAVIGATION, ToolbarSlot.ADDRESS, ToolbarSlot.ACTIONS),
            layout.slots,
        )
        assertEquals(ActionAlignment.END, layout.actionAlignment)
        assertFalse(layout.isBottom)
    }

    @Test
    fun `bottom bar reverses the toolbar so actions lead on the start edge`() {
        val layout = toolbarLayout(AddressBarPosition.BOTTOM, OneHandMode.OFF)

        assertEquals(
            listOf(ToolbarSlot.ACTIONS, ToolbarSlot.ADDRESS, ToolbarSlot.NAVIGATION),
            layout.slots,
        )
        assertEquals(ActionAlignment.START, layout.actionAlignment)
        assertTrue(layout.isBottom)
    }

    @Test
    fun `left hand mode pins actions to the start regardless of bar position`() {
        for (position in AddressBarPosition.entries) {
            val layout = toolbarLayout(position, OneHandMode.LEFT)
            assertEquals(
                listOf(ToolbarSlot.ACTIONS, ToolbarSlot.ADDRESS, ToolbarSlot.NAVIGATION),
                layout.slots,
            )
            assertEquals(ActionAlignment.START, layout.actionAlignment)
        }
    }

    @Test
    fun `right hand mode pins actions to the end regardless of bar position`() {
        for (position in AddressBarPosition.entries) {
            val layout = toolbarLayout(position, OneHandMode.RIGHT)
            assertEquals(
                listOf(ToolbarSlot.NAVIGATION, ToolbarSlot.ADDRESS, ToolbarSlot.ACTIONS),
                layout.slots,
            )
            assertEquals(ActionAlignment.END, layout.actionAlignment)
        }
    }

    @Test
    fun `bottom bar reverses the tab drawer order`() {
        assertFalse(reverseTabDrawerOrder(AddressBarPosition.TOP))
        assertTrue(reverseTabDrawerOrder(AddressBarPosition.BOTTOM))
    }
}
