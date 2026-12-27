package com.hyperdm.browser.chrome

import com.hyperdm.browser.tabs.TabEntry
import kotlin.math.abs

/**
 * Pure, immutable per-tab mute state keyed by tab id (2.2.17: mute/unmute an individual tab from
 * the browser menu, address bar, or shortcut strip).
 *
 * The live mute path is [com.hyperdm.browser.tabs.TabManager] -> `TabEntry.muted` ->
 * `TabEngine.setMuted`; this value type is the deterministic projection the menu/address-bar and
 * shortcut-strip entry points can share (compute the next state, then call
 * `BrowserViewModel.setTabMuted(tabId, next)`). Blank ids are ignored, and every operation returns
 * an equal instance when nothing changes so Compose state does not churn.
 */
data class TabMuteState(val mutedTabIds: Set<String> = emptySet()) {

    /** Number of tabs currently muted. */
    val mutedCount: Int get() = mutedTabIds.size

    /** True when [tabId] is a muted tab. */
    fun isMuted(tabId: String): Boolean = tabId.isNotBlank() && tabId in mutedTabIds

    /** Returns the state with [tabId] muted ([muted] = true) or unmuted; blank ids are ignored. */
    fun setMuted(tabId: String, muted: Boolean): TabMuteState {
        if (tabId.isBlank()) return this
        if (muted == (tabId in mutedTabIds)) return this
        return copy(
            mutedTabIds = if (muted) mutedTabIds + tabId else mutedTabIds - tabId,
        )
    }

    /** Flips one tab's mute state; blank ids are ignored. */
    fun toggle(tabId: String): TabMuteState = setMuted(tabId, !isMuted(tabId))

    /**
     * Drops ids for tabs that are no longer open, so a closed tab's mute never leaks onto a reused
     * id. Returns the same instance when nothing is dropped.
     */
    fun retainOnly(openTabIds: Collection<String>): TabMuteState {
        if (mutedTabIds.isEmpty()) return this
        val open = openTabIds.toSet()
        val kept = mutedTabIds.filterTo(HashSet()) { it in open }
        return if (kept.size == mutedTabIds.size) this else copy(mutedTabIds = kept)
    }

    companion object {
        /** Projects the muted tabs out of a tab list (for example `TabsViewModel.tabs`). */
        fun fromTabs(tabs: List<TabEntry>): TabMuteState =
            TabMuteState(tabs.asSequence().filter { it.muted }.map { it.tabId }.toSet())
    }
}

/** Which edge a fullscreen or webpage gesture started in. */
enum class EdgeGestureZone {
    NONE,
    TOP,
    LEFT,
    RIGHT,
}

/** What an edge/pull gesture should do when it completes. */
enum class EdgeGestureAction {
    /** No action: wrong direction, below threshold, or suppressed in the current state. */
    NONE,

    /** Fullscreen: reveal the hidden fullscreen menu strip. */
    REVEAL_MENU_STRIP,

    /** Open the tab list (left edge swipe in). */
    OPEN_TABS,

    /** Not fullscreen: open the browser menu from the right edge (2.2.5). */
    OPEN_BROWSER_MENU,
}

/**
 * One completed gesture in view pixels. [deltaX] is total horizontal travel (positive = rightward)
 * and [deltaY] total vertical travel (positive = downward).
 */
data class EdgeGestureInput(
    val startX: Float,
    val startY: Float,
    val deltaX: Float,
    val deltaY: Float,
    val viewWidth: Float,
    val viewHeight: Float,
)

/**
 * Browser state that can suppress edge gestures (2.2.5 / 2.2.18).
 *
 * [overlayOpen] (protection panel, dialog) and [pageOwnsFullscreen] (page/video fullscreen) are
 * conflicting immersive states that consume touches, so gestures are suppressed. [gesturesEnabled]
 * is the optional user toggle to disable edge gestures, and [menuStripVisible] makes a reveal
 * gesture a no-op when the strip is already shown.
 */
data class EdgeGestureContext(
    val fullscreenActive: Boolean = false,
    val gesturesEnabled: Boolean = true,
    val overlayOpen: Boolean = false,
    val pageOwnsFullscreen: Boolean = false,
    val menuStripVisible: Boolean = false,
)

/**
 * Deterministic edge/pull gesture decisions in density-independent thresholds (2.2.5).
 *
 * Zones and thresholds are expressed in dp and converted with the supplied display density, so
 * the same gesture feels consistent across screens. Defaults match the inline fullscreen gesture
 * thresholds that previously existed in `BrowserScreen` (28 dp top strip, 20 dp side strips,
 * 24 px/48 px thresholds at density 1).
 */
object EdgeGestures {
    const val TOP_EDGE_ZONE_DP: Float = 28f
    const val SIDE_EDGE_ZONE_DP: Float = 20f
    const val TOP_PULL_THRESHOLD_DP: Float = 24f
    const val SIDE_SWIPE_THRESHOLD_DP: Float = 48f

    /** Converts dp to pixels with [density]. */
    fun dpToPx(dp: Float, density: Float): Float = dp * density

    /** Converts pixels to dp with [density]; returns 0 for a non-positive density. */
    fun pxToDp(px: Float, density: Float): Float = if (density > 0f) px / density else 0f

    /** Geometric edge zone of the gesture's start point. Top wins over side zones at corners. */
    fun edgeZone(input: EdgeGestureInput, density: Float): EdgeGestureZone {
        if (!isUsable(input, density)) return EdgeGestureZone.NONE
        val topZone = dpToPx(TOP_EDGE_ZONE_DP, density)
        val sideZone = dpToPx(SIDE_EDGE_ZONE_DP, density)
        return when {
            input.startY <= topZone -> EdgeGestureZone.TOP
            input.startX <= sideZone -> EdgeGestureZone.LEFT
            input.startX >= input.viewWidth - sideZone -> EdgeGestureZone.RIGHT
            else -> EdgeGestureZone.NONE
        }
    }

    /**
     * Decides the action for a completed gesture, or [EdgeGestureAction.NONE].
     *
     * In fullscreen: pulling down from the top zone reveals the hidden menu strip; swiping in
     * from the left edge opens the tab list; swiping in from the right edge reveals the strip.
     * Outside fullscreen (the address bar is visible): the left edge opens the tab list and the
     * right edge opens the browser menu; top pulls do nothing.
     *
     * Suppressed ([EdgeGestureAction.NONE]) when gestures are disabled, an overlay or a
     * page-owned fullscreen is active, the start point is outside the view, the density or view is
     * unusable, the travel is below the dp threshold, or the travel is not dominant in the
     * gesture's direction. A fullscreen reveal is also suppressed when the strip is already visible.
     */
    fun decide(
        input: EdgeGestureInput,
        context: EdgeGestureContext,
        density: Float,
    ): EdgeGestureAction {
        if (!context.gesturesEnabled) return EdgeGestureAction.NONE
        if (context.overlayOpen || context.pageOwnsFullscreen) return EdgeGestureAction.NONE
        if (!isUsable(input, density)) return EdgeGestureAction.NONE

        val topZone = dpToPx(TOP_EDGE_ZONE_DP, density)
        val sideZone = dpToPx(SIDE_EDGE_ZONE_DP, density)
        val pullThreshold = dpToPx(TOP_PULL_THRESHOLD_DP, density)
        val swipeThreshold = dpToPx(SIDE_SWIPE_THRESHOLD_DP, density)

        val inTopZone = input.startY <= topZone
        val inLeftZone = input.startX <= sideZone
        val inRightZone = input.startX >= input.viewWidth - sideZone
        val pulledDown = input.deltaY >= pullThreshold && input.deltaY > abs(input.deltaX)
        val swipedRight = input.deltaX >= swipeThreshold && input.deltaX > abs(input.deltaY)
        val swipedLeft = input.deltaX <= -swipeThreshold && -input.deltaX > abs(input.deltaY)

        if (context.fullscreenActive) {
            if (inTopZone && pulledDown) {
                return if (context.menuStripVisible) {
                    EdgeGestureAction.NONE
                } else {
                    EdgeGestureAction.REVEAL_MENU_STRIP
                }
            }
            if (inLeftZone && swipedRight) return EdgeGestureAction.OPEN_TABS
            if (inRightZone && swipedLeft) {
                return if (context.menuStripVisible) {
                    EdgeGestureAction.NONE
                } else {
                    EdgeGestureAction.REVEAL_MENU_STRIP
                }
            }
            return EdgeGestureAction.NONE
        }

        if (inLeftZone && swipedRight) return EdgeGestureAction.OPEN_TABS
        if (inRightZone && swipedLeft) return EdgeGestureAction.OPEN_BROWSER_MENU
        return EdgeGestureAction.NONE
    }

    private fun isUsable(input: EdgeGestureInput, density: Float): Boolean {
        if (!density.isFinite() || density <= 0f) return false
        if (!input.startX.isFinite() || !input.startY.isFinite()) return false
        if (!input.deltaX.isFinite() || !input.deltaY.isFinite()) return false
        if (!input.viewWidth.isFinite() || !input.viewHeight.isFinite()) return false
        if (input.viewWidth <= 0f || input.viewHeight <= 0f) return false
        if (input.startX < 0f || input.startY < 0f) return false
        if (input.startX > input.viewWidth || input.startY > input.viewHeight) return false
        return true
    }
}
