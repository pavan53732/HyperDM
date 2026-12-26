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
 * Manifests (HLS/DASH) stay under Possible links until [applyEnrichment] promotes an eligible
 * VOD manifest after `:media` parses it. Streaming segments (`.ts`, `.m4s`, `video/mp2t`,
 * `video/iso.segment`, `isSegment`) are never catalogued as standalone videos.
 *
 * One instance is normally owned per tab: a document change in that tab is a boundary, and
 * [reset] / [clear] handle a document disappearing. The catalog still attributes candidates by
 * the document id carried on the observation.
 */
class MediaCatalog(initialSkip: MediaSnifferSkip = MediaSnifferSkip()) {

    /** User-configured sniffer skips (extensions / content types) plus stream-segment suppression. */
    @Volatile
    private var skip: MediaSnifferSkip = initialSkip

    private val _candidates = MutableStateFlow<List<MediaCandidate>>(emptyList())
    val candidates: StateFlow<List<MediaCandidate>> = _candidates.asStateFlow()

    private val _confirmedCount = MutableStateFlow(0)
    val confirmedCount: StateFlow<Int> = _confirmedCount.asStateFlow()

    /**
     * Why offered observations were not offered as files. Counters only — no rejected URL is
     * retained — so the sheet can explain the gap without holding those URLs. It resets with the
     * catalog, exactly like [candidates].
     */
    private val _tally = MutableStateFlow(MediaTally.EMPTY)
    val tally: StateFlow<MediaTally> = _tally.asStateFlow()

    private val mutex = Mutex()
    private val byUrl = ConcurrentHashMap<String, MediaCandidate>()

    /**
     * Mutable tally behind [_tally]. Guarded by [mutex] so a count can never be attributed to a
     * document that was reset between the rejection and the bookkeeping.
     */
    private var counters = Counters()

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
            // The tally describes one document, so it resets with the candidate set.
            counters = Counters()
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
            // A closed tab's media is gone, so its accounting goes with it.
            counters = Counters()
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
        // Every rejection is attributed before returning, so `intercepted` always accounts for
        // itself through the tally. The classifier is evaluated in rejection order: a segment is
        // a segment even when its content type is a plain video type.
        val sourceType = classify(observation.contentType, observation.url)
        if (sourceType == null) {
            recordRejection(
                if (isSegmentContentType(observation.contentType) || observation.isSegment ||
                    isSegmentUrl(observation.url)
                ) {
                    RejectReason.SEGMENT
                } else {
                    RejectReason.NON_MEDIA
                },
            )
            return
        }
        if (observation.statusCode !in 200..299) {
            recordRejection(RejectReason.NON_SUCCESS)
            return
        }
        // Streaming segments are pieces of one video, never download candidates of their own.
        if (observation.isSegment || isSegmentContentType(observation.contentType) ||
            isSegmentUrl(observation.url)
        ) {
            recordRejection(RejectReason.SEGMENT)
            return
        }
        // User-configured sniffer skips run after segment attribution so tallies stay honest.
        if (!skip.allows(observation)) {
            recordRejection(RejectReason.NON_MEDIA)
            return
        }

        val doc = observation.documentId
        mutex.withLock {
            counters = counters.copy(intercepted = counters.intercepted + 1)
            if (doc != null) {
                // Late observations from a document that has been navigated away from are
                // rejected. A stale id is accepted again only when it is current, which
                // happens through reset() or after it falls out of the bounded set.
                if (doc in staleDocumentIds && doc != currentDocumentId) {
                    // A page that is already gone: its media belongs to no document here.
                    recordRejectionLocked(RejectReason.STALE_DOCUMENT)
                    publish()
                    return@withLock
                }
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
            // A repeat of a URL already recorded merges into the existing candidate; it is
            // reported as a duplicate so `intercepted` still accounts for every response.
            if (existing != null) {
                recordRejectionLocked(RejectReason.DUPLICATE)
            }
            val confirmed = sourceType == SourceType.DIRECT
            val fullLength = observation.totalLength ?: totalFromContentRange(observation.contentRange)
            // HTTP 206 with a small Content-Length is one byte range, not the whole file; only a
            // Content-Range total or a non-partial response gives a trustworthy full size.
            val observedLength = when {
                fullLength != null && fullLength > 0L -> fullLength
                observation.statusCode == 206 -> null
                else -> observation.contentLength
            }
            val candidate = MediaCandidate(
                id = existing?.id ?: idFor(key),
                url = key,
                hostLabel = UrlRedaction.hostLabel(key),
                sourceType = sourceType,
                confirmed = confirmed || (existing?.confirmed == true),
                tabId = observation.tabId,
                documentId = doc ?: currentDocumentId,
                contentType = observation.contentType ?: existing?.contentType,
                contentLength = listOfNotNull(observedLength, existing?.contentLength).maxOrNull(),
                durationMs = existing?.durationMs,
                displayName = displayName(observation.contentDisposition) ?: existing?.displayName,
                variants = existing?.variants ?: emptyList(),
                tracks = existing?.tracks ?: emptyList(),
                sessionRequirement = existing?.sessionRequirement ?: SessionRequirement.UNKNOWN,
                // An enriched manifest that was already promoted must not be demoted by a
                // later duplicate wire observation.
                availability = if (existing?.availability == Availability.AVAILABLE && existing.confirmed) {
                    Availability.AVAILABLE
                } else {
                    availabilityFor(sourceType)
                },
                estimatedSizeBytes = existing?.estimatedSizeBytes,
            )
            byUrl[key] = candidate
            publish()
        }
    }

    /**
     * Promotes (or demotes) an HLS/DASH candidate after [com.hyperdm.media.manifest.ManifestEnricher]
     * has parsed its manifest.
     *
     * A non-DRM, non-live VOD manifest with at least one variant becomes confirmed and available,
     * carrying its variants, tracks, duration and estimated size. Live/DRM/unsupported results are
     * recorded honestly as unavailable. When a confirmed manifest exists, leftover orphan segment
     * candidates on the same host are pruned so they cannot inflate the ready count.
     */
    suspend fun applyEnrichment(
        candidateId: String,
        enrichment: com.hyperdm.media.manifest.EnrichedManifest,
    ): Boolean = mutex.withLock {
            val target = byUrl.values.firstOrNull { it.id == candidateId } ?: return@withLock false
            if (target.sourceType != SourceType.HLS && target.sourceType != SourceType.DASH) return@withLock false
            val confirmed = enrichment.availability == Availability.AVAILABLE &&
                enrichment.variants.isNotEmpty()
            byUrl[target.url] = target.copy(
                confirmed = confirmed,
                availability = enrichment.availability,
                variants = enrichment.variants,
                tracks = enrichment.tracks,
                durationMs = enrichment.durationMs ?: target.durationMs,
                estimatedSizeBytes = enrichment.estimatedSizeBytes?.takeIf { confirmed },
                segmentCount = enrichment.segmentCount ?: target.segmentCount,
                firstSegmentFileName = enrichment.firstSegmentFileName ?: target.firstSegmentFileName,
            )
            if (confirmed) {
                val host = runCatching { java.net.URI(target.url).host }.getOrNull()
                val doc = target.documentId
                byUrl.entries.removeIf { (url, candidate) ->
                    candidate.id != candidateId &&
                        (doc == null || candidate.documentId == null || candidate.documentId == doc) &&
                        (isSegmentUrl(url) || isSegmentContentType(candidate.contentType) ||
                            (host != null && runCatching { java.net.URI(url).host }.getOrNull() == host &&
                                candidate.sourceType == SourceType.DIRECT &&
                                candidate.contentLength != null &&
                                candidate.contentLength < MIN_FULL_VIDEO_BYTES))
                }
            }
            modelOrder = null
            publish()
            return@withLock true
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
        if (observation.isSegment || isSegmentContentType(observation.contentType) || isSegmentUrl(url)) return
        if (!skip.allows(observation)) return
        val doc = observation.documentId

        mutex.withLock {
            counters = counters.copy(declared = counters.declared + 1)
            if (doc != null) {
                if (doc in staleDocumentIds && doc != currentDocumentId) {
                    recordRejectionLocked(RejectReason.STALE_DOCUMENT)
                    publish()
                    return@withLock
                }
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

            val sourceType = classify(observation.contentType, url) ?: SourceType.UNKNOWN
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

    /**
     * Attributes one rejection that happened before the catalog lock was taken, then republishes.
     *
     * The counters are updated under the catalog mutex so a reset cannot interleave between the
     * rejection and its bookkeeping: a count is always either fully inside the document it
     * describes or gone with it.
     */
    private suspend fun recordRejection(reason: RejectReason) {
        mutex.withLock {
            counters = counters.copy(intercepted = counters.intercepted + 1)
            recordRejectionLocked(reason)
            publish()
        }
    }

    /**
     * Bumps the counter for [reason]. The caller holds [mutex] and is responsible for having
     * already counted the observation as intercepted.
     */
    private fun recordRejectionLocked(reason: RejectReason) {
        counters = when (reason) {
            RejectReason.SEGMENT -> counters.copy(segments = counters.segments + 1)
            RejectReason.NON_MEDIA -> counters.copy(nonMedia = counters.nonMedia + 1)
            RejectReason.NON_SUCCESS -> counters.copy(nonSuccess = counters.nonSuccess + 1)
            RejectReason.DUPLICATE -> counters.copy(duplicates = counters.duplicates + 1)
            RejectReason.STALE_DOCUMENT -> counters.copy(staleDocument = counters.staleDocument + 1)
        }
    }

    /** Refilters visible candidates immediately when a non-secret sniffer preference changes. */
    fun updateSkip(settings: MediaSnifferSkip) {
        skip = settings
        synchronized(byUrl) {
            val visible = CandidateRanker.rank(byUrl.values.toList()).filter { skip.allows(it) }
            _candidates.value = visible
            val downloadable = visible.count { it.confirmed && it.availability == Availability.AVAILABLE }
            _confirmedCount.value = downloadable
            _tally.value = counters.toTally(admitted = visible.size, downloadable = downloadable)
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
        val downloadable = ranked.count { it.confirmed && it.availability == Availability.AVAILABLE }
        _confirmedCount.value = downloadable
        _tally.value = counters.toTally(admitted = ranked.size, downloadable = downloadable)
    }

    /** Projects the internal counters onto the public, immutable tally. */
    private fun Counters.toTally(admitted: Int, downloadable: Int): MediaTally = MediaTally(
        intercepted = intercepted,
        declared = declared,
        segments = segments,
        nonMedia = nonMedia,
        nonSuccess = nonSuccess,
        duplicates = duplicates,
        staleDocument = staleDocument,
        admitted = admitted,
        downloadable = downloadable,
    )

    /** Mutable, lock-guarded counters. Only [publish] turns them into a [MediaTally]. */
    private data class Counters(
        val intercepted: Int = 0,
        val declared: Int = 0,
        val segments: Int = 0,
        val nonMedia: Int = 0,
        val nonSuccess: Int = 0,
        val duplicates: Int = 0,
        val staleDocument: Int = 0,
    )

    private fun isPermutation(order: List<String>, ids: List<String>): Boolean =
        order.size == ids.size && order.distinct().size == order.size && order.toSet() == ids.toSet()

    private fun classify(contentType: String?, url: String? = null): SourceType? {
        val base = contentType?.substringBefore(';')?.trim()?.lowercase()
        if (base != null && isSegmentContentType(base)) return null
        when {
            base != null && (base.startsWith("video/") || base.startsWith("audio/")) &&
                base !in HLS_CONTENT_TYPES && base !in DASH_CONTENT_TYPES -> return SourceType.DIRECT
            base != null && base in HLS_CONTENT_TYPES -> return SourceType.HLS
            base != null && base in DASH_CONTENT_TYPES -> return SourceType.DASH
        }
        if (url != null && (base.isNullOrEmpty() || base in GENERIC_MANIFEST_TYPES)) {
            val ext = runCatching { java.net.URI(url).path.orEmpty().substringBefore('?').lowercase() }
                .getOrDefault("").substringAfterLast('.', "")
            if (ext == "m3u8") return SourceType.HLS
            if (ext == "mpd") return SourceType.DASH
        }
        return null
    }

    /**
     * Manifests are `UNSUPPORTED` until [applyEnrichment] proves a downloadable VOD plan; that
     * keeps live, DRM and broken manifests honestly unavailable without guessing.
     */
    private fun availabilityFor(sourceType: SourceType): Availability = when (sourceType) {
        SourceType.DIRECT -> Availability.AVAILABLE
        SourceType.HLS, SourceType.DASH, SourceType.UNKNOWN -> Availability.UNSUPPORTED
    }

    private fun isSegmentContentType(contentType: String?): Boolean {
        val base = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return false
        return base in SEGMENT_CONTENT_TYPES
    }

    private fun isSegmentUrl(url: String): Boolean {
        val path = runCatching {
            val uri = java.net.URI(url)
            uri.rawPath ?: uri.path ?: ""
        }.getOrNull() ?: return false
        return SEGMENT_PATH_PATTERNS.any { it.containsMatchIn(path) }
    }

    private fun totalFromContentRange(range: String?): Long? {
        if (range == null) return null
        val suffix = range.substringAfterLast('/', missingDelimiterValue = "").trim()
        return suffix.toLongOrNull()?.takeIf { it > 0L }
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

        /** Below this a DIRECT response is a partial clip, not a full main video. */
        internal const val MIN_FULL_VIDEO_BYTES = 1_000_000L

        internal val HLS_CONTENT_TYPES = setOf(
            "application/vnd.apple.mpegurl",
            "application/x-mpegurl",
            "application/mpegurl",
            "audio/mpegurl",
            "audio/x-mpegurl",
        )

        internal val DASH_CONTENT_TYPES = setOf(
            "application/dash+xml",
            "application/x-mpeg-dash+xml",
            "video/vnd.mpeg.dash.mpd",
        )

        internal val GENERIC_MANIFEST_TYPES = setOf(
            "text/plain",
            "application/octet-stream",
            "binary/octet-stream",
            "application/xml",
            "text/xml",
        )

        internal val SEGMENT_CONTENT_TYPES = setOf(
            "video/mp2t",
            "video/iso.segment",
            "video/mp4s",
            "audio/mp2t",
            "audio/iso.segment",
            "audio/mp4s",
        )

        internal val SEGMENT_PATH_PATTERNS = listOf(
            Regex("\\.(?:ts|m4s|cmfv|cmfa|m4f)$", RegexOption.IGNORE_CASE),
            Regex("(?:^|[._/-])seg(?:ment)?[-_]?\\d+", RegexOption.IGNORE_CASE),
            Regex("(?:^|[._/-])chunk[-_]?\\d+", RegexOption.IGNORE_CASE),
            Regex("(?:^|[._/-])fragment", RegexOption.IGNORE_CASE),
            Regex("(?:^|/)\\d{4,}\\.(?:ts|m4s)$", RegexOption.IGNORE_CASE),
        )

        /** A fresh catalog instance for tests. */
        fun empty(): MediaCatalog = MediaCatalog()
    }
}
