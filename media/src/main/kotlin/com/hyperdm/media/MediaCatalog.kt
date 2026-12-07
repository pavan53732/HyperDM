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
 */
class MediaCatalog {

    private val _candidates = MutableStateFlow<List<MediaCandidate>>(emptyList())
    val candidates: StateFlow<List<MediaCandidate>> = _candidates.asStateFlow()

    private val _confirmedCount = MutableStateFlow(0)
    val confirmedCount: StateFlow<Int> = _confirmedCount.asStateFlow()

    private val mutex = Mutex()
    private val byUrl = ConcurrentHashMap<String, MediaCandidate>()
    private var currentDocumentId: String? = null

    /** Drops all candidates when the active document changes. */
    suspend fun reset() {
        mutex.withLock {
            currentDocumentId = null
            byUrl.clear()
            publish()
        }
    }

    /** Records a browser observation, confirming it when it identifies supported media. */
    suspend fun observe(observation: com.hyperdm.core.media.MediaObservation) {
        val sourceType = classify(observation.contentType) ?: return
        if (observation.statusCode !in 200..299) return

        val doc = observation.documentId
        // Ignore late observations from a previous document.
        if (doc != null && currentDocumentId != null && doc != currentDocumentId) return

        mutex.withLock {
            if (doc != null && currentDocumentId == null) currentDocumentId = doc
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

    private fun publish() {
        val ranked = CandidateRanker.rank(byUrl.values.toList())
        _candidates.value = ranked
        _confirmedCount.value = ranked.count { it.confirmed && it.availability == Availability.AVAILABLE }
    }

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

    private fun idFor(url: String): String = "c" + Integer.toHexString(url.hashCode())

    companion object {
        /** A fresh catalog instance for tests. */
        fun empty(): MediaCatalog = MediaCatalog()
    }
}