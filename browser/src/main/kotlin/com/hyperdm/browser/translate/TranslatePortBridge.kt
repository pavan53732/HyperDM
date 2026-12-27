package com.hyperdm.browser.translate

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension

/**
 * Native endpoint for the `translate.js` content script's `"translate"` port
 * (`browser.runtime.connectNative('hyperdm', { name: 'translate' })`).
 *
 * Envelope contract (both directions):
 * `{ "kind": "translate", "message": <PageTranslateBridge message JSON> }`.
 * Inbound messages are handed to [PageTranslationEngine.onPageMessage] for the owning tab only;
 * the sender session is resolved by [HyperDMBrowser] before [onConnect] is called, so a port can
 * never speak for another tab. Nothing here logs page text.
 */
class TranslatePortBridge : PageMessageSender {

    @Volatile
    var engine: PageTranslationEngine? = null

    private val ports = ConcurrentHashMap<String, WebExtension.Port>()

    fun onConnect(port: WebExtension.Port, tabId: String, scope: CoroutineScope) {
        ports[tabId] = port
        // A fresh content-script port means the document was (re)loaded: late replies to the
        // previous document must be dropped.
        engine?.onNavigation(tabId)
        port.setDelegate(object : WebExtension.PortDelegate {
            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                val envelope = message as? JSONObject ?: return
                if (envelope.optString("kind") != "translate") return
                val inner = envelope.optJSONObject("message") ?: return
                val active = engine ?: return
                scope.launch {
                    runCatching { active.onPageMessage(tabId, inner.toString()) }
                }
            }

            override fun onDisconnect(port: WebExtension.Port) {
                ports.remove(tabId, port)
            }
        })
    }

    /** Drops the tab's port reference when the tab closes. */
    fun dropTab(tabId: String) {
        ports.remove(tabId)
    }

    override suspend fun send(tabId: String, message: PageTranslateBridge.PageTranslateMessage) {
        val port = ports[tabId] ?: error("No translate port for tab")
        val envelope = JSONObject()
            .put("kind", "translate")
            .put("message", JSONObject(PageTranslateBridge.encode(message)))
        port.postMessage(envelope)
    }
}
