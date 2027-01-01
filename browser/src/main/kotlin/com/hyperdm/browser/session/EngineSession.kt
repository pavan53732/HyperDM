package com.hyperdm.browser.session

/**
 * Control surface for a browser engine session attached to a [TabSession].
 *
 * Assignment 4 (GeckoView integration) implements this interface. The session model never
 * touches engine internals: the engine reports lifecycle events back through
 * [NavigationEventSink], and the UI attaches the engine's view independently of the model.
 * Releasing an engine session ([TabSession.releaseEngine]) never discards the tab entry.
 */
interface EngineSession {

    fun loadUrl(url: String)

    fun goBack()

    fun goForward()

    fun reload()

    /** Stops the in-flight page load, if any. Engines without a stop hook keep the no-op. */
    fun stop() = Unit

    /** Releases engine-owned resources; the tab entry survives. */
    fun close()
}

/**
 * Lifecycle callbacks an engine delivers to its [TabSession].
 *
 * A top-level navigation commit is the single source of truth for document identity: the
 * tab mints a new document id there, and observations stamped with any older id are
 * rejected by the observation boundary.
 *
 * Long-press targets arrive through the inherited [ContextMenuEventSink] callback.
 */
interface NavigationEventSink : ContextMenuEventSink {

    fun onTopLevelNavigationStarted(url: String)

    fun onTopLevelNavigationCommitted(url: String)

    fun onTitleChanged(title: String)

    fun onProgressChanged(progress: Int)

    fun onCanGoBackChanged(canGoBack: Boolean)

    fun onCanGoForwardChanged(canGoForward: Boolean)

    fun onLoadError(url: String, errorCode: Int)
}
