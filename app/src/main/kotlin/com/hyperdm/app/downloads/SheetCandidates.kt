package com.hyperdm.app.downloads

import com.hyperdm.downloads.sheet.SheetAvailability
import com.hyperdm.downloads.sheet.SheetCandidate
import com.hyperdm.downloads.sheet.SheetSessionRequirement
import com.hyperdm.downloads.sheet.SheetSourceType
import com.hyperdm.downloads.sheet.SheetTrack
import com.hyperdm.downloads.sheet.SheetVariant
import com.hyperdm.media.Availability
import com.hyperdm.media.MediaCandidate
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
    variants = variants.map { SheetVariant(it.url, it.resolution, it.codecs, it.bandwidth) },
    tracks = tracks.map { SheetTrack(it.url, it.kind, it.label, it.language) },
    sessionRequirement = sessionRequirement.toSheet(),
    availability = availability.toSheet(),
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
