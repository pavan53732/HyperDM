package com.hyperdm.browser.userscript

import java.util.IdentityHashMap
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
 * One session is opened per frame document, at that frame's first `host.ready` message (which
 * carries the frame flag). The sender tab is resolved by [HyperDMBrowser] before [onConnect] is
 * called, so a port can never speak for another tab. Script sources and GM values are never
 * logged here.
 *
 * A tab with `all_frames` userscripts opens one port per frame, so ports are tracked per tab in
 * a set and sessions are keyed by port identity: an iframe connecting must never replace (and
 * disconnect) the top frame's port. Document phases are tab-level, so they are delivered to the
 * tab's top-frame session only.
 */
class UserscriptPortBridge {

    @Volatile
    var engine: UserscriptEngine? = null

    /** Guards every map below; port keys are compared by identity. */
    private val lock = Any()

    /** Ports per tab: one per frame when the script runs in all frames. */
    private val portsByTab = HashMap<String, MutableSet<WebExtension.Port>>()

    /** Port -> tab and port -> session, so a frame's port is never mistaken for another's. */
    private val tabIdsByPort = IdentityHashMap<WebExtension.Port, String>()
    private val sessionIdsByPort = IdentityHashMap<WebExtension.Port, String>()

    /** Session -> port, so a command reaches the frame that owns the session. */
    private val portsBySession = HashMap<String, WebExtension.Port>()

    /** The top-frame session per tab: document phases are tab-level, not frame-level. */
    private val topSessionByTab = HashMap<String, String>()

    private val sequence = AtomicLong(0)

    /**
     * Claims [port] for [tabId]. Each frame of a tab keeps its own port and session; a new port
     * never displaces an existing one. [pageUrl] resolves the tab's committed URL at
     * session-open time.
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
        synchronized(lock) {
            portsByTab.getOrPut(tabId) { LinkedHashSet() }.add(port)
            tabIdsByPort[port] = tabId
        }
        port.setDelegate(object : WebExtension.PortDelegate {
            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                val envelope = message as? JSONObject ?: return
                if (envelope.optString("kind") != UserscriptRuntimeProtocol.ENVELOPE_KIND) return
                val inner = envelope.optJSONObject("message") ?: return
                val raw = inner.toString()
                scope.launch {
                    runCatching { handleInbound(active, port, raw, pageUrl) }
                }
            }

            override fun onDisconnect(port: WebExtension.Port) {
                dropPort(active, port)
            }
        })
    }

    /** Drops every port and session of [tabId] when the tab closes. */
    fun dropTab(tabId: String) {
        val active = engine ?: return
        val sessionIds = ArrayList<String>()
        synchronized(lock) {
            val ports = portsByTab.remove(tabId) ?: emptySet<WebExtension.Port>()
            for (port in ports) {
                tabIdsByPort.remove(port)
                sessionIdsByPort.remove(port)?.let { sessionIds.add(it) }
            }
            for (sessionId in sessionIds) portsBySession.remove(sessionId)
            topSessionByTab.remove(tabId)
        }
        for (sessionId in sessionIds) runCatching { active.closeSession(sessionId) }
    }

    /**
     * Advances the tab's document phase. Ignored when the tab has no top-frame session or the
     * phase was already entered (the engine treats each phase as once-per-document).
     */
    fun enterPhase(tabId: String, phase: UserscriptDocumentPhase) {
        val active = engine ?: return
        val sessionId = synchronized(lock) { topSessionByTab[tabId] } ?: return
        val session = active.session(sessionId) ?: return
        val commands = runCatching { session.enterPhase(phase) }.getOrNull() ?: return
        post(commands)
    }

    /** Called when a committed document finished loading: enters `document-end` then `document-idle`. */
    fun onPageLoaded(tabId: String) {
        enterPhase(tabId, UserscriptDocumentPhase.DOCUMENT_END)
        enterPhase(tabId, UserscriptDocumentPhase.DOCUMENT_IDLE)
    }

    private fun handleInbound(
        active: UserscriptEngine,
        port: WebExtension.Port,
        raw: String,
        pageUrl: () -> String?,
    ) {
        val existing = synchronized(lock) { sessionIdsByPort[port] }
        if (existing == null) {
            // Until this frame's `host.ready` arrives, no session exists; anything else is dropped.
            val ready = UserscriptRuntimeProtocol.decodeHostMessage(raw) as? UserscriptHostReady
                ?: return
            val tabId = synchronized(lock) { tabIdsByPort[port] } ?: return
            val sessionId = "$tabId-${sequence.incrementAndGet()}"
            val url = runCatching { pageUrl() }.getOrNull().orEmpty()
            val session = runCatching {
                active.openSession(sessionId, url, topFrame = ready.topFrame)
            }.getOrNull() ?: return
            synchronized(lock) {
                sessionIdsByPort[port] = sessionId
                portsBySession[sessionId] = port
                if (ready.topFrame) topSessionByTab[tabId] = sessionId
            }
            post(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_START))
            return
        }
        val outcome = active.onHostMessage(existing, raw)
        if (outcome.accepted) {
            post(outcome.commands)
        }
    }

    /** Releases one frame's port and session; the tab's other frames are untouched. */
    private fun dropPort(active: UserscriptEngine, port: WebExtension.Port) {
        val sessionId: String?
        synchronized(lock) {
            val tabId = tabIdsByPort.remove(port)
            if (tabId != null) {
                val ports = portsByTab[tabId]
                if (ports != null) {
                    ports.remove(port)
                    if (ports.isEmpty()) portsByTab.remove(tabId)
                }
            }
            sessionId = sessionIdsByPort.remove(port)
            if (sessionId != null) {
                portsBySession.remove(sessionId)
                val iterator = topSessionByTab.entries.iterator()
                while (iterator.hasNext()) {
                    if (iterator.next().value == sessionId) iterator.remove()
                }
            }
        }
        if (sessionId != null) runCatching { active.closeSession(sessionId) }
    }

    private fun post(commands: List<UserscriptHostCommand>) {
        for (command in commands) {
            val port = synchronized(lock) { portsBySession[command.sessionId] } ?: continue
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
