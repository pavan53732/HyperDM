package com.hyperdm.downloads.sheet

/**
 * One quality choice for a video. [url] is the transfer source; only [label] (a redacted
 * resolution/format/bitrate value, never a URL) is ever rendered.
 */
data class QualityOption(
    val id: String,
    val label: String,
    val resolution: String? = null,
    val codecs: String? = null,
    val bandwidth: Int? = null,
    /** Pixel dimensions from the manifest declaration, when available (e.g. 3840 x 2160). */
    val width: Int? = null,
    val height: Int? = null,
    val url: String,
    val contentType: String? = null,
    val sourceType: SheetSourceType,
    val sessionRequirement: SheetSessionRequirement,
    val availability: SheetAvailability,
    /** Ballpark size for this rendition (~ duration × bandwidth / 8), when derivable. */
    val estimatedSizeBytes: Long? = null,
    /** Number of segments/parts in this rendition's manifest (e.g. 1888). */
    val segmentCount: Int? = null,
    /** Safe filename of the first segment (e.g. segment0.mp4), when available. */
    val firstSegmentFileName: String? = null,
)

data class VideoGroup(
    val id: String,
    val displayName: String?,
    val hostLabel: String,
    val isMain: Boolean,
    val sourceType: SheetSourceType,
    val durationMs: Long?,
    val contentLength: Long?,
    val availability: SheetAvailability,
    val sessionRequirement: SheetSessionRequirement,
    val qualities: List<QualityOption>,
    val tracks: List<SheetTrack>,
    val candidateIds: List<String>,
    val tabId: String?,
    val documentId: String?,
    /** Ballpark transfer size (~ duration x bandwidth / 8) when no exact length is known. */
    val estimatedSizeBytes: Long? = null,
    /** Page title captured for this group when the user enabled webpage-title display (2.6.27). */
    val pageTitle: String? = null,
    /** Extra redacted labels used by captured-list search (never URLs). */
    val searchLabels: List<String> = emptyList(),
    /** Meaningful redacted technical label (e.g. "1080p · HLS · 5.0 Mbps"), never a URL or host. */
    val technicalMetadata: String? = null,
    /** Number of segments/parts in a resolved manifest (e.g. 1888). */
    val segmentCount: Int? = null,
    /** Safe filename of the first segment (e.g. segment0.mp4), when available. */
    val firstSegmentFileName: String? = null,
) {
    val displaySizeBytes: Long? get() = contentLength ?: estimatedSizeBytes
    val isEstimatedSize: Boolean get() = contentLength == null && estimatedSizeBytes != null
}

data class DownloadSheetState(
    val videos: List<VideoGroup> = emptyList(),
    val possibleLinks: List<VideoGroup> = emptyList(),
    val confirmedVideoCount: Int = 0,
    val selectedQualities: Map<String, String> = emptyMap(),
    /**
     * Why the page produced more responses than the rows below. Counts only; it never carries a
     * URL. [SheetTally.EMPTY] when the caller does not track it, in which case the header shows
     * no explanation line at all.
     */
    val tally: SheetTally = SheetTally.EMPTY,
) {
    companion object { val EMPTY = DownloadSheetState() }
}
