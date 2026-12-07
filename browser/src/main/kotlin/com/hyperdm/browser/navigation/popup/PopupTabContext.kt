package com.hyperdm.browser.navigation.popup

import com.hyperdm.browser.session.TabSession

/**
 * The tab/document identity a [PopupPolicy] operates under.
 *
 * A policy instance is scoped to one tab. Implementations come from the browser session
 * layer ([TabSessionPopupContext] adapts a [TabSession]); the policy registers a
 * document-change listener on construction so pending approvals are invalidated when a
 * top-level navigation commits a new document.
 */
interface PopupTabContext {

    val tabId: String

    /** Document currently committed in the tab. */
    val currentDocumentId: String

    /** Origin of the active top-level document (scheme://host[:port]), or null when unknown. */
    val sourceOrigin: String?

    /** Registers a listener invoked when a top-level navigation commits a new document. */
    fun onDocumentChange(listener: (oldDocumentId: String, newDocumentId: String) -> Unit)
}

/** Adapts a [TabSession] so the popup policy lives on the tab's document lifecycle. */
class TabSessionPopupContext(private val tab: TabSession) : PopupTabContext {

    override val tabId: String get() = tab.tabId

    override val currentDocumentId: String get() = tab.currentDocumentId

    override val sourceOrigin: String? get() = Urls.originOf(tab.navigation.value.url)

    override fun onDocumentChange(listener: (String, String) -> Unit) {
        tab.addDocumentListener(listener)
    }
}
