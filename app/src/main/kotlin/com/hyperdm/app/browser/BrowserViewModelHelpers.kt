package com.hyperdm.app.browser

import com.hyperdm.app.downloads.DownloadDestinationStore
import com.hyperdm.app.features.downloadeditor.DownloadEditorOrigin
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.sheet.DownloadSheetModel
import com.hyperdm.downloads.sheet.QualityOption
import com.hyperdm.downloads.sheet.SheetAvailability
import com.hyperdm.downloads.sheet.VideoGroup
import com.hyperdm.media.Availability
import com.hyperdm.media.detection.DetectionPreferencesProvider
import com.hyperdm.media.detection.SnifferSkipRules
import java.util.UUID

/** Bounded "Fix Cloudflare issue" state surfaced to the browser overflow menu (2.1.24). */
data class CloudflareFixState(
    val waiting: Boolean = false,
    val secondsRemaining: Int = 0,
    val giveUp: Boolean = false,
    val notDetected: Boolean = false,
)

/** One-shot editor request from a browser or capture surface; never logged with its URL. */
data class BrowserEditorRequest(
    val url: String,
    val origin: DownloadEditorOrigin,
    val tabId: String? = null,
    val documentId: String? = null,
)

/** Maps a media availability onto the download sheet's availability vocabulary. */
internal fun Availability.toSheetAvailability(): SheetAvailability =
    when (this) {
        Availability.AVAILABLE -> SheetAvailability.AVAILABLE
        Availability.LIVE -> SheetAvailability.LIVE
        Availability.DRM -> SheetAvailability.DRM
        Availability.UNSUPPORTED -> SheetAvailability.UNSUPPORTED
    }

/** Applies the user's sniffer skip rules to one observed response. */
internal fun snifferShouldSkip(
    prefs: DetectionPreferencesProvider,
    url: String,
    contentType: String?,
): Boolean = SnifferSkipRules(prefs.current()).shouldSkip(url, contentType)

/**
 * Builds the durable job for one sheet quality.
 *
 * [referrer] is the only request context that can be carried: cookies and headers are not
 * readable from GeckoView.
 */
internal fun buildDownloadJob(
    group: VideoGroup,
    quality: QualityOption,
    state: DownloadState,
    sheetModel: DownloadSheetModel,
    destinationStore: DownloadDestinationStore,
    referrer: String?,
): DownloadJob {
    val now = System.currentTimeMillis()
    return DownloadJob(
        id = UUID.randomUUID().toString(),
        url = quality.url,
        hostLabel = group.hostLabel,
        fileName = sheetModel.fileNameFor(group, quality),
        state = state,
        totalBytes = group.contentLength ?: 0L,
        downloadedBytes = 0L,
        tempPath = null,
        publishedUri = null,
        // Snapshot the chosen destination so a later change never moves an in-flight job.
        destination = destinationStore.current(),
        errorReason = null,
        createdAt = now,
        updatedAt = now,
        tabId = group.tabId,
        documentId = group.documentId,
        // Cookies and request headers are not readable from GeckoView, so the only
        // safe request context we can carry is the page URL as Referer. The Room
        // adapter redacts headers/referrer when persisting, so it never reaches disk.
        referrer = referrer,
        subtitles = group.tracks.filter { track ->
            val kind = track.kind.lowercase()
            kind.contains("subtitle") || kind.contains("caption") ||
                track.url.substringAfterLast('.').substringBefore('?').lowercase() in setOf("srt", "vtt", "ass")
        }.map { track ->
            com.hyperdm.downloads.SubtitleSource(
                url = track.url,
                fileName = track.label?.takeIf { it.isNotBlank() }
                    ?: track.url.substringAfterLast('/').substringBefore('?').ifBlank { "subtitle.vtt" },
                language = track.language,
            )
        },
    )
}
