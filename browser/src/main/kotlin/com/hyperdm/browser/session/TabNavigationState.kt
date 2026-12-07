package com.hyperdm.browser.session

/**
 * Immutable per-tab navigation state, including the identity of the tab's current document.
 */
data class TabNavigationState(
    /** Identity of the document currently committed in this tab. */
    val documentId: String,
    val url: String = "",
    val title: String = "",
    val progress: Int = 0,
    val loading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
)
