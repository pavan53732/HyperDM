package com.hyperdm.downloads.sheet

/** The kind of source a candidate was observed from. Mirrors the discovery layer's enum. */
enum class SheetSourceType { DIRECT, HLS, DASH, UNKNOWN }

/** What the browser knows about the session needed to fetch the source. */
enum class SheetSessionRequirement { UNKNOWN, REQUIRED }

/** Whether the candidate can be downloaded in the first release. */
enum class SheetAvailability { AVAILABLE, LIVE, DRM, UNSUPPORTED }

/** One alternative rendition of a video. [url] is internal transfer/source data, never rendered. */
data class SheetVariant(
    val url: String,
    val resolution: String? = null,
    val codecs: String? = null,
    val bandwidth: Int? = null,
    /** Pixel dimensions from the manifest declaration, when available. */
    val width: Int? = null,
    val height: Int? = null,
)

/** An associated track (subtitle/audio) that can be linked to the video. */
data class SheetTrack(
    val url: String,
    val kind: String,
    val label: String? = null,
    val language: String? = null,
)

/**
 * Minimal input contract the native download sheet consumes from the discovery layer.
 *
 * The discovery layer (media catalog, Assignment 10) is still evolving, so the sheet defines its
 * own narrow surface: a flat list of normalized candidates, one per observed video source, with
 * quality variants and tracks attached. `:app` adapts the catalog's output to this contract; the
 * sheet never reads browser or media internals and never renders a raw URL.
 */
data class SheetCandidate(
    val id: String,
    val url: String,
    val sourceType: SheetSourceType,
    val confirmed: Boolean,
    val tabId: String?,
    val documentId: String?,
    val contentType: String?,
    val contentLength: Long?,
    val durationMs: Long?,
    val displayName: String?,
    val variants: List<SheetVariant> = emptyList(),
    val tracks: List<SheetTrack> = emptyList(),
    val sessionRequirement: SheetSessionRequirement = SheetSessionRequirement.UNKNOWN,
    val availability: SheetAvailability = SheetAvailability.AVAILABLE,
    /** Ballpark size for manifests (~ duration x bandwidth / 8), never an exact byte count. */
    val estimatedSizeBytes: Long? = null,
    /** Webpage title associated with this response (optional; used by page-title label toggle). */
    val pageTitle: String? = null,
    /** Number of segments/parts in a resolved manifest (e.g. 1888). */
    val segmentCount: Int? = null,
    /** Safe filename of the first segment (e.g. segment0.mp4), when available. */
    val firstSegmentFileName: String? = null,
)
