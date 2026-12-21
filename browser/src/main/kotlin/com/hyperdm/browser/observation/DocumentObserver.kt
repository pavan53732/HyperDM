package com.hyperdm.browser.observation

import com.hyperdm.core.media.MediaObservation
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull

/**
 * Attribution boundary between engine observations and the media catalog.
 *
 * ## Id space
 *
 * Observations carry Gecko's own document id: the string the extension forwards from
 * `webRequest.details.documentId`. The tab identity is the HyperDM tab id stamped by
 * `SessionTabIdMap`, never Gecko's integer tab number. This class compares Gecko document ids
 * only with other Gecko document ids; it never compares them with the document UUIDs minted by
 * `TabRegistry` / `GeckoBrowserSession`, which live in a different id space and can never be
 * equal.
 *
 * ## Reconciliation rule, per tab
 *
 * - The first document id seen for a tab is adopted.
 * - An observation for the adopted (current) document is accepted.
 * - An id that was adopted earlier and then superseded is rejected as late.
 * - A previously unseen id is adopted as the tab's new document.
 *
 * State is bounded: each tab keeps one current id plus at most [maxSupersededDocuments]
 * superseded ids, and [onTabUnregistered] drops the tab's entry entirely.
 *
 * ## Caveats
 *
 * - Gecko document ids are opaque, so "newer" cannot be proven by comparison. A late
 *   observation from a document that was never seen, or whose id was evicted from the bounded
 *   superseded set, is indistinguishable from a navigation and is adopted. The bound limits how
 *   long (and how much) an old id is remembered.
 * - `documentId` identifies the *requesting* document, so a subframe has its own id.
 *   Interleaved subframe media can therefore supersede the top-level document id.
 */
class DocumentObserver(
    private val maxSupersededDocuments: Int = DEFAULT_MAX_SUPERSEDED_DOCUMENTS,
) {

    init {
        require(maxSupersededDocuments >= 0) { "maxSupersededDocuments must be >= 0" }
    }

    private val tabs = ConcurrentHashMap<String, TabDocuments>()

    /**
     * True when [documentId] would be accepted for [tabId]: it is the current document, it is a
     * previously unseen id that would be adopted, or nothing has been observed for the tab yet.
     * False for null ids and for superseded documents.
     *
     * This is a non-mutating query.
     */
    fun isCurrent(tabId: String, documentId: String?): Boolean {
        if (documentId == null) return false
        val state = tabs[tabId] ?: return true
        return state.isCurrent(documentId)
    }

    /**
     * Returns [observation] when it is attributable to the tab's current (or newly adopted)
     * document, or null when it must be dropped.
     *
     * Wire observations require a document id: without it the observation cannot be proven to
     * belong to the document that is current now, and accepting it could re-populate a catalog
     * for a document that has already been replaced. A missing tab id is different: messages
     * from an extension background script carry no sender session, so there is no tab to
     * reconcile against here. They pass through with their document id and are attributed to
     * the selected tab downstream, where the per-tab catalog still rejects stale documents.
     */
    fun filter(observation: MediaObservation): MediaObservation? {
        val documentId = observation.documentId ?: return null
        val tabId = observation.tabId ?: return observation
        return if (observe(tabId, documentId)) observation else null
    }

    /**
     * Attribution for page-declared (content-script) media.
     *
     * Declared media is unconfirmed and the catalog attaches an observation without a document
     * id to the document it is currently tracking, so an observation that cannot be reconciled
     * is passed through rather than dropped. When both ids are present it is reconciled exactly
     * like [filter], so declared media from a superseded document is still rejected.
     */
    fun filterDeclared(observation: MediaObservation): MediaObservation? {
        val tabId = observation.tabId
        val documentId = observation.documentId
        if (tabId == null || documentId == null) return observation
        return if (observe(tabId, documentId)) observation else null
    }

    /** Drops everything tracked for a closed, hibernated or otherwise unregistered tab. */
    fun onTabUnregistered(tabId: String) {
        tabs.remove(tabId)
    }

    /** Drops all tracked state. */
    fun clear() {
        tabs.clear()
    }

    /** Number of tabs with tracked state (diagnostics and bounds tests only). */
    internal fun trackedTabCount(): Int = tabs.size

    /** Number of ids tracked for one tab, at most `1 + maxSupersededDocuments`. */
    internal fun trackedDocumentCount(tabId: String): Int = tabs[tabId]?.trackedCount() ?: 0

    private fun observe(tabId: String, documentId: String): Boolean =
        tabs.computeIfAbsent(tabId) { TabDocuments(maxSupersededDocuments) }.observe(documentId)

    /**
     * Per-tab state: one current document id and a bounded deque of superseded ids.
     *
     * The message delegate runs off the main thread, so every mutation and read is synchronized
     * on the state instance; the outer map is concurrent.
     */
    private class TabDocuments(private val maxSuperseded: Int) {

        private var current: String? = null
        private val superseded = ArrayDeque<String>()

        /** Returns true when the id is accepted (current or newly adopted), false when late. */
        @Synchronized
        fun observe(documentId: String): Boolean {
            val now = current
            if (now == documentId) return true
            if (superseded.contains(documentId)) return false
            if (now != null) {
                superseded.addLast(now)
                while (superseded.size > maxSuperseded) superseded.removeFirst()
            }
            current = documentId
            return true
        }

        @Synchronized
        fun isCurrent(documentId: String): Boolean = current == null || current == documentId

        @Synchronized
        fun trackedCount(): Int = (if (current != null) 1 else 0) + superseded.size
    }

    companion object {
        /**
         * Enough to cover a navigation burst while keeping the worst case small: 1000 open tabs
         * hold at most 1000 * (1 + 4) ids.
         */
        const val DEFAULT_MAX_SUPERSEDED_DOCUMENTS = 4
    }
}

/** Filters a stream of browser observations down to those attributable to current documents. */
fun Flow<MediaObservation>.attributed(observer: DocumentObserver): Flow<MediaObservation> =
    mapNotNull { observer.filter(it) }
