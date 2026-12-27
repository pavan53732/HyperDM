package com.hyperdm.browser.reader

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Outbound half of one tab's Reader port (2.1.16).
 *
 * Implementations forward [post] (already-serialized JSON) to the `reader` content script running
 * in that tab. Returning false means the port is gone. Implementations must never log the message:
 * the request carries no page content, but the invariant is kept uniform with the other ports.
 */
fun interface ReaderPortTransport {
    fun post(message: String): Boolean
}

/** Result of one port round-trip. */
sealed interface ReaderPortOutcome {

    /**
     * The content script answered; [response] is already validated by the protocol.
     *
     * [raw] is the original envelope, kept so the Reader controller stays the single owner of
     * tab state. It is plain-text blocks and metadata only, never page markup.
     */
    data class Response(
        val response: ReaderBridgeProtocol.Response,
        val raw: String,
    ) : ReaderPortOutcome

    /** No tab had a live reader port, or the post failed. */
    data object Unavailable : ReaderPortOutcome

    /** The tab answered too late; the pending request was discarded. */
    data object Timeout : ReaderPortOutcome
}

/**
 * Correlates `reader-extract-request` / `reader-extract-result` envelopes per tab.
 *
 * The pinned GeckoView 161 exposes no `evaluateJS`, so Reader cannot run a script expression and
 * read its value back. Instead the `reader` content script opens a native port, native posts the
 * same request envelope [ReaderBridgeProtocol] already defines, and the script answers on the same
 * port. This class owns that correlation and nothing else: parsing and all limits stay in
 * [ReaderBridgeProtocol], so no page markup can cross the boundary here.
 *
 * Pure Kotlin (no Android or GeckoView types), so the whole flow is unit-testable on the JVM.
 */
class ReaderPortBridge(
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    private val requestId: () -> String = { "reader-" + java.util.UUID.randomUUID().toString() },
) {

    private class Pending(val tabId: String, val reply: CompletableDeferred<String>)

    private val lock = Any()
    private val transports = HashMap<String, ReaderPortTransport>()
    private val pending = HashMap<String, Pending>()

    /** Binds (or replaces) the port for [tabId]. */
    fun register(tabId: String, transport: ReaderPortTransport) {
        synchronized(lock) { transports[tabId] = transport }
    }

    /**
     * Drops [tabId]'s port. Pending requests for that tab are released immediately so a
     * navigation or closed tab cannot leave a coroutine waiting for a reply that cannot arrive.
     */
    fun unregister(tabId: String, transport: ReaderPortTransport? = null) {
        val orphaned = ArrayList<Pending>()
        synchronized(lock) {
            val current = transports[tabId]
            if (transport != null && current != null && current !== transport) return
            transports.remove(tabId)
            val it = pending.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (entry.value.tabId == tabId) {
                    orphaned.add(entry.value)
                    it.remove()
                }
            }
        }
        orphaned.forEach { it.reply.complete("") }
    }

    /** True when [tabId] currently has a live reader port. */
    fun isConnected(tabId: String): Boolean = synchronized(lock) { transports.containsKey(tabId) }

    /**
     * Requests an extraction for [tabId].
     *
     * Returns [ReaderPortOutcome.Unavailable] when no port is bound or the post fails,
     * [ReaderPortOutcome.Timeout] when the tab never answers, and otherwise the validated
     * response. A blank reply (the port closed mid-flight) is reported as an empty message so
     * [ReaderBridgeProtocol] rejects it as `Invalid` rather than the caller inventing a failure.
     */
    suspend fun extract(tabId: String): ReaderPortOutcome {
        val transport = synchronized(lock) {
            if (pending.size >= MAX_CONCURRENT_REQUESTS) return ReaderPortOutcome.Unavailable
            transports[tabId]
        } ?: return ReaderPortOutcome.Unavailable

        val id = requestId().take(MAX_REQUEST_ID_CHARS)
        val deferred = CompletableDeferred<String>()
        synchronized(lock) { pending[id] = Pending(tabId, deferred) }

        val posted = runCatching {
            transport.post(ReaderBridgeProtocol.buildRequestJson(ReaderBridgeProtocol.Request(id)))
        }.getOrDefault(false)
        if (!posted) {
            synchronized(lock) { pending.remove(id) }
            return ReaderPortOutcome.Unavailable
        }

        val raw = withTimeoutOrNull(timeoutMillis) { deferred.await() }
        synchronized(lock) { pending.remove(id) }
        if (raw == null) return ReaderPortOutcome.Timeout
        return ReaderPortOutcome.Response(ReaderBridgeProtocol.parseResponseJson(raw), raw)
    }

    /**
     * Feeds one raw message from [tabId]'s content script.
     *
     * Messages that are not strings, or that carry no usable request id, are dropped: they can
     * never be matched to a pending request, and nothing here is logged.
     */
    fun onMessage(tabId: String, raw: String?) {
        if (raw.isNullOrBlank()) return
        val id = requestIdOf(raw) ?: return
        val reply = synchronized(lock) {
            val entry = pending[id] ?: return
            if (entry.tabId != tabId) return
            pending.remove(id)
            entry.reply
        }
        reply.complete(raw)
    }

    private fun requestIdOf(raw: String): String? {
        val obj = ReaderJson.parse(raw) as? Map<*, *> ?: return null
        val id = obj["id"] as? String ?: return null
        if (id.isEmpty() || id.length > MAX_REQUEST_ID_CHARS) return null
        return id
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 8_000L
        const val MAX_REQUEST_ID_CHARS = 128

        /** Bounds concurrent Reader round-trips so a hostile page cannot grow the pending map. */
        const val MAX_CONCURRENT_REQUESTS = 8
    }
}
