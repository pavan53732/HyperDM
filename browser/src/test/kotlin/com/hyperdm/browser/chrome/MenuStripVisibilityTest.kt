package com.hyperdm.browser.chrome

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MenuStripVisibilityTest {

    @Test
    fun `strip starts visible`() {
        assertTrue(MenuStripState().visible)
    }

    @Test
    fun `scrolling down past the threshold hides the strip`() {
        val hidden = MenuStripController.onScroll(MenuStripState(), scrollY = 100, hideOnScroll = true)

        assertFalse(hidden.visible)
        assertTrue(MenuStripController.reveal(hidden).visible)
    }

    @Test
    fun `small scroll changes do not toggle the strip`() {
        val state = MenuStripController.onScroll(MenuStripState(), scrollY = 10, hideOnScroll = true)

        assertTrue(state.visible)
        val stillVisible = MenuStripController.onScroll(state, scrollY = 25, hideOnScroll = true)
        assertTrue(stillVisible.visible)
    }

    @Test
    fun `scrolling up past the threshold shows the strip again`() {
        val hidden = MenuStripController.onScroll(MenuStripState(), scrollY = 100, hideOnScroll = true)
        val shown = MenuStripController.onScroll(hidden, scrollY = 70, hideOnScroll = true)

        assertTrue(shown.visible)
    }

    @Test
    fun `returning to the top always shows the strip`() {
        val hidden = MenuStripController.onScroll(MenuStripState(), scrollY = 100, hideOnScroll = true)
        val top = MenuStripController.onScroll(hidden, scrollY = 0, hideOnScroll = true)

        assertTrue(top.visible)
    }

    @Test
    fun `disabled hide on scroll keeps the strip visible`() {
        val state = MenuStripController.onScroll(
            MenuStripState(visible = false, lastScrollY = 100),
            scrollY = 500,
            hideOnScroll = false,
        )

        assertTrue(state.visible)
    }
}
