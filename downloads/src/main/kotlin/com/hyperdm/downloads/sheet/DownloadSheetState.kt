package com.hyperdm.downloads.sheet

/**
 * One quality choice for a video. [url] is the transfer source; only [label] (a redacted
 * `host/…` value) is ever rendered. Full URLs are resolved only for the transfer or an
 * explicit reveal/copy user action.
 */
data class QualityOption(
    val id: String,
    val label: String,
    val resolution: String? = null,
    val codecs: String? = null,
    val bandwidth: Int? = null,
    val url: String,
    val contentType: String? = null,
    val sourceType: SheetSourceType,
    val sessionRequirement: SheetSessionRequirement,
    val availability: SheetAvailability,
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
)

/** Immutable view of the native download sheet. */
data class DownloadSheetState(
    val videos: List<VideoGroup> = emptyList(),
    val possibleLinks: List<VideoGroup> = emptyList(),
    val confirmedVideoCount: Int = 0,
    val selectedQualities: Map<String, String> = emptyMap(),
) {
    companion object {
        val EMPTY: DownloadSheetState = DownloadSheetState()
    }
}
