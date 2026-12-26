package com.hyperdm.browser.observation

import java.util.LinkedHashMap

/**
 * Bounded mapping from Gecko's numeric tab id to the HyperDM tab id that owns it.
 *
 * Gecko's `tabId` is an engine-internal number and is never used as a HyperDM tab identity.
 * The extension background script forwards it with native media messages; [PageHashTabBinder]
 * resolves it to the HyperDM tab id stamped by `SessionTabIdMap` using the bounded page-URL
 * hash sent by the extension.
 *
 * A pooled renderer can be leased to a different HyperDM tab, so registering a new tab id for
 * a session replaces its previous mapping. [unregister] is called when a session is unleased.
 */
internal class GeckoTabIdMap<K : Any>(private val maxEntries: Int = 256) {

    private data class Entry<K : Any>(val session: K, val tabId: String)

    private val lock = Any()
    private val byGeckoTab = LinkedHashMap<Int, Entry<K>>()
    private val bySession = HashMap<K, Int>()

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    /** Binds [geckoTabId] (seen on [session]) to [tabId], evicting the oldest entry if full. */
    fun register(session: K, geckoTabId: Int, tabId: String) {
        if (geckoTabId < 0 || tabId.isBlank()) return
        synchronized(lock) {
            bySession[session]?.let { previous ->
                if (previous != geckoTabId) byGeckoTab.remove(previous)
            }
            byGeckoTab.remove(geckoTabId)?.let { previous ->
                if (bySession[previous.session] == geckoTabId) bySession.remove(previous.session)
            }
            byGeckoTab[geckoTabId] = Entry(session, tabId)
            bySession[session] = geckoTabId
            while (byGeckoTab.size > maxEntries) {
                val oldest = byGeckoTab.keys.first()
                val evicted = byGeckoTab.remove(oldest)
                if (evicted != null && bySession[evicted.session] == oldest) {
                    bySession.remove(evicted.session)
                }
            }
        }
    }

    /** HyperDM tab id for [geckoTabId], or null when unknown or negative. */
    fun tabIdFor(geckoTabId: Int?): String? {
        if (geckoTabId == null || geckoTabId < 0) return null
        return synchronized(lock) { byGeckoTab[geckoTabId]?.tabId }
    }

    /** True when [session] already holds a Gecko tab id binding. */
    internal fun hasSession(session: K): Boolean = synchronized(lock) { bySession.containsKey(session) }

    /** Drops the mapping held by [session] (renderer released or tab closed). */
    fun unregister(session: K) {
        synchronized(lock) {
            bySession.remove(session)?.let(byGeckoTab::remove)
        }
    }

    fun clear() {
        synchronized(lock) {
            byGeckoTab.clear()
            bySession.clear()
        }
    }

    internal fun size(): Int = synchronized(lock) { byGeckoTab.size }
}
