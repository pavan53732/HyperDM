package com.hyperdm.media

import com.hyperdm.core.network.UrlRedaction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * The media catalog. It deduplicates browser observations per document, confirms supported media,
 * and exposes the ranked list the toolbar and native download sheet consume.
 *
 * Confirmation uses a successful browser-observed response with a supported media content type.
 * Manifests (HLS/DASH) stay under Possible links until `:media` parses them and checks eligibility.
 *
 * One instance is normally owned per tab: a document change in that tab is a boundary, and
 * [reset] / [clear] handle a document disappearing. The catalog still attributes candidates by
 * the document id carried on the observation.
 */
class MediaCatalog {

    private val _candidates = MutableStateFlow<List<MediaCandidate>>(emptyList())
    val candidates: StateFlow<List<MediaCandidate>> = _candidates.asStateFlow()

    private val _confirmedCount = MutableStateFlow(0)
    val confirmedCount: StateFlow<Int> = _confirmedCount.asStateFlow()

    private val mutex = Mutex()
    private val byUrl = ConcurrentHashMap<String, MediaCandidate>()

    /**
     * Documents that have been navigated away from, oldest first. It is bounded to
     * [MAX_STALE_DOCUMENTS] so a long-lived catalog cannot grow without limit; once an id is
     * evicted, a late observation from it is treated as a new document again.
     */
    private val staleDocumentIds = LinkedHashSet<String>()
    private var currentDocumentId: String? = null

    /**
     * The last model-provided order, or null for local ranking. It is a preference over the same
     * candidates, never a source of them: [publish] applies it only while it is still a
     * permutation of the locally ranked IDs, and any new observation or reset drops it.
     */
    private var modelOrder: List<String>? = null

    /**
     * Drops all candidates when the active document changes.
     *
     * The previous document is remembered as stale, so observations that arrive late from it
     * cannot repopulate the catalog. The stale set is bounded (FIFO, [MAX_STALE_DOCUMENTS]);
     * a document that has been evicted can be adopted again.
     *
     * Pass [expectedDocumentId] when the next document is already known (from the tab's
     * navigation state): it is attributed immediately, and a reset for the document the
     * catalog is already tracking is a no-op rather than a wipe. If that document was marked
     * stale earlier, it becomes current again and its observations are accepted: a stale id
     * is rejected only while it is not the current document.
     */
    suspend fun reset(expectedDocumentId: String? = null) {
        mutex.withLock {
            if (expectedDocumentId != null && currentDocumentId == expectedDocumentId) return@withLock
            currentDocumentId?.let(::markStale)
            currentDocumentId = expectedDocumentId
            byUrl.clear()
            modelOrder = null
            publish()
        }
    }

    /**
     * Drops the candidates for a document that is gone (a closed tab or a discarded document)
     * without marking it stale, so the same document can be observed again if it is restored.
     * This never leaves state that rejects the next document.
     *
     * When [expectedDocumentId] is given the call is guarded: nothing is cleared unless it is
     * the document the catalog is currently tracking, so a late close for another tab cannot
     * wipe this one.
     */
    suspend fun clear(expectedDocumentId: String? = null) {
        mutex.withLock {
            if (expectedDocumentId != null && currentDocumentId != expectedDocumentId) return@withLock
            currentDocumentId = null
            byUrl.clear()
            modelOrder = null
            publish()
        }
    }

    /**
     * Records a browser observation, confirming it when it identifies supported media.
     *
     * A document id that differs from the current one is a boundary: the previous document is
     * marked stale, its candidates are dropped, and the new document is adopted. Observations
     * from a document that was already navigated away from are ignored.
     */
    suspend fun observe(observation: com.hyperdm.core.media.MediaObservation) {
        val sourceType = classify(observation.contentType) ?: return
        if (observation.statusCode !in 200..299) return

        val doc = observation.documentId
        mutex.withLock {
            if (doc != null) {
                // Late observations from a document that has been navigated away from are
                // rejected. A stale id is accepted again only when it is current, which
                // happens through reset() or after it falls out of the bounded set.
                if (doc in staleDocumentIds && doc != currentDocumentId) return@withLock
                val current = currentDocumentId
                if (current == null) {
                    currentDocumentId = doc
                } else if (doc != current) {
                    // A new document in the same tab replaces the old one's media.
                    markStale(current)
                    currentDocumentId = doc
                    byUrl.clear()
                }
            }
            // A new observation changes the candidate set; a model order from the old set no
            // longer describes it and is dropped rather than guessed at.
            modelOrder = null
            val key = observation.url
            val existing = byUrl[key]
            val confirmed = sourceType == SourceType.DIRECT
            val candidate = MediaCandidate(
                id = existing?.id ?: idFor(key),
                url = key,
                hostLabel = UrlRedaction.hostLabel(key),
                sourceType = sourceType,
                confirmed = confirmed || (existing?.confirmed == true),
                tabId = observation.tabId,
                documentId = doc ?: currentDocumentId,
                contentType = observation.contentType,
                contentLength = observation.contentLength ?: existing?.contentLength,
                durationMs = existing?.durationMs,
                displayName = displayName(observation.contentDisposition) ?: existing?.displayName,
                variants = existing?.variants ?: emptyList(),
                tracks = existing?.tracks ?: emptyList(),
                sessionRequirement = existing?.sessionRequirement ?: SessionRequirement.UNKNOWN,
                availability = availabilityFor(sourceType),
            )
            byUrl[key] = candidate
            publish()
        }
    }

    /**
     * Records media declared by the page DOM (a content script), not observed on the wire.
     *
     * Declared media is always inferred: the candidate is created with `confirmed = false` and
     * never contributes to [confirmedCount], even when its declared MIME type looks like direct
     * media. A later [observe] of the same URL can confirm it; a declaration can never demote an
     * already-confirmed candidate.
     *
     * The document boundary is the same as [observe]: a different document id marks the previous
     * document stale and drops its candidates, and a late declaration from a stale document is
     * ignored. Candidates are deduplicated by URL.
     */
    suspend fun observeDeclared(observation: com.hyperdm.core.media.MediaObservation) {
        val url = observation.url
        if (url.isBlank()) return
        val doc = observation.documentId

        mutex.withLock {
            if (doc != null) {
                if (doc in staleDocumentIds && doc != currentDocumentId) return@withLock
                val current = currentDocumentId
                if (current == null) {
                    currentDocumentId = doc
                } else if (doc != current) {
                    markStale(current)
                    currentDocumentId = doc
                    byUrl.clear()
                }
            }

            val existing = byUrl[url]
            if (existing != null) {
                // An already-confirmed candidate keeps its evidence; a declaration adds nothing.
                if (existing.confirmed) return@withLock
                // Same URL: fill in provenance we did not have yet, but never change the source
                // type or availability that an earlier observation established.
                byUrl[url] = existing.copy(
                    tabId = existing.tabId ?: observation.tabId,
                    documentId = existing.documentId ?: doc ?: currentDocumentId,
                    contentType = existing.contentType ?: observation.contentType,
                )
                modelOrder = null
                publish()
                return@withLock
            }

            val sourceType = classify(observation.contentType) ?: SourceType.UNKNOWN
            byUrl[url] = MediaCandidate(
                id = idFor(url),
                url = url,
                hostLabel = UrlRedaction.hostLabel(url),
                sourceType = sourceType,
                confirmed = false,
                tabId = observation.tabId,
                documentId = doc ?: currentDocumentId,
                contentType = observation.contentType,
                contentLength = null,
                durationMs = null,
                displayName = null,
                sessionRequirement = SessionRequirement.UNKNOWN,
                availability = availabilityFor(sourceType),
            )
            modelOrder = null
            publish()
        }
    }

    /**
     * Applies an optional model-provided order over the current candidates.
     *
     * [order] must list exactly the current candidate IDs once each; anything else (unknown,
     * missing, duplicated, or extra IDs) is ignored and local ranking stays. Applying an order
     * never adds, removes, or rewrites a candidate, so a model response cannot introduce a URL.
     */
    suspend fun rankWithModel(order: List<String>) {
        mutex.withLock {
            val ids = byUrl.keys.map(::idFor)
            if (!isPermutation(order, ids)) return@withLock
            modelOrder = order
            publish()
        }
    }

    /** Remembers [documentId] as stale, keeping the FIFO set within [MAX_STALE_DOCUMENTS]. */
    private fun markStale(documentId: String) {
        staleDocumentIds.remove(documentId)
        staleDocumentIds.add(documentId)
        while (staleDocumentIds.size > MAX_STALE_DOCUMENTS) {
            staleDocumentIds.remove(staleDocumentIds.first())
        }
    }

    private fun publish() {
        val local = CandidateRanker.rank(byUrl.values.toList())
        val order = modelOrder
        val ranked = if (order != null && isPermutation(order, local.map { it.id })) {
            val byId = local.associateBy { it.id }
            order.map { byId.getValue(it) }
        } else {
            local
        }
        _candidates.value = ranked
        _confirmedCount.value = ranked.count { it.confirmed && it.availability == Availability.AVAILABLE }
    }

    private fun isPermutation(order: List<String>, ids: List<String>): Boolean =
        order.size == ids.size && order.distinct().size == order.size && order.toSet() == ids.toSet()

    private fun classify(contentType: String?): SourceType? {
        val base = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return null
        return when {
            base.startsWith("video/") || base.startsWith("audio/") -> SourceType.DIRECT
            base == "application/vnd.apple.mpegurl" || base == "application/x-mpegurl" -> SourceType.HLS
            base == "application/dash+xml" -> SourceType.DASH
            else -> null
        }
    }

    private fun availabilityFor(sourceType: SourceType): Availability = when (sourceType) {
        SourceType.DIRECT -> Availability.AVAILABLE
        SourceType.HLS, SourceType.DASH -> Availability.UNSUPPORTED
        SourceType.UNKNOWN -> Availability.UNSUPPORTED
    }

    private fun displayName(contentDisposition: String?): String? {
        if (contentDisposition.isNullOrBlank()) return null
        val match = Regex("filename=\"?([^\";]+)\"?").find(contentDisposition) ?: return null
        return match.groupValues[1].trim().takeIf { it.isNotEmpty() }
    }

    /**
     * Opaque candidate id. The per-instance random salt makes it non-correlatable with the
     * URL across runs (a bare URL hash would be dictionary-guessable by a ranking model),
     * while staying stable within this catalog's lifetime.
     */
    private fun idFor(url: String): String =
        "c" + Integer.toHexString((url + idSalt).hashCode())

    private val idSalt: String = java.util.UUID.randomUUID().toString()

    companion object {
        /** Maximum number of remembered stale document ids. */
        internal const val MAX_STALE_DOCUMENTS = 16

        /** A fresh catalog instance for tests. */
        fun empty(): MediaCatalog = MediaCatalog()
    }
}
