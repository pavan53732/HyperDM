package com.hyperdm.browser

/** Immutable snapshot of a tab's visible state, surfaced to the toolbar. */
data class BrowserTabState(
    /** Identity of the tab's current committed document; null before attribution wiring. */
    val documentId: String? = null,
    val url: String = "",
    val title: String = "",
    val progress: Int = 0,
    val loading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
)