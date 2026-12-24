package com.hyperdm.browser.chrome

/**
 * Visibility state of the fullscreen menu strip.
 *
 * The strip hides when the page scrolls down by at least [HIDE_DELTA_PX], shows when the page
 * scrolls up by the same delta, and always shows near the top of the page.
 */
data class MenuStripState(
    val visible: Boolean = true,
    val lastScrollY: Int = 0,
)

object MenuStripController {
    /** Scroll distance needed before the strip toggles, in pixels. */
    const val HIDE_DELTA_PX: Int = 24

    /** Scroll positions at or above this count as the top of the page. */
    const val TOP_REVEAL_PX: Int = 8

    /** Applies one scroll position report. */
    fun onScroll(
        state: MenuStripState,
        scrollY: Int,
        hideOnScroll: Boolean,
    ): MenuStripState {
        if (!hideOnScroll) return MenuStripState(visible = true, lastScrollY = scrollY)
        if (scrollY <= TOP_REVEAL_PX) return MenuStripState(visible = true, lastScrollY = scrollY)
        val delta = scrollY - state.lastScrollY
        return when {
            delta >= HIDE_DELTA_PX -> MenuStripState(visible = false, lastScrollY = scrollY)
            delta <= -HIDE_DELTA_PX -> MenuStripState(visible = true, lastScrollY = scrollY)
            else -> state.copy(lastScrollY = scrollY)
        }
    }

    /** A pull-down or edge reveal forces the strip visible without changing scroll tracking. */
    fun reveal(state: MenuStripState): MenuStripState = state.copy(visible = true)
}
