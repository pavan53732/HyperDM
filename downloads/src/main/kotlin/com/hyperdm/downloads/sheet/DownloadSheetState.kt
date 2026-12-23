package com.hyperdm.downloads.sheet

/**
 * One quality choice for a video. [url] is the transfer source; only [label] (a redacted
 * resolution/format/bitrate value, never a URL) is ever rendered. Full URLs are resolved only
 * for the transfer or an explicit reveal/copy user action.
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
)

/**
 * One video row in the sheet, main video first, then other detected videos. Qualities of the
 * same video are grouped under [qualities]; associated tracks are kept in [tracks].
 */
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
    /** Ballpark transfer size (~ duration × bandwidth / 8) when no exact length is known. */
    val estimatedSizeBytes: Long? = null,
)

/** Immutable view of the native download sheet. */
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
    companion object {
        val EMPTY: DownloadSheetState = DownloadSheetState()
    }
}
