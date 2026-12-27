package com.hyperdm.browser.chrome

/**
 * Open state of the browser overflow menu, hoisted out of the menu composable so an edge gesture
 * and the toolbar overflow button drive the same menu (2.2.5).
 *
 * Outside fullscreen the right-edge swipe asks for [EdgeGestureAction.OPEN_BROWSER_MENU]. The
 * browser applies [opened] to this state, which is the existing overflow menu's expanded state, so
 * the gesture opens that exact menu instead of doing nothing. The menu reports its own expanded
 * changes (toolbar button, outside tap, item click) through [onExpandedChange]. Every operation
 * returns an equal instance when nothing changes, so Compose state does not churn.
 */
data class BrowserMenuState(val open: Boolean = false) {

    /** Opens the menu; returns the same instance when it is already open. */
    fun opened(): BrowserMenuState = if (open) this else BrowserMenuState(open = true)

    /** Closes the menu; returns the same instance when it is already closed. */
    fun dismissed(): BrowserMenuState = if (open) BrowserMenuState(open = false) else this

    /** Applies the menu's own expanded state report. */
    fun onExpandedChange(expanded: Boolean): BrowserMenuState =
        if (expanded) opened() else dismissed()
}

/** What one completed edge gesture asks the browser UI to do. */
sealed interface EdgeGestureEffect {

    /** Nothing to do: no gesture, below threshold, already satisfied, or suppressed. */
    data object None : EdgeGestureEffect

    /** Fullscreen: reveal the hidden fullscreen menu strip. */
    data object RevealMenuStrip : EdgeGestureEffect

    /** Open the tab list. */
    data object OpenTabs : EdgeGestureEffect

    /**
     * Open the browser overflow menu. Carries the menu state the browser applies
     * (`browserMenu = effect.menu`), which is the overflow menu hoisted out of the toolbar so
     * the gesture opens that menu.
     */
    data class OpenBrowserMenu(val menu: BrowserMenuState) : EdgeGestureEffect
}

/**
 * Routes one completed edge gesture to a browser UI effect.
 *
 * It combines [EdgeGestures.decide] with the current browser menu state, so
 * [EdgeGestureAction.OPEN_BROWSER_MENU] reaches the overflow menu rather than being dropped. The
 * menu is opened only while it is closed: a repeated right-edge swipe neither closes nor
 * re-anchors an open menu. A page-owned fullscreen (a video element), an open overlay, a disabled
 * gesture toggle, or travel below the dp threshold suppresses the gesture.
 */
object EdgeGestureRouting {

    /**
     * Decides what [input] does in [context] at [density], given the current [browserMenu] state.
     * Pure: the caller applies the returned effect to its own state.
     */
    fun route(
        input: EdgeGestureInput,
        context: EdgeGestureContext,
        density: Float,
        browserMenu: BrowserMenuState = BrowserMenuState(),
    ): EdgeGestureEffect = when (EdgeGestures.decide(input, context, density)) {
        EdgeGestureAction.NONE -> EdgeGestureEffect.None
        EdgeGestureAction.REVEAL_MENU_STRIP -> EdgeGestureEffect.RevealMenuStrip
        EdgeGestureAction.OPEN_TABS -> EdgeGestureEffect.OpenTabs
        EdgeGestureAction.OPEN_BROWSER_MENU ->
            if (browserMenu.open) {
                EdgeGestureEffect.None
            } else {
                EdgeGestureEffect.OpenBrowserMenu(browserMenu.opened())
            }
    }
}
