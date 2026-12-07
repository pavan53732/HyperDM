package com.hyperdm.browser.session

import java.util.concurrent.ConcurrentHashMap

/**
 * The set of open tabs, keyed by stable tab id.
 *
 * - Navigation is independent per tab: mutating one tab never touches another.
 * - Only ordinary tab metadata is exposed to persistence ([persistentMetadata]); private-tab
 *   metadata stays in memory only and never reaches a [TabStore] or history recording.
 * - Releasing an engine session keeps the tab entry; ordinary tabs restore on demand from
 *   metadata via [restore].
 */
class TabRegistry(
    private val documentIds: IdGenerator = IdGenerator.random(),
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val sessions = ConcurrentHashMap<String, TabSession>()

    /** Shared history recorder; private tabs never invoke it. */
    @Volatile
    var historyRecorder: HistoryRecorder? = null

    /** Creates a new tab with a fresh tab id (unless [tabId] is supplied). */
    fun create(
        privacyMode: PrivacyMode = PrivacyMode.NORMAL,
        tabId: String? = null,
    ): TabSession {
        val id = tabId ?: generateUnusedTabId()
        require(!sessions.containsKey(id)) { "Tab $id already exists" }
        val tab = TabSession.create(
            tabId = id,
            privacyMode = privacyMode,
            documentIds = documentIds,
            historyRecorder = historyRecorder,
            clock = clock,
        )
        sessions[id] = tab
        return tab
    }

    fun get(tabId: String): TabSession? = sessions[tabId]

    fun isPrivate(tabId: String): Boolean = sessions[tabId]?.isPrivate ?: false

    /** Current document id for a tab, or null when the tab is unknown. */
    fun currentDocumentId(tabId: String): String? = sessions[tabId]?.currentDocumentId

    /**
     * Closes the tab's engine and drops the tab entry. Private and ordinary tabs alike are
     * dropped from memory; only ordinary metadata may have been persisted earlier.
     */
    fun remove(tabId: String): Boolean {
        val tab = sessions.remove(tabId) ?: return false
        tab.closeEngine()
        return true
    }

    /** Snapshot of the currently open tabs. */
    fun tabs(): List<TabSession> = sessions.values.toList()

    fun size(): Int = sessions.size

    /** Metadata eligible for persistence: ordinary tabs only. */
    fun persistentMetadata(): List<TabMetadata> =
        sessions.values.filter { !it.isPrivate }.map { it.toMetadata() }

    /**
     * Restores a persisted ordinary tab on demand, reusing its stored tab and document
     * identity. Private metadata is never restored. If the tab id is already open, the
     * existing session is returned.
     */
    fun restore(metadata: TabMetadata): TabSession? {
        if (metadata.isPrivate) return null
        sessions[metadata.tabId]?.let { return it }
        val tab = TabSession.restore(
            metadata = metadata,
            documentIds = documentIds,
            historyRecorder = historyRecorder,
            clock = clock,
        )
        sessions[metadata.tabId] = tab
        return tab
    }

    /** Restores every persisted ordinary tab from [store]. */
    suspend fun restoreOrdinaryTabs(from: TabStore) {
        from.loadOrdinaryTabs().forEach { restore(it) }
    }

    /**
     * Whether a durable download may be created from a tab. Private tabs require an
     * explicit user action; unknown tabs defer to the caller (allowed).
     */
    fun durableDownloadAllowed(tabId: String, explicitUserAction: Boolean): Boolean {
        val tab = sessions[tabId] ?: return true
        return PrivateDownloadPolicy.durableDownloadAllowed(tab.isPrivate, explicitUserAction)
    }

    private fun generateUnusedTabId(): String {
        var candidate: String
        do {
            candidate = documentIds.next()
        } while (sessions.containsKey(candidate))
        return candidate
    }
}
