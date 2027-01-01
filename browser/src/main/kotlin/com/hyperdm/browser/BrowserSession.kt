package com.hyperdm.browser

import kotlinx.coroutines.flow.StateFlow

/** A single browser tab. Engine sessions are attachable to the UI and expose observable state. */
interface BrowserSession {
    val id: String
    val state: StateFlow<BrowserTabState>
    fun loadUrl(url: String)
    fun goBack()
    fun goForward()
    fun reload()

    /** Stops the in-flight page load, if any. Engines without a stop hook keep the no-op. */
    fun stop() = Unit
}
