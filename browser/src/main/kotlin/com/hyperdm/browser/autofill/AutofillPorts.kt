package com.hyperdm.browser.autofill

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension

/**
 * Per-tab native-messaging sinks for [AutofillBridge] (the [AutofillTransport] implementation).
 *
 * One content-script port is bound to one tab at a time. The sink receives the already
 * serialized bridge message (which may carry credential values) and must never log it. When no
 * port is bound for a tab, [post] returns `false` so the bridge reports `DELIVERY_FAILED`
 * instead of silently dropping a fill.
 */
class AutofillPortTransport : AutofillTransport {

    private val lock = Any()
    private val sinks = HashMap<String, (String) -> Boolean>()

    /** Binds [sink] as the delivery channel for [tabId], replacing any previous binding. */
    fun attach(tabId: String, sink: (String) -> Boolean) {
        synchronized(lock) { sinks[tabId] = sink }
    }

    /**
     * Unbinds [sink] from [tabId] only when it is still the bound channel. Returns `true` when
     * this call removed the binding, so a stale port's disconnect cannot detach its successor.
     */
    fun detach(tabId: String, sink: (String) -> Boolean): Boolean {
        synchronized(lock) {
            if (sinks[tabId] === sink) {
                sinks.remove(tabId)
                return true
            }
            return false
        }
    }

    /** True when a live port is bound for [tabId]. */
    fun isAttached(tabId: String): Boolean = synchronized(lock) { sinks.containsKey(tabId) }

    /** Unbinds every tab (browser runtime shutdown). */
    fun clear() {
        synchronized(lock) { sinks.clear() }
    }

    override suspend fun post(tabId: String, message: String): Boolean {
        val sink = synchronized(lock) { sinks[tabId] } ?: return false
        return try {
            sink(message)
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * GeckoView adapter that binds `autofill.js` native-messaging ports to an [AutofillBridge]
 * (catalog 2.13.3).
 *
 * ## Wiring
 *
 * The extension's message delegate receives every `runtime.connectNative("hyperdm", { name })`
 * port. Only ports named [AutofillProtocol.PORT_NAME] belong here; every other port keeps going
 * to its existing handler. On connect, the tab identity and page URL are resolved from
 * GeckoView's trusted [WebExtension.MessageSender] (never from page JavaScript), the port is
 * bound to [transport], and inbound messages are handed to [AutofillBridge.handleInbound] for
 * strict validation. Disconnecting the current port (navigation, reload, tab close) drops the
 * tab's active document so the next page must handshake again.
 *
 * No port message, URL or credential is ever logged.
 */
class AutofillGeckoPorts(
    private val bridge: AutofillBridge,
    private val transport: AutofillPortTransport,
    private val tabIdFor: (GeckoSession) -> String?,
    private val scope: CoroutineScope,
) {

    /** True when [port] is the autofill content-script port rather than a privacy/filter port. */
    fun isAutofillPort(port: WebExtension.Port): Boolean = port.name == AutofillProtocol.PORT_NAME

    /**
     * Binds one autofill port. Ports with a different name, no session, an unknown tab or a
     * missing page URL are disconnected without touching bridge state.
     */
    fun onConnect(port: WebExtension.Port) {
        if (!isAutofillPort(port)) return
        val sender = port.sender
        val session = sender.session
        val tabId = session?.let(tabIdFor)
        val pageUrl = sender.url
        if (session == null || tabId.isNullOrBlank() || pageUrl.isNullOrBlank()) {
            disconnectQuietly(port)
            return
        }

        // A new document port supersedes the tab's previous document until it handshakes.
        bridge.onNavigationStarted(tabId)

        val sink: (String) -> Boolean = { encoded ->
            try {
                port.postMessage(JSONObject(encoded))
                true
            } catch (_: Exception) {
                false
            }
        }
        transport.attach(tabId, sink)

        port.setDelegate(object : WebExtension.PortDelegate {
            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                val raw = when (message) {
                    is JSONObject -> message.toString()
                    is String -> message
                    else -> return
                }
                val context = contextFor(port, tabId) ?: return
                scope.launch { bridge.handleInbound(raw, context) }
            }

            override fun onDisconnect(port: WebExtension.Port) {
                // Only the currently bound channel may invalidate the tab's active document.
                if (transport.detach(tabId, sink)) {
                    bridge.onNavigationStarted(tabId)
                }
            }
        })
    }

    /** Drops all bridge state and port bindings (e.g. when the browser runtime stops). */
    fun clear() {
        bridge.clear()
        transport.clear()
    }

    private fun contextFor(port: WebExtension.Port, tabId: String): AutofillPageContext? {
        val sender = port.sender
        val pageUrl = sender.url
        if (pageUrl.isNullOrBlank() || sender.session == null) return null
        return AutofillPageContext(
            tabId = tabId,
            pageUrl = pageUrl,
            isTopLevel = sender.isTopLevel,
        )
    }

    private fun disconnectQuietly(port: WebExtension.Port) {
        try {
            port.disconnect()
        } catch (_: Exception) {
            // The port may already be gone; nothing else to clean up.
        }
    }
}
