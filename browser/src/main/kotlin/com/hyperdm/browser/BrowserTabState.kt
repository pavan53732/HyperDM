package com.hyperdm.browser

/** Immutable snapshot of a tab's visible state, surfaced to the toolbar. */
data class BrowserTabState(
    /** Identity of the tab's current committed document, minted at each top-level commit. */
    val documentId: String? = null,
    /**
     * Increments when a top-level navigation starts. Consumers holding per-document state
     * (the media catalog) reset on a change, before the new document issues any request.
     */
    val navigationGeneration: Long = 0L,
    val url: String = "",
    val title: String = "",
    val progress: Int = 0,
    val loading: Boolean = false,
    /** True once GeckoView reported the page stopped; reset when a navigation starts. */
    val finished: Boolean = false,
    /** True when the last page stop reported an unsuccessful load (network/error page). */
    val loadFailed: Boolean = false,
    val certificate: com.hyperdm.browser.security.CertificateDetails? = null,
    /** True when the content process backing this tab died. */
    val crashed: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
)