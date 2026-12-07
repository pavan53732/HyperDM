package com.hyperdm.browser.observation

import com.hyperdm.browser.session.TabRegistry
import com.hyperdm.core.media.MediaObservation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull

/**
 * Attribution boundary between engine observations and the media catalog.
 *
 * Every observation must carry the tab and document it was produced under. Observations for
 * unknown tabs, missing provenance, or stamped with a document id that is no longer the
 * tab's current one are late (stale) and rejected. When a document changes, the tab emits
 * its document-change event and the catalog invalidates per-document candidates; this
 * boundary guarantees no observation from a previous document re-populates the catalog.
 */
class DocumentObserver(private val tabs: TabRegistry) {

    /** True when [documentId] is the tab's current committed document. */
    fun isCurrent(tabId: String, documentId: String?): Boolean {
        if (documentId == null) return false
        val current = tabs.currentDocumentId(tabId) ?: return false
        return current == documentId
    }

    /**
     * Returns the observation when it is attributable to the tab's current document, or
     * null when it is rejected (unknown tab, missing provenance, or stale document).
     */
    fun filter(observation: MediaObservation): MediaObservation? {
        val tabId = observation.tabId ?: return null
        val documentId = observation.documentId ?: return null
        return if (isCurrent(tabId, documentId)) observation else null
    }
}

/** Filters a stream of browser observations down to those attributable to current documents. */
fun Flow<MediaObservation>.attributed(observer: DocumentObserver): Flow<MediaObservation> =
    mapNotNull { observer.filter(it) }
