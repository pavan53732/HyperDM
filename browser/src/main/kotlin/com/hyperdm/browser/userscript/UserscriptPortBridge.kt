package com.hyperdm.browser.userscript

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension

/**
 * Native endpoint for the `userscript-host.js` content script's `"userscript"` port
 * (`browser.runtime.connectNative('hyperdm', { name: 'userscript' })`).
 *
 * Envelope contract (both directions):
 * `{ "kind": "userscript", "message": <UserscriptRuntimeProtocol message JSON> }`.
 *
 * One session is opened per tab document, at the first `host.ready` message (which carries the
 * frame flag). The sender session is resolved by [HyperDMBrowser] before [onConnect] is called,
 * so a port can never speak for another tab. Script sources and GM values are never logged here.
 */
class UserscriptPortBridge {

    @Volatile
    var engine: UserscriptEngine? = null

    private val ports = ConcurrentHashMap<String, WebExtension.Port>()
    private val sessionIdsByTab = ConcurrentHashMap<String, String>()
    private val tabIdsBySession = ConcurrentHashMap<String, String>()
    private val sequence = AtomicLong(0)

    /**
     * Claims [port] for [tabId]. A new port means a new document: the previous session for the
     * tab is closed first. [pageUrl] resolves the tab's committed URL at session-open time.
     */
    fun onConnect(
        port: WebExtension.Port,
        tabId: String,
        scope: CoroutineScope,
        pageUrl: () -> String?,
    ) {
        val active = engine
        if (active == null) {
            runCatching { port.disconnect() }
            return
        }
        ports.remove(tabId)?.let { previous -> runCatching { previous.disconnect() } }
        dropSession(active, tabId)
        ports[tabId] = port
        port.setDelegate(object : WebExtension.PortDelegate {
            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                val envelope = message as? JSONObject ?: return
                if (envelope.optString("kind") != UserscriptRuntimeProtocol.ENVELOPE_KIND) return
                val inner = envelope.optJSONObject("message") ?: return
                val raw = inner.toString()
                scope.launch {
                    runCatching { handleInbound(active, tabId, raw, pageUrl) }
                }
            }

            override fun onDisconnect(port: WebExtension.Port) {
                if (ports.remove(tabId, port)) {
                    dropSession(active, tabId)
                }
            }
        })
    }

    /** Drops the tab's port and session when the tab closes. */
    fun dropTab(tabId: String) {
        val active = engine ?: return
        ports.remove(tabId)
        dropSession(active, tabId)
    }

    /**
     * Advances the tab's document phase. Ignored when the tab has no live session or the phase
     * was already entered (the engine treats each phase as once-per-document).
     */
    fun enterPhase(tabId: String, phase: UserscriptDocumentPhase) {
        val active = engine ?: return
        val sessionId = sessionIdsByTab[tabId] ?: return
        val session = active.session(sessionId) ?: return
        val commands = runCatching { session.enterPhase(phase) }.getOrNull() ?: return
        post(commands)
    }

    /** Called when a committed document finished loading: enters `document-end` then `document-idle`. */
    fun onPageLoaded(tabId: String) {
        enterPhase(tabId, UserscriptDocumentPhase.DOCUMENT_END)
        enterPhase(tabId, UserscriptDocumentPhase.DOCUMENT_IDLE)
    }

    @Synchronized
    private fun handleInbound(
        active: UserscriptEngine,
        tabId: String,
        raw: String,
        pageUrl: () -> String?,
    ) {
        val existing = sessionIdsByTab[tabId]
        if (existing == null) {
            // Until `host.ready` names the frame, no session exists; anything else is dropped.
            val ready = UserscriptRuntimeProtocol.decodeHostMessage(raw) as? UserscriptHostReady
                ?: return
            val sessionId = "$tabId-${sequence.incrementAndGet()}"
            val url = runCatching { pageUrl() }.getOrNull().orEmpty()
            val session = runCatching {
                active.openSession(sessionId, url, topFrame = ready.topFrame)
            }.getOrNull() ?: return
            sessionIdsByTab[tabId] = sessionId
            tabIdsBySession[sessionId] = tabId
            post(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_START))
            return
        }
        val outcome = active.onHostMessage(existing, raw)
        if (outcome.accepted) {
            post(outcome.commands)
        }
    }

    private fun dropSession(active: UserscriptEngine, tabId: String) {
        val sessionId = sessionIdsByTab.remove(tabId) ?: return
        tabIdsBySession.remove(sessionId)
        runCatching { active.closeSession(sessionId) }
    }

    private fun post(commands: List<UserscriptHostCommand>) {
        for (command in commands) {
            val tabId = tabIdsBySession[command.sessionId] ?: continue
            val port = ports[tabId] ?: continue
            val encoded = runCatching { UserscriptRuntimeProtocol.encodeCommand(command) }.getOrNull()
                ?: continue
            runCatching {
                val envelope = JSONObject()
                    .put("kind", UserscriptRuntimeProtocol.ENVELOPE_KIND)
                    .put("message", JSONObject(encoded))
                port.postMessage(envelope)
            }
        }
    }
}
