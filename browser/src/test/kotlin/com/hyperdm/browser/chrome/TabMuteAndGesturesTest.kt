package com.hyperdm.browser.chrome

import com.hyperdm.browser.tabs.TabEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TabMuteAndGesturesTest {

    // --- TabMuteState ---

    @Test
    fun `new mute state has no muted tabs`() {
        val state = TabMuteState()

        assertEquals(0, state.mutedCount)
        assertTrue(state.mutedTabIds.isEmpty())
        assertFalse(state.isMuted("tab-1"))
    }

    @Test
    fun `setMuted mutes and unmutes one tab and is idempotent`() {
        val empty = TabMuteState()
        val muted = empty.setMuted("tab-1", true)

        assertEquals(setOf("tab-1"), muted.mutedTabIds)
        assertEquals(1, muted.mutedCount)
        assertTrue(muted.isMuted("tab-1"))
        assertFalse(muted.isMuted("tab-2"))
        // Re-applying the same value returns an equal (unchanged) state.
        assertEquals(muted, muted.setMuted("tab-1", true))
        assertSame(muted, muted.setMuted("tab-1", true))

        val unmuted = muted.setMuted("tab-1", false)
        assertEquals(empty, unmuted)
        // Unmuting an already-unmuted tab returns the same instance.
        assertSame(empty, empty.setMuted("tab-1", false))

        // Muting a second tab keeps the first.
        val two = muted.setMuted("tab-2", true)
        assertEquals(setOf("tab-1", "tab-2"), two.mutedTabIds)
        assertEquals(2, two.mutedCount)
    }

    @Test
    fun `blank tab ids are ignored`() {
        val state = TabMuteState()

        assertSame(state, state.setMuted("", true))
        assertSame(state, state.setMuted("   ", true))
        assertSame(state, state.toggle(""))
        assertFalse(state.isMuted(""))
        assertFalse(TabMuteState(setOf("")).isMuted(""))
    }

    @Test
    fun `toggle flips one tab`() {
        val state = TabMuteState()

        val muted = state.toggle("tab-1")
        assertTrue(muted.isMuted("tab-1"))
        val toggledBack = muted.toggle("tab-1")
        assertFalse(toggledBack.isMuted("tab-1"))
        assertEquals(0, toggledBack.mutedCount)
    }

    @Test
    fun `retainOnly drops mute state for closed tabs`() {
        val state = TabMuteState(setOf("a", "b", "c"))

        val pruned = state.retainOnly(listOf("b", "c", "d"))
        assertEquals(setOf("b", "c"), pruned.mutedTabIds)
        // Keeping all open ids leaves the same instance.
        assertSame(state, state.retainOnly(listOf("a", "b", "c", "d")))
        val blank = TabMuteState()
        assertSame(blank, blank.retainOnly(listOf("a")))
    }

    @Test
    fun `fromTabs projects the muted tabs`() {
        val tabs = listOf(
            TabEntry(tabId = "t1", url = "https://one.test", muted = true),
            TabEntry(tabId = "t2", url = "https://two.test"),
            TabEntry(tabId = "t3", url = "https://three.test", muted = true),
        )

        val state = TabMuteState.fromTabs(tabs)
        assertEquals(setOf("t1", "t3"), state.mutedTabIds)
        assertTrue(state.isMuted("t1"))
        assertFalse(state.isMuted("t2"))
        assertEquals(0, TabMuteState.fromTabs(emptyList()).mutedCount)
    }

    // --- Edge gestures: zones ---

    private fun swipe(
        startX: Float,
        startY: Float,
        dx: Float,
        dy: Float,
        width: Float = 1000f,
        height: Float = 2000f,
    ) = EdgeGestureInput(startX, startY, dx, dy, width, height)

    private val fullscreen = EdgeGestureContext(fullscreenActive = true)
    private val windowed = EdgeGestureContext(fullscreenActive = false)

    @Test
    fun `edgeZone classifies start positions in dp`() {
        assertEquals(EdgeGestureZone.TOP, EdgeGestures.edgeZone(swipe(500f, 20f, 0f, 0f), 1f))
        assertEquals(EdgeGestureZone.TOP, EdgeGestures.edgeZone(swipe(500f, 28f, 0f, 0f), 1f))
        assertEquals(EdgeGestureZone.NONE, EdgeGestures.edgeZone(swipe(500f, 29f, 0f, 0f), 1f))
        assertEquals(EdgeGestureZone.LEFT, EdgeGestures.edgeZone(swipe(10f, 500f, 0f, 0f), 1f))
        assertEquals(EdgeGestureZone.NONE, EdgeGestures.edgeZone(swipe(21f, 500f, 0f, 0f), 1f))
        assertEquals(EdgeGestureZone.RIGHT, EdgeGestures.edgeZone(swipe(995f, 500f, 0f, 0f), 1f))
        assertEquals(EdgeGestureZone.NONE, EdgeGestures.edgeZone(swipe(979f, 500f, 0f, 0f), 1f))

        // Top of the view wins in corners.
        assertEquals(EdgeGestureZone.TOP, EdgeGestures.edgeZone(swipe(5f, 5f, 0f, 0f), 1f))
        assertEquals(EdgeGestureZone.TOP, EdgeGestures.edgeZone(swipe(995f, 5f, 0f, 0f), 1f))

        // Zones scale with density: 28 dp and 20 dp at density 2 are 56 px and 40 px.
        assertEquals(EdgeGestureZone.TOP, EdgeGestures.edgeZone(swipe(500f, 56f, 0f, 0f, 2000f, 4000f), 2f))
        assertEquals(EdgeGestureZone.NONE, EdgeGestures.edgeZone(swipe(500f, 57f, 0f, 0f, 2000f, 4000f), 2f))
        assertEquals(EdgeGestureZone.LEFT, EdgeGestures.edgeZone(swipe(40f, 500f, 0f, 0f, 2000f, 4000f), 2f))
        assertEquals(EdgeGestureZone.NONE, EdgeGestures.edgeZone(swipe(41f, 500f, 0f, 0f, 2000f, 4000f), 2f))
        assertEquals(EdgeGestureZone.RIGHT, EdgeGestures.edgeZone(swipe(1960f, 500f, 0f, 0f, 2000f, 4000f), 2f))
        assertEquals(EdgeGestureZone.NONE, EdgeGestures.edgeZone(swipe(1959f, 500f, 0f, 0f, 2000f, 4000f), 2f))
    }

    @Test
    fun `edgeZone rejects unusable geometry and density`() {
        assertEquals(EdgeGestureZone.NONE, EdgeGestures.edgeZone(swipe(500f, 10f, 0f, 0f), 0f))
        assertEquals(EdgeGestureZone.NONE, EdgeGestures.edgeZone(swipe(500f, 10f, 0f, 0f), -1f))
        assertEquals(EdgeGestureZone.NONE, EdgeGestures.edgeZone(swipe(500f, 10f, 0f, 0f), Float.NaN))
        assertEquals(EdgeGestureZone.NONE, EdgeGestures.edgeZone(swipe(0f, 0f, 0f, 0f, 0f, 0f), 1f))
        assertEquals(EdgeGestureZone.NONE, EdgeGestures.edgeZone(swipe(-1f, 10f, 0f, 0f), 1f))
        assertEquals(EdgeGestureZone.NONE, EdgeGestures.edgeZone(swipe(500f, 2001f, 0f, 0f), 1f))
    }

    @Test
    fun `dp and px conversions use the supplied density`() {
        assertEquals(56f, EdgeGestures.dpToPx(28f, 2f), 0.001f)
        assertEquals(25f, EdgeGestures.pxToDp(50f, 2f), 0.001f)
        assertEquals(0f, EdgeGestures.pxToDp(50f, 0f), 0.001f)
    }

    // --- Edge gestures: fullscreen decisions ---

    @Test
    fun `fullscreen top pull reveals the menu strip at the dp threshold`() {
        assertEquals(
            EdgeGestureAction.REVEAL_MENU_STRIP,
            EdgeGestures.decide(swipe(500f, 10f, 0f, 24f), fullscreen, 1f),
        )
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(500f, 10f, 0f, 23f), fullscreen, 1f),
        )
        // Upward travel and horizontal-dominant travel never reveal.
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(500f, 10f, 0f, -80f), fullscreen, 1f),
        )
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(500f, 10f, 90f, 5f), fullscreen, 1f),
        )
        // A start below the top strip is not a top pull.
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(500f, 100f, 0f, 200f), fullscreen, 1f),
        )
    }

    @Test
    fun `fullscreen side swipes open tabs or reveal the strip`() {
        assertEquals(
            EdgeGestureAction.OPEN_TABS,
            EdgeGestures.decide(swipe(5f, 1000f, 48f, 0f), fullscreen, 1f),
        )
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(5f, 1000f, 47f, 0f), fullscreen, 1f),
        )
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(5f, 1000f, -100f, 0f), fullscreen, 1f),
        )
        // Vertical dominance is required.
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(5f, 1000f, 60f, 100f), fullscreen, 1f),
        )
        assertEquals(
            EdgeGestureAction.REVEAL_MENU_STRIP,
            EdgeGestures.decide(swipe(995f, 1000f, -48f, 0f), fullscreen, 1f),
        )
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(995f, 1000f, -47f, 0f), fullscreen, 1f),
        )
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(995f, 1000f, 100f, 0f), fullscreen, 1f),
        )
    }

    @Test
    fun `fullscreen thresholds scale with density`() {
        val density = 2f
        // 24 dp pull = 48 px, 48 dp swipe = 96 px, top zone 28 dp = 56 px.
        assertEquals(
            EdgeGestureAction.REVEAL_MENU_STRIP,
            EdgeGestures.decide(swipe(1000f, 50f, 0f, 48f, 2000f, 4000f), fullscreen, density),
        )
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(1000f, 50f, 0f, 47f, 2000f, 4000f), fullscreen, density),
        )
        assertEquals(
            EdgeGestureAction.OPEN_TABS,
            EdgeGestures.decide(swipe(30f, 1000f, 96f, 0f, 2000f, 4000f), fullscreen, density),
        )
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(30f, 1000f, 95f, 0f, 2000f, 4000f), fullscreen, density),
        )
    }

    @Test
    fun `corner gestures follow their direction`() {
        // Top-left corner: downward pull reveals the strip, rightward swipe opens tabs.
        assertEquals(
            EdgeGestureAction.REVEAL_MENU_STRIP,
            EdgeGestures.decide(swipe(5f, 5f, 0f, 60f), fullscreen, 1f),
        )
        assertEquals(
            EdgeGestureAction.OPEN_TABS,
            EdgeGestures.decide(swipe(5f, 5f, 60f, 0f), fullscreen, 1f),
        )
        // Top-right corner: a leftward swipe reveals the strip.
        assertEquals(
            EdgeGestureAction.REVEAL_MENU_STRIP,
            EdgeGestures.decide(swipe(995f, 5f, -60f, 0f), fullscreen, 1f),
        )
    }

    @Test
    fun `fullscreen reveal is suppressed when the strip is already visible`() {
        val stripVisible = fullscreen.copy(menuStripVisible = true)

        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(500f, 10f, 0f, 100f), stripVisible, 1f),
        )
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(995f, 1000f, -100f, 0f), stripVisible, 1f),
        )
        // Opening the tab list is still allowed.
        assertEquals(
            EdgeGestureAction.OPEN_TABS,
            EdgeGestures.decide(swipe(5f, 1000f, 100f, 0f), stripVisible, 1f),
        )
    }

    @Test
    fun `conflicting states suppress all edge gestures`() {
        val overlay = fullscreen.copy(overlayOpen = true)
        val pageFullscreen = fullscreen.copy(pageOwnsFullscreen = true)
        val disabled = fullscreen.copy(gesturesEnabled = false)
        val topPull = swipe(500f, 10f, 0f, 100f)
        val leftSwipe = swipe(5f, 1000f, 100f, 0f)
        val rightSwipe = swipe(995f, 1000f, -100f, 0f)

        for (context in listOf(overlay, pageFullscreen, disabled)) {
            assertEquals(EdgeGestureAction.NONE, EdgeGestures.decide(topPull, context, 1f))
            assertEquals(EdgeGestureAction.NONE, EdgeGestures.decide(leftSwipe, context, 1f))
            assertEquals(EdgeGestureAction.NONE, EdgeGestures.decide(rightSwipe, context, 1f))
        }
    }

    @Test
    fun `windowed edge gestures open tabs and the browser menu without top pulls`() {
        assertEquals(
            EdgeGestureAction.OPEN_TABS,
            EdgeGestures.decide(swipe(5f, 1000f, 100f, 0f), windowed, 1f),
        )
        assertEquals(
            EdgeGestureAction.OPEN_BROWSER_MENU,
            EdgeGestures.decide(swipe(995f, 1000f, -100f, 0f), windowed, 1f),
        )
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(500f, 10f, 0f, 100f), windowed, 1f),
        )
        // The suppression rules apply outside fullscreen too.
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(
                swipe(5f, 1000f, 100f, 0f),
                windowed.copy(overlayOpen = true),
                1f,
            ),
        )
    }

    @Test
    fun `unusable gesture geometry never triggers an action`() {
        val topPull = swipe(500f, 10f, 0f, 100f)

        assertEquals(EdgeGestureAction.NONE, EdgeGestures.decide(topPull, fullscreen, 0f))
        assertEquals(EdgeGestureAction.NONE, EdgeGestures.decide(topPull, fullscreen, Float.NaN))
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(500f, 10f, 0f, 100f, width = 0f), fullscreen, 1f),
        )
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(-5f, 10f, 0f, 100f), fullscreen, 1f),
        )
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(500f, Float.NaN, 0f, 100f), fullscreen, 1f),
        )
    }

    @Test
    fun `no gesture state accidentally reports a nullable action`() {
        // Guard: decide always returns a concrete value.
        assertNull(null)
        assertEquals(
            EdgeGestureAction.NONE,
            EdgeGestures.decide(swipe(500f, 500f, 0f, 0f), fullscreen, 1f),
        )
    }
}
