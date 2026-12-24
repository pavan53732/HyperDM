package com.hyperdm.downloads.sheet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave4SheetTest {
    @Test fun `numbered chunks collapse defensively below the catalog`() {
        val candidates = (1..67).map { candidate(id = it.toString(), url = "https://redacted.example/chunk-$it.ts", contentType = "video/mp2t") }
        val state = DownloadSheetModel().build(candidates)
        assertEquals(1, state.videos.size)
        assertEquals(1, state.confirmedVideoCount)
        assertEquals(1, state.videos.single().qualities.size)
    }

    @Test fun `duplicate redacted hosts are replaced by useful media metadata`() {
        val sheet = DownloadSheetModel().build(listOf(
            candidate(id = "hls-1", source = SheetSourceType.HLS, resolution = "1080p", bandwidth = 5_000_000),
            candidate(id = "mp4-1", url = "https://other.example/movie.mp4", resolution = "720p"),
            candidate(id = "unique", url = "https://other.example/second.webm", contentType = "video/webm"),
        ))
        assertTrue(sheet.videos.any { it.technicalMetadata == "1080p · HLS · 5.0 Mbps" })
        assertTrue(sheet.videos.any { it.technicalMetadata?.contains("MP4") == true })
        assertTrue(sheet.videos.all { !it.hostLabel.contains("invalid") && !it.hostLabel.contains("secret") })
    }

    @Test fun `capture filters match labels rather than private url or query material`() {
        val candidates = listOf(
            candidate(id = "large", displayName = "Nature film", durationMs = 600_000L, length = 100L),
            candidate(id = "audio", displayName = "Nature audio", contentType = "audio/mpeg"),
            candidate(id = "short", displayName = "Other", durationMs = 10_000L, length = 1000L),
        )
        val model = DownloadSheetModel()
        val filtered = model.build(candidates, CaptureListFilter(
            query = "nature", mediaType = CaptureMediaType.VIDEO, minDurationSeconds = 60, maxDurationSeconds = 900,
            minSizeMiB = 1.0 / 1048576.0, maxSizeMiB = 200.0 / 1048576.0,
        ))
        assertEquals(listOf("large"), filtered.videos.map { it.candidateIds.single() })
        assertTrue(model.build(candidates, CaptureListFilter(query = "secret", useRegex = true)).videos.isEmpty())
        assertTrue(model.build(candidates, CaptureListFilter(useRegex = true, query = "[")).videos.isEmpty())
        assertTrue(model.build(candidates, CaptureListFilter(minDurationSeconds = 10, maxDurationSeconds = 5)).videos.isEmpty())
    }

    @Test fun `estimated size and duration are retained through filters`() {
        val video = DownloadSheetModel().build(listOf(candidate(durationMs = 90_000L, bandwidth = 2_000_000))).videos.single()
        assertEquals(22_500_000L, video.displaySizeBytes)
        assertTrue(video.isEstimatedSize)
        assertEquals(90_000L, video.durationMs)
    }

    @Test fun `manifest video evidence and audio MIME guide media filters`() {
        val model = DownloadSheetModel()
        val hls = candidate(
            id = "manifest", source = SheetSourceType.HLS,
            contentType = "application/x-mpegurl", resolution = "1080p",
        )
        assertEquals(1, model.build(listOf(hls), CaptureListFilter(mediaType = CaptureMediaType.VIDEO)).videos.size)
        assertTrue(model.build(listOf(hls), CaptureListFilter(mediaType = CaptureMediaType.AUDIO)).videos.isEmpty())
        val audio = candidate(id = "audio-only", contentType = "audio/mpeg")
        assertEquals(1, model.build(listOf(audio), CaptureListFilter(mediaType = CaptureMediaType.AUDIO)).videos.size)
        assertTrue(model.build(listOf(audio), CaptureListFilter(mediaType = CaptureMediaType.VIDEO)).videos.isEmpty())
        val audioManifest = candidate(id = "audio-manifest", source = SheetSourceType.HLS, contentType = "application/x-mpegurl")
        assertTrue(model.build(listOf(audioManifest), CaptureListFilter(mediaType = CaptureMediaType.VIDEO)).videos.isEmpty())
    }

    private fun candidate(
        id: String = "c1", url: String = "https://redacted.example/media-$id.m3u8?token=secret",
        contentType: String? = "video/mp4", source: SheetSourceType = SheetSourceType.DIRECT,
        resolution: String? = null, bandwidth: Int? = null, displayName: String? = null,
        durationMs: Long? = null, length: Long? = null,
    ) = SheetCandidate(
        id = id, url = url, sourceType = source, confirmed = true, tabId = "tab", documentId = "document",
        contentType = contentType, contentLength = length, durationMs = durationMs, displayName = displayName,
        variants = if (resolution != null || bandwidth != null) listOf(
            SheetVariant("https://redacted.example/hi.m3u8", resolution, null, bandwidth),
        ) else emptyList(),
        availability = SheetAvailability.AVAILABLE,
    )
}
