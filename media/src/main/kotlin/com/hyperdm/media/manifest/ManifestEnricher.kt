package com.hyperdm.media.manifest

import com.hyperdm.core.network.RequestContext
import com.hyperdm.media.Availability
import com.hyperdm.media.MediaCandidate
import com.hyperdm.media.MediaTrack
import com.hyperdm.media.MediaVariant
import com.hyperdm.media.SourceType
import com.hyperdm.media.dash.DashQualityContext
import com.hyperdm.media.dash.DashSourcePolicy
import com.hyperdm.media.hls.HlsQualityContext
import com.hyperdm.media.hls.HlsSourcePolicy

/**
 * Enriches an observed HLS/DASH [MediaCandidate] with the rendition and track catalog the
 * download sheet needs.
 *
 * This is the production bridge between browser observations ([MediaCandidate]) and
 * [ManifestResolver]. For each manifest candidate it:
 *  - maps the candidate to a [ManifestSource] with a same-origin policy (the playlist may only
 *    reference origins it already came from) and the default quality context;
 *  - resolves the manifest through the shared resolver, reusing the original authorized
 *    [RequestContext] (headers, cookies, referrer, tab/document attribution) and only replacing
 *    its `url` with the candidate's URL when they differ;
 *  - normalizes the outcome into an [EnrichedManifest].
 *
 * The enricher never mutates the candidate or the catalog, never owns a second HTTP client or
 * credential policy, and never logs a URL. [EnrichedManifest.status] is the resolver's redacted
 * display text: it can contain a host label and a fixed reason, never a full URL, query, header,
 * cookie, or key material. Rendition URIs stay inside the resolver's transfer plan.
 */
class ManifestEnricher(private val resolver: ManifestResolver) {

    /**
     * Resolves [candidate] with [context] and returns its enrichment, or null when the candidate
     * is not an HLS/DASH manifest (or has no URL).
     *
     * A resolution that is understood but not downloadable (live, DRM, encrypted, multi-period),
     * or that failed (HTTP error, oversized body, wrong content type, malformed manifest), still
     * returns an [EnrichedManifest]: its [EnrichedManifest.availability] reports the mapped state
     * and its [EnrichedManifest.status] carries the fixed, redacted reason text. Only a candidate
     * that is not a manifest at all yields null.
     */
    suspend fun enrich(candidate: MediaCandidate, context: RequestContext, catalog: com.hyperdm.media.MediaCatalog? = null): EnrichedManifest? {
        if (candidate.url.isBlank()) return null
        val source = manifestSourceFor(candidate) ?: return null
        val request = if (context.url == candidate.url) context else context.copy(url = candidate.url)
        return mapResolution(source, resolver.resolve(source, request)).also { enriched ->
            catalog?.applyEnrichment(candidate.id, enriched)
        }
    }

    /** The manifest family of [candidate], or null when it is not HLS/DASH. */
    private fun manifestSourceFor(candidate: MediaCandidate): ManifestSource? =
        when (candidate.sourceType) {
            SourceType.HLS -> ManifestSource.Hls(
                url = candidate.url,
                policy = HlsSourcePolicy.anyHttp(),
                quality = HlsQualityContext(),
            )

            SourceType.DASH -> ManifestSource.Dash(
                url = candidate.url,
                policy = DashSourcePolicy.anyHttp(),
                quality = DashQualityContext(),
            )

            SourceType.DIRECT, SourceType.UNKNOWN -> null
        }

    /**
     * Pure normalization of a resolver outcome. Variants and tracks reuse the catalog's models;
     * [MediaVariant.url] / [MediaTrack.url] identify the manifest the rendition belongs to, never
     * a segment or rendition URI. [EnrichedManifest.status] is always the resolver's redacted
     * display text.
     */
    internal fun mapResolution(
        source: ManifestSource,
        resolution: ManifestResolution,
    ): EnrichedManifest = when (resolution) {
        is ManifestResolution.Ready -> {
            val variants = resolution.variants.map { it.toMediaVariant(source.url) }
            val selectedIndex = resolution.selectedVariant
                ?.let { selected -> resolution.variants.indexOf(selected) }
                ?: -1
            EnrichedManifest(
                variants = variants,
                tracks = resolution.tracks.map { it.toMediaTrack(source.url) },
                selectedVariant = variants.getOrNull(selectedIndex),
                availability = Availability.AVAILABLE,
                status = resolution.displayText,
                durationMs = resolution.plan.durationMs(),
                estimatedSizeBytes = resolution.plan.estimatedBytes(),
                segmentCount = resolution.plan.segmentCount.takeIf { it > 0 },
                firstSegmentFileName = resolution.plan.firstSegmentFileName(),
            )
        }

        is ManifestResolution.Unsupported -> EnrichedManifest(
            availability = when (resolution.reason) {
                ManifestUnsupportedReason.LIVE -> Availability.LIVE
                ManifestUnsupportedReason.DRM,
                ManifestUnsupportedReason.ENCRYPTION,
                -> Availability.DRM

                ManifestUnsupportedReason.MULTI_PERIOD,
                ManifestUnsupportedReason.UNSUPPORTED_CODECS,
                ManifestUnsupportedReason.NO_SEGMENT_INFO,
                -> Availability.UNSUPPORTED
            },
            status = resolution.displayText,
        )

        is ManifestResolution.Failed -> EnrichedManifest(
            availability = Availability.UNSUPPORTED,
            status = resolution.displayText,
        )
    }

    private fun ManifestVariant.toMediaVariant(manifestUrl: String): MediaVariant =
        MediaVariant(
            url = manifestUrl,
            resolution = resolutionLabel,
            codecs = codecs,
            bandwidth = bandwidth
                .takeIf { it > 0 }
                ?.coerceAtMost(Int.MAX_VALUE.toLong())
                ?.toInt(),
            width = width,
            height = height,
        )

    private fun ManifestTrack.toMediaTrack(manifestUrl: String): MediaTrack =
        MediaTrack(
            url = manifestUrl,
            kind = kind.name,
            label = label,
            language = language,
        )
}

/**
 * The normalized result of enriching one manifest candidate.
 *
 * [variants] are the selectable renditions (the selected one is also in [selectedVariant]),
 * [tracks] are associated audio/subtitle tracks, [availability] is the catalog's download state,
 * and [status] is a short, redacted explanation safe for the download sheet.
 */
data class EnrichedManifest(
    val variants: List<MediaVariant> = emptyList(),
    val tracks: List<MediaTrack> = emptyList(),
    val selectedVariant: MediaVariant? = null,
    val availability: Availability,
    val status: String = "",
    /** Total VOD duration from the resolved plan, when the manifest declared it. */
    val durationMs: Long? = null,
    /** Ballpark transfer size (~ duration x bandwidth / 8) from the resolved plan. */
    val estimatedSizeBytes: Long? = null,
    /** Total segment/part count from the resolved manifest plan (e.g. 1888). */
    val segmentCount: Int? = null,
    /** Safe filename of the first media segment (e.g. segment0.mp4), when declared. */
    val firstSegmentFileName: String? = null,
)

private fun ManifestPlan.durationMs(): Long? = when (this) {
    is ManifestPlan.Hls -> plan.totalDurationMs.takeIf { it > 0L }
    is ManifestPlan.Dash -> plan.totalDurationMs.takeIf { it > 0L }
}

private fun ManifestPlan.estimatedBytes(): Long? = when (this) {
    is ManifestPlan.Hls -> plan.estimatedBytes?.takeIf { it > 0L }
    is ManifestPlan.Dash -> plan.estimatedBytes?.takeIf { it > 0L }
}

private fun ManifestPlan.firstSegmentFileName(): String? {
    val rawUri = when (this) {
        is ManifestPlan.Hls -> plan.segments.firstOrNull()?.uri
        is ManifestPlan.Dash -> plan.segments.firstOrNull()?.uri
    } ?: return null
    val path = runCatching { java.net.URI(rawUri).rawPath ?: java.net.URI(rawUri).path }.getOrNull() ?: return null
    val last = path.substringAfterLast('/')
    return last.takeIf { name ->
        name.length in 1..48 && SAFE_SEGMENT_NAME_REGEX.matches(name)
    }
}

private val SAFE_SEGMENT_NAME_REGEX = Regex("^[A-Za-z0-9._-]+\\.(?:mp4|ts|m4s|m4v|m4a|aac|webm|mkv)$", RegexOption.IGNORE_CASE)
