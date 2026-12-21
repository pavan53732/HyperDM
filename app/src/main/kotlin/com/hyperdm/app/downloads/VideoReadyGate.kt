package com.hyperdm.app.downloads

/**
 * Decides when the quiet "Video ready" shortcut appears: once per document, on the first
 * confirmed eligible video. Repeated media events, lower-ranked candidates, and inferred Possible
 * links never retrigger it.
 *
 * Every document that already showed the shortcut is remembered in a bounded, least-recently-used
 * set, so returning to a document (A -> B -> A) does not show it again while the memory stays
 * capped. A null document id carries no identity; it keeps the earlier conservative behavior
 * (evaluate against the last state and forget what was remembered), so a real document seen after
 * it may show the shortcut once.
 */
class VideoReadyGate {

    // Access-ordered LRU: reads and writes move an entry to the end, and the eldest is evicted.
    private val shownDocuments = object :
        LinkedHashMap<String, Unit>(MAX_REMEMBERED_DOCUMENTS, 0.75f, /* accessOrder = */ true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean =
            size > VideoReadyGate.MAX_REMEMBERED_DOCUMENTS
    }

    private var lastDocumentId: String? = null
    private var shownForDocument = false

    /**
     * Returns true exactly once per document, when it first sees a confirmed video.
     *
     * [documentId] is null when the active document is unknown. That keeps the previous
     * conservative behavior: the current-document state is reset and remembered documents are
     * dropped, so the next real document may show the shortcut once.
     */
    fun evaluate(documentId: String?, confirmedVideoCount: Int): Boolean {
        if (documentId == null) {
            if (lastDocumentId != null) {
                lastDocumentId = null
                shownForDocument = false
                shownDocuments.clear()
            }
        } else if (documentId != lastDocumentId) {
            lastDocumentId = documentId
            // Reading also marks the document as the most recently used one for LRU eviction.
            shownForDocument = shownDocuments[documentId] != null
        }
        if (confirmedVideoCount > 0 && !shownForDocument) {
            shownForDocument = true
            if (documentId != null) {
                shownDocuments[documentId] = Unit
            }
            return true
        }
        return false
    }

    /** Forgets every remembered document, for example when the state they came from is gone. */
    fun reset() {
        lastDocumentId = null
        shownForDocument = false
        shownDocuments.clear()
    }

    companion object {
        /** Upper bound on remembered documents; the least recently seen one is evicted first. */
        const val MAX_REMEMBERED_DOCUMENTS = 32
    }
}
