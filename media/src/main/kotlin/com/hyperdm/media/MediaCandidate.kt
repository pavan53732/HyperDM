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
)