package com.hyperdm.media

/** The kind of source a candidate was observed from. */
enum class SourceType { DIRECT, HLS, DASH, UNKNOWN }

/** What the browser knows about the session needed to fetch the source. */
enum class SessionRequirement { UNKNOWN, REQUIRED }

/** Whether the candidate can be downloaded in the first release. */
enum class Availability { AVAILABLE, LIVE, DRM, UNSUPPORTED }

data class MediaVariant(
    val url: String,
    val resolution: String? = null,
    val codecs: String? = null,
    val bandwidth: Int? = null,
    /** Pixel dimensions from the manifest declaration, when available (e.g. 3840 x 2160). */
    val width: Int? = null,
    val height: Int? = null,
)

data class MediaTrack(
    val url: String,
    val kind: String,
    val label: String? = null,
    val language: String? = null,
)

/**
 * A normalized, deduplicated video candidate. Only confirmed, supported candidates contribute to
 * `Download (N)` and `Video ready`; inferred candidates stay under Possible links.
 */
data class MediaCandidate(
    val id: String,
    val url: String,
    val hostLabel: String,
    val sourceType: SourceType,
    val confirmed: Boolean,
    val tabId: String?,
    val documentId: String?,
    val contentType: String?,
    val contentLength: Long?,
    val durationMs: Long?,
    val displayName: String?,
    val variants: List<MediaVariant> = emptyList(),
    val tracks: List<MediaTrack> = emptyList(),
    val sessionRequirement: SessionRequirement = SessionRequirement.UNKNOWN,
    val availability: Availability = Availability.AVAILABLE,
    /** Ballpark size for manifests, derived from duration and bandwidth; never an exact length. */
    val estimatedSizeBytes: Long? = null,
    /** Number of segments/parts declared by a resolved HLS/DASH manifest (e.g. 1888). */
    val segmentCount: Int? = null,
    /** Plain filename of the first segment (e.g. segment0.mp4) when safe, never a full URL. */
    val firstSegmentFileName: String? = null,
)