package com.hyperdm.media.discovery

import com.hyperdm.core.media.MediaObservation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.LinkedHashMap

/**
 * Per-document discovery state. It merges page declarations with browser observations and tracks
 * confirmation, keeping the confirmation step decoupled from ranking: ranking consumers act on
 * [confirmedCandidates] only, and [possibleCandidates] are never promoted by ranking.
 *
 * Semantics mirror ARCHITECTURE.md "Discovery before Play" and "Direct links and confirmation":
 *  - All page-supplied declarations start [Confidence.POSSIBLE] and never confirm themselves.
 *  - A successful browser-observed response whose content type identifies supported direct media
 *    confirms the matching candidate immediately (same tab and document). Manifests (HLS/DASH)
 *    stay possible until eligibility is parsed by a later stage.
 *  - An observation for a different document is ignored (stale documents never populate the list).
 *  - Deduplication is keyed on the exact resolved URL, so distinct signed URLs are never merged and
 *    query parameters are preserved.
 *  - A failed or non-media observation never demotes an already confirmed candidate.
 */
class DiscoveryStore {

    private val lock = Any()

    private val _candidates = MutableStateFlow<List<DiscoveryCandidate>>(emptyList())
    val candidates: StateFlow<List<DiscoveryCandidate>> = _candidates.asStateFlow()

    private val byKey = LinkedHashMap<String, DiscoveryCandidate>()

    /**
     * Probe bookkeeping for the active document. It is part of the per-document state: a new
     * document discards it, so a terminal result never suppresses a probe in the next document.
     */
    private val probes = LinkedHashMap<String, ProbeRecord>()
    private var currentTabId: String? = null
    private var currentDocumentId: String? = null

    /** Starts a new document; candidates and probe results from the previous document are dropped. */
    fun beginDocument(tabId: String, documentId: String) {
        synchronized(lock) {
            currentTabId = tabId
            currentDocumentId = documentId
            byKey.clear()
            probes.clear()
            publish()
        }
    }

    /** Ingests scanner output for the active document. Ignored when the document changed. */
    fun submitDeclarations(documentId: String, declarations: List<DeclaredMedia>) {
        synchronized(lock) {
            if (documentId != currentDocumentId) return
            for (d in declarations) {
                upsert(
                    key = d.url,
                    url = d.url,
                    origin = SourceOrigin.MARKUP,
                    sources = setOf(d.kind),
                    confidence = Confidence.POSSIBLE,
                )
            }
            publish()
        }
    }

    /**
     * Records a browser observation. A supported direct-media response for an existing candidate
     * promotes it to confirmed; a previously unknown URL becomes a network-origin candidate.
     * Non-2xx responses, non-media content types, and observations from another document are
     * ignored. A failed observation never demotes a confirmed candidate.
     */
    fun observe(observation: MediaObservation) {
        val sourceType = classify(observation.contentType) ?: return
        if (observation.statusCode !in 200..299) return
        synchronized(lock) {
            if (observation.documentId != null && currentDocumentId != null && observation.documentId != currentDocumentId) return
            val confidence = if (sourceType == SourceTypeObserved.DIRECT) Confidence.CONFIRMED else Confidence.POSSIBLE
            upsert(
                key = observation.url,
                url = observation.url,
                origin = SourceOrigin.NETWORK,
                sources = emptySet(),
                confidence = confidence,
                contentType = observation.contentType,
            )
            publish()
        }
    }

    /** Records a user-shared or pasted link as a possible candidate. */
    fun markUserShared(url: String) {
        synchronized(lock) {
            upsert(url, url, SourceOrigin.USER_SHARED, emptySet(), Confidence.POSSIBLE)
            publish()
        }
    }

    /** Explicit user confirmation of an eligible link (plan: user explicitly confirms an eligible link). */
    fun confirmUserCandidate(key: String) {
        synchronized(lock) {
            val existing = byKey[key] ?: return
            byKey[key] = existing.copy(confidence = Confidence.CONFIRMED)
            publish()
        }
    }

    /**
     * Atomically claims [key] for one probe in [documentId].
     *
     * Returns false when the store has moved to another document, when a probe is already in
     * flight, or when a terminal result already exists for this URL in this document. The claim
     * must be released with [finishProbe] or [abandonProbe].
     */
    fun tryBeginProbe(documentId: String, key: String): Boolean {
        synchronized(lock) {
            if (documentId != currentDocumentId) return false
            if (probes.containsKey(key)) return false
            probes[key] = ProbeRecord(key, ProbeStatus.IN_FLIGHT)
            return true
        }
    }

    /**
     * Records a terminal probe result. Results for a document that is no longer active are
     * discarded. A [ProbeStatus.SUPPORTED] result may promote an existing candidate to
     * [Confidence.CONFIRMED]; no result ever demotes a confirmed candidate.
     */
    fun finishProbe(
        documentId: String,
        key: String,
        status: ProbeStatus,
        contentType: String? = null,
    ) {
        require(status != ProbeStatus.IN_FLIGHT) { "finishProbe needs a terminal status" }
        synchronized(lock) {
            if (documentId != currentDocumentId) return
            probes[key] = ProbeRecord(key, status, contentType)
            if (status != ProbeStatus.SUPPORTED) return
            val existing = byKey[key] ?: return
            if (existing.confidence == Confidence.CONFIRMED) return
            byKey[key] = existing.copy(
                confidence = Confidence.CONFIRMED,
                contentTypeSeen = contentType ?: existing.contentTypeSeen,
            )
            publish()
        }
    }

    /** Releases an in-flight claim after cancellation, so a later attempt may probe again. */
    fun abandonProbe(documentId: String, key: String) {
        synchronized(lock) {
            if (documentId != currentDocumentId) return
            if (probes[key]?.status == ProbeStatus.IN_FLIGHT) probes.remove(key)
        }
    }

    /** Probe records for the active document, in claim order. */
    fun probeRecords(): List<ProbeRecord> = synchronized(lock) { probes.values.toList() }

    /** Status of [key] in the active document, or null when it was never probed. */
    fun probeStatus(key: String): ProbeStatus? = synchronized(lock) { probes[key]?.status }

    /** Confirmed candidates: the only set ranking/count UI may act on. */
    fun confirmedCandidates(): List<DiscoveryCandidate> =
        synchronized(lock) { byKey.values.filter { it.confidence == Confidence.CONFIRMED } }

    /** Possible (unconfirmed) candidates, shown under Possible links. */
    fun possibleCandidates(): List<DiscoveryCandidate> =
        synchronized(lock) { byKey.values.filter { it.confidence == Confidence.POSSIBLE } }

    fun candidatesFor(origin: SourceOrigin): List<DiscoveryCandidate> =
        synchronized(lock) { byKey.values.filter { it.primaryOrigin == origin } }

    fun snapshot(): List<DiscoveryCandidate> =
        synchronized(lock) { byKey.values.toList() }

    val currentDocument: String? get() = synchronized(lock) { currentDocumentId }

    private fun upsert(
        key: String,
        url: String,
        origin: SourceOrigin,
        sources: Set<DeclarationKind>,
        confidence: Confidence,
        contentType: String? = null,
    ) {
        val existing = byKey[key]
        if (existing == null) {
            byKey[key] = DiscoveryCandidate(
                key = key,
                url = url,
                primaryOrigin = origin,
                origins = setOf(origin),
                sources = if (sources.isEmpty()) emptySet() else sources,
                confidence = confidence,
                contentTypeSeen = contentType,
            )
            return
        }
        byKey[key] = existing.copy(
            origins = existing.origins + origin,
            sources = if (sources.isEmpty()) existing.sources else existing.sources + sources,
            confidence = if (existing.confidence == Confidence.CONFIRMED || confidence == Confidence.CONFIRMED) {
                Confidence.CONFIRMED
            } else {
                Confidence.POSSIBLE
            },
            contentTypeSeen = contentType ?: existing.contentTypeSeen,
        )
    }

    private fun publish() {
        val ranked = byKey.values.sortedWith(
            compareByDescending<DiscoveryCandidate> { it.confidence == Confidence.CONFIRMED }
                .thenBy { it.primaryOrigin.ordinal },
        )
        _candidates.value = ranked
    }

    private enum class SourceTypeObserved { DIRECT, HLS, DASH }

    private fun classify(contentType: String?): SourceTypeObserved? {
        val base = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return null
        return when {
            base.startsWith("video/") || base.startsWith("audio/") -> SourceTypeObserved.DIRECT
            base == "application/vnd.apple.mpegurl" || base == "application/x-mpegurl" -> SourceTypeObserved.HLS
            base == "application/dash+xml" -> SourceTypeObserved.DASH
            else -> null
        }
    }

    companion object {
        /** A fresh store for tests. */
        fun empty(): DiscoveryStore = DiscoveryStore()
    }
}
