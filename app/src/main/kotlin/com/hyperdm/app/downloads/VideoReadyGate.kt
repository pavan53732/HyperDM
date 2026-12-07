package com.hyperdm.app.downloads

/**
 * Decides when the quiet "Video ready" shortcut appears: once per active document, on the first
 * confirmed eligible video. Repeated media events, lower-ranked candidates, and inferred Possible
 * links never retrigger it. A new document resets the gate.
 */
class VideoReadyGate {

    private var lastDocumentId: String? = null
    private var shownForDocument = false

    /** Returns true exactly once per document, when it first sees a confirmed video. */
    fun evaluate(documentId: String?, confirmedVideoCount: Int): Boolean {
        if (documentId != lastDocumentId) {
            lastDocumentId = documentId
            shownForDocument = false
        }
        if (confirmedVideoCount > 0 && !shownForDocument) {
            shownForDocument = true
            return true
        }
        return false
    }

    fun reset() {
        lastDocumentId = null
        shownForDocument = false
    }
}
