package com.hyperdm.browser.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Browser overflow menu state and the edge-gesture route that opens it.
 *
 * The right-edge swipe outside fullscreen must reach the real overflow menu
 * ([EdgeGestureRouting.route] returning [EdgeGestureEffect.OpenBrowserMenu] with an open menu),
 * and every gesture must be suppressed while a page owns fullscreen.
 */
class EdgeGestureMenuTest {

    private fun swipe(
        startX: Float,
        startY: Float,
        dx: Float,
        dy: Float,
        width: Float = 1000f,
        height: Float = 2000f,
    ) = EdgeGestureInput(startX, startY, dx, dy, width, height)

    private val windowed = EdgeGestureContext(fullscreenActive = false)
    private val fullscreen = EdgeGestureContext(fullscreenActive = true)
    private val windowedRightSwipe = swipe(995f, 1000f, -60f, 0f)
    private val windowedLeftSwipe = swipe(5f, 1000f, 60f, 0f)

    // --- BrowserMenuState ---

    @Test
    fun `browser menu starts closed`() {
        val state = BrowserMenuState()

        assertFalse(state.open)
    }

    @Test
    fun `opened opens a closed menu and is idempotent when open`() {
        val closed = BrowserMenuState()
        val opened = closed.opened()

        assertTrue(opened.open)
        assertEquals(BrowserMenuState(open = true), opened)
        assertSame(opened, opened.opened())
    }

    @Test
    fun `dismissed closes an open menu and returns the same instance when closed`() {
        val open = BrowserMenuState(open = true)
        val closed = BrowserMenuState()

        assertEquals(BrowserMenuState(open = false), open.dismissed())
        assertSame(closed, closed.dismissed())
    }

    @Test
    fun `menu expanded reports drive the same transitions`() {
        val closed = BrowserMenuState()
        val open = BrowserMenuState(open = true)

        assertEquals(BrowserMenuState(open = true), closed.onExpandedChange(true))
        assertSame(closed, closed.onExpandedChange(false))
        assertEquals(BrowserMenuState(open = false), open.onExpandedChange(false))
        assertSame(open, open.onExpandedChange(true))
    }

    // --- EdgeGestureRouting.route: OPEN_BROWSER_MENU reaches the menu ---

    @Test
    fun `windowed right edge swipe opens the closed browser menu`() {
        val effect = EdgeGestureRouting.route(windowedRightSwipe, windowed, 1f)

        assertEquals(
            EdgeGestureEffect.OpenBrowserMenu(BrowserMenuState(open = true)),
            effect,
        )
    }

    @Test
    fun `windowed right edge swipe leaves an already open menu alone`() {
        val effect = EdgeGestureRouting.route(
            windowedRightSwipe,
            windowed,
            1f,
            BrowserMenuState(open = true),
        )

        assertEquals(EdgeGestureEffect.None, effect)
    }

    @Test
    fun `windowed left edge swipe still opens the tab list`() {
        assertEquals(
            EdgeGestureEffect.OpenTabs,
            EdgeGestureRouting.route(windowedLeftSwipe, windowed, 1f),
        )
    }

    @Test
    fun `windowed right edge swipe below the threshold does nothing`() {
        assertEquals(
            EdgeGestureEffect.None,
            EdgeGestureRouting.route(swipe(995f, 1000f, -47f, 0f), windowed, 1f),
        )
    }

    @Test
    fun `windowed top pull does nothing`() {
        assertEquals(
            EdgeGestureEffect.None,
            EdgeGestureRouting.route(swipe(500f, 10f, 0f, 200f), windowed, 1f),
        )
    }

    // --- Fullscreen: the strip, not the browser menu ---

    @Test
    fun `fullscreen top pull reveals the menu strip`() {
        assertEquals(
            EdgeGestureEffect.RevealMenuStrip,
            EdgeGestureRouting.route(swipe(500f, 10f, 0f, 100f), fullscreen, 1f),
        )
    }

    @Test
    fun `fullscreen right edge swipe reveals the menu strip not the browser menu`() {
        assertEquals(
            EdgeGestureEffect.RevealMenuStrip,
            EdgeGestureRouting.route(windowedRightSwipe, fullscreen, 1f),
        )
    }

    @Test
    fun `fullscreen right edge swipe is dropped when the strip is already visible`() {
        val stripVisible = EdgeGestureContext(fullscreenActive = true, menuStripVisible = true)

        assertEquals(
            EdgeGestureEffect.None,
            EdgeGestureRouting.route(windowedRightSwipe, stripVisible, 1f),
        )
    }

    @Test
    fun `fullscreen left edge swipe opens the tab list`() {
        assertEquals(
            EdgeGestureEffect.OpenTabs,
            EdgeGestureRouting.route(windowedLeftSwipe, fullscreen, 1f),
        )
    }

    // --- Suppression, including page-owned fullscreen ---

    @Test
    fun `page owned fullscreen suppresses the browser menu gesture`() {
        val pageFullscreen = EdgeGestureContext(
            fullscreenActive = false,
            pageOwnsFullscreen = true,
        )

        assertEquals(
            EdgeGestureEffect.None,
            EdgeGestureRouting.route(windowedRightSwipe, pageFullscreen, 1f),
        )
    }

    @Test
    fun `page owned fullscreen suppresses every fullscreen gesture`() {
        val pageFullscreen = EdgeGestureContext(
            fullscreenActive = true,
            pageOwnsFullscreen = true,
        )

        assertEquals(
            EdgeGestureEffect.None,
            EdgeGestureRouting.route(swipe(500f, 10f, 0f, 100f), pageFullscreen, 1f),
        )
        assertEquals(
            EdgeGestureEffect.None,
            EdgeGestureRouting.route(windowedLeftSwipe, pageFullscreen, 1f),
        )
        assertEquals(
            EdgeGestureEffect.None,
            EdgeGestureRouting.route(windowedRightSwipe, pageFullscreen, 1f),
        )
    }

    @Test
    fun `engine page fullscreen state feeds the gesture context`() {
        val tracker = PageFullscreenState()
        fun routeNow() = EdgeGestureRouting.route(
            windowedRightSwipe,
            EdgeGestureContext(
                fullscreenActive = false,
                pageOwnsFullscreen = tracker.isActive,
            ),
            1f,
        )

        assertEquals(
            EdgeGestureEffect.OpenBrowserMenu(BrowserMenuState(open = true)),
            routeNow(),
        )

        tracker.onFullScreenChanged(true)
        assertEquals(EdgeGestureEffect.None, routeNow())

        tracker.onFullScreenChanged(false)
        assertEquals(
            EdgeGestureEffect.OpenBrowserMenu(BrowserMenuState(open = true)),
            routeNow(),
        )

        tracker.onFullScreenChanged(true)
        tracker.onDocumentChanged()
        assertEquals(
            EdgeGestureEffect.OpenBrowserMenu(BrowserMenuState(open = true)),
            routeNow(),
        )
    }

    @Test
    fun `an open overlay suppresses the browser menu gesture`() {
        assertEquals(
            EdgeGestureEffect.None,
            EdgeGestureRouting.route(
                windowedRightSwipe,
                windowed.copy(overlayOpen = true),
                1f,
            ),
        )
    }

    @Test
    fun `disabled gestures suppress the browser menu gesture`() {
        assertEquals(
            EdgeGestureEffect.None,
            EdgeGestureRouting.route(
                windowedRightSwipe,
                windowed.copy(gesturesEnabled = false),
                1f,
            ),
        )
    }

    @Test
    fun `density scaling applies to the routed browser menu gesture`() {
        // 48 dp at density 2 is 96 px; 96 px opens the menu, 95 px does not.
        assertEquals(
            EdgeGestureEffect.OpenBrowserMenu(BrowserMenuState(open = true)),
            EdgeGestureRouting.route(
                swipe(1960f, 1000f, -96f, 0f, width = 2000f, height = 4000f),
                windowed,
                2f,
            ),
        )
        assertEquals(
            EdgeGestureEffect.None,
            EdgeGestureRouting.route(
                swipe(1960f, 1000f, -95f, 0f, width = 2000f, height = 4000f),
                windowed,
                2f,
            ),
        )
    }
}
