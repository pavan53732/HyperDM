package com.hyperdm.app.downloads

import com.hyperdm.downloads.sheet.SheetAvailability
import com.hyperdm.downloads.sheet.SheetCandidate
import com.hyperdm.downloads.sheet.SheetSessionRequirement
import com.hyperdm.downloads.sheet.SheetSourceType
import com.hyperdm.downloads.sheet.SheetTrack
import com.hyperdm.downloads.sheet.SheetVariant
import com.hyperdm.downloads.sheet.SheetTally
import com.hyperdm.media.Availability
import com.hyperdm.media.MediaCandidate
import com.hyperdm.media.MediaTally
import com.hyperdm.media.SessionRequirement
import com.hyperdm.media.SourceType

/**
 * Adapts the media catalog's candidate (discovery layer, Assignment 10) to the download sheet's
 * input contract in `:downloads`. The sheet never depends on the media module; `:app` wires them.
 */
fun MediaCandidate.toSheetCandidate(): SheetCandidate = SheetCandidate(
    id = id,
    url = url,
    sourceType = sourceType.toSheet(),
    confirmed = confirmed,
    tabId = tabId,
    documentId = documentId,
    contentType = contentType,
    contentLength = contentLength,
    durationMs = durationMs,
    displayName = displayName,
    variants = variants.map {
        SheetVariant(it.url, it.resolution, it.codecs, it.bandwidth, it.width, it.height)
    },
    tracks = tracks.map { SheetTrack(it.url, it.kind, it.label, it.language) },
    sessionRequirement = sessionRequirement.toSheet(),
    availability = availability.toSheet(),
    estimatedSizeBytes = estimatedSizeBytes ?: variants.maxOfOrNull { it.bandwidth?.toLong() ?: 0L }?.takeIf { it > 0L }
        ?.let { bandwidth -> durationMs?.takeIf { it > 0 }?.let { duration ->
            if (duration > Long.MAX_VALUE / bandwidth) null else duration * bandwidth / 8000
        } },
    pageTitle = displayName,
    segmentCount = segmentCount,
    firstSegmentFileName = firstSegmentFileName,
)

/**
 * Adapts the discovery layer's accounting to the sheet's contract.
 *
 * [downloadable] is passed in from the built state rather than taken from the catalog, so the
 * header's explanation is always measured against the same number the header itself shows. The
 * rejected counts never include a URL.
 */
fun MediaTally.toSheetTally(downloadable: Int): SheetTally = SheetTally(
    intercepted = intercepted,
    segments = segments,
    nonMedia = nonMedia,
    nonSuccess = nonSuccess,
    duplicates = duplicates,
    staleDocument = staleDocument,
    downloadable = downloadable,
)

private fun SourceType.toSheet(): SheetSourceType = when (this) {
    SourceType.DIRECT -> SheetSourceType.DIRECT
    SourceType.HLS -> SheetSourceType.HLS
    SourceType.DASH -> SheetSourceType.DASH
    SourceType.UNKNOWN -> SheetSourceType.UNKNOWN
}

private fun SessionRequirement.toSheet(): SheetSessionRequirement = when (this) {
    SessionRequirement.UNKNOWN -> SheetSessionRequirement.UNKNOWN
    SessionRequirement.REQUIRED -> SheetSessionRequirement.REQUIRED
}

private fun Availability.toSheet(): SheetAvailability = when (this) {
    Availability.AVAILABLE -> SheetAvailability.AVAILABLE
    Availability.LIVE -> SheetAvailability.LIVE
    Availability.DRM -> SheetAvailability.DRM
    Availability.UNSUPPORTED -> SheetAvailability.UNSUPPORTED
}
