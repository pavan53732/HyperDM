package com.hyperdm.browser.reader

import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension

/**
 * Native endpoint for the `reader-host.js` content script's `"reader"` port
 * (`browser.runtime.connectNative('hyperdm', { name: 'reader' })`).
 *
 * The pinned GeckoView 161 has no JavaScript evaluation API, so Reader mode cannot evaluate a
 * script in the page and read its value back. This channel is the supported seam: native posts
 * the `reader-extract-request` envelope [ReaderBridgeProtocol] already defines, the content script
 * answers with the extractor's `reader-extract-result`, and [ReaderPortBridge] correlates the two.
 *
 * The sender session is resolved by [HyperDMBrowser] before [onConnect] is called, so a port can
 * never speak for another tab. Nothing here logs page content: replies carry plain-text blocks
 * and host-level metadata only.
 */
class ReaderPortChannel {

    val bridge = ReaderPortBridge()

    private val ports = ConcurrentHashMap<String, WebExtension.Port>()

    fun onConnect(port: WebExtension.Port, tabId: String) {
        // A fresh content-script port means the document was (re)loaded: replies to requests
        // issued against the previous document must not satisfy new ones.
        ports.put(tabId, port)?.let { previous ->
            bridge.unregister(tabId)
            runCatching { previous.disconnect() }
        }
        bridge.register(tabId, ReaderPortTransport { message ->
            runCatching { port.postMessage(JSONObject(message)) }.isSuccess
        })
        port.setDelegate(object : WebExtension.PortDelegate {
            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                val raw = (message as? JSONObject)?.toString() ?: return
                bridge.onMessage(tabId, raw)
            }

            override fun onDisconnect(port: WebExtension.Port) {
                if (ports.remove(tabId, port)) bridge.unregister(tabId)
            }
        })
    }

    /**
     * Drops the tab's port when it closes or navigates away, releasing any extraction still
     * waiting on a reply that can no longer arrive.
     */
    fun dropTab(tabId: String) {
        ports.remove(tabId)?.let { runCatching { it.disconnect() } }
        bridge.unregister(tabId)
    }

    fun clear() {
        ports.keys.toList().forEach(::dropTab)
    }
}
