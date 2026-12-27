package com.hyperdm.browser.chrome

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Page-owned (DOM) fullscreen, as reported by the engine's `ContentDelegate.onFullScreen`.
 *
 * A page element (a video, a fullscreen canvas) can take over the screen on its own. That is not
 * the browser's own fullscreen chrome: while the page owns the screen it receives the touches, so
 * edge gestures must stay suppressed (2.2.5 / 2.2.18). This holder is the state the engine writes
 * and the browser UI reads as `EdgeGestureContext.pageOwnsFullscreen`.
 *
 * DOM fullscreen belongs to the document that requested it. A navigation commit, a fresh load into
 * a pooled renderer, or closing the renderer clears it through [onDocumentChanged], so a previous
 * page's fullscreen can never keep suppressing gestures on the next page. Both entry points are
 * idempotent, and the flow only reports actual changes.
 */
class PageFullscreenState {

    private val _active = MutableStateFlow(false)

    /** True while the page's own content holds DOM fullscreen. */
    val active: StateFlow<Boolean> = _active.asStateFlow()

    /** Current value of [active], without collecting. */
    val isActive: Boolean get() = _active.value

    /** Applies one fullscreen report from the engine. */
    fun onFullScreenChanged(fullScreen: Boolean) {
        _active.value = fullScreen
    }

    /** Clears page-owned fullscreen because the document that owned it is gone. */
    fun onDocumentChanged() {
        _active.value = false
    }
}
