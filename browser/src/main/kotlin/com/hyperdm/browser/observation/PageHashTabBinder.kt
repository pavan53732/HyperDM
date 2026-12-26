package com.hyperdm.browser.observation

import com.hyperdm.browser.SessionTabIdMap

/**
 * Java `String.hashCode()` equivalent shared with the extension scripts.
 *
 * The extension computes the same signed 32-bit value over the top document URL (without
 * fragment), so only an integer hash crosses the native bridge, never a raw page address.
 */
internal fun String.javaHashCode(): Int {
    var hash = 0
    for (unit in this) {
        hash = 31 * hash + unit.code
    }
    return hash
}

/**
 * Binds Gecko's numeric tab id to the HyperDM tab id that owns the matching session.
 *
 * GeckoView 161 delivers native messages from this built-in extension through the runtime
 * dispatcher with `sender.session == null`, so a content-script session port cannot supply
 * the binding. The extension instead sends a bounded hash of the top document URL alongside
 * Gecko's numeric tab id (on main-frame navigation and on `pageMedia`); native matches that
 * hash against its own per-session URL state and registers the mapping once.
 *
 * Two tabs open on the exact same URL share a hash. In that case the binder prefers a session
 * that has no Gecko binding yet, and per-tab document reconciliation in [DocumentObserver]
 * still rejects stale documents afterwards. Gecko's integer is only a lookup key and is
 * never used as a HyperDM tab identity.
 */
internal class PageHashTabBinder<K : Any>(
    private val sessionsForHash: (Int) -> List<K>,
    private val tabIdsBySession: SessionTabIdMap<K>,
    private val geckoTabIds: GeckoTabIdMap<K>,
) {
    fun bind(geckoTabId: Int?, pageHash: String?): String? {
        val geckoId = geckoTabId?.takeIf { it >= 0 } ?: return null
        geckoTabIds.tabIdFor(geckoId)?.let { return it }
        val hash = pageHash?.trim()?.toIntOrNull() ?: return null
        val session = sessionsForHash(hash)
            .firstOrNull { !geckoTabIds.hasSession(it) }
            ?: sessionsForHash(hash).firstOrNull()
            ?: return null
        val tabId = tabIdsBySession.tabIdFor(session) ?: return null
        geckoTabIds.register(session, geckoId, tabId)
        return tabId
    }
}
