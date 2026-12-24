package com.hyperdm.browser.observation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResponseMetadataTest {
    @Test fun `a 206 total belongs to the object rather than the delivered chunk`() {
        assertEquals(
            40_000_000L,
            ResponseMetadata.contentLength(206, 225_000L, "bytes 0-224999/40000000"),
        )
        assertEquals(225_000L, ResponseMetadata.contentLength(200, 225_000L, null))
        assertNull(ResponseMetadata.contentLength(206, 225_000L, "bytes 0-224999/*"))
        assertNull(ResponseMetadata.contentLength(206, null, "bytes */40"))
        assertNull(ResponseMetadata.contentLength(200, null, "bytes 0-9/40"))
    }

    @Test fun `flood segments and configured media are not offered as direct videos`() {
        assert(!ResponseMetadata.isDownloadableVideo("https://cdn.example/v/segment-00001.ts", "video/mp2t"))
        assert(!ResponseMetadata.isDownloadableVideo("https://cdn.example/v/chunk_0001.m4s?token=secret", "video/mp4"))
        assert(!ResponseMetadata.isDownloadableVideo("https://cdn.example/v/1.mp4", "video/iso.segment"))
        assert(ResponseMetadata.isDownloadableVideo("https://cdn.example/v/seg-000123.mp4", "video/mp4"))
        assert(ResponseMetadata.isDownloadableVideo("https://cdn.example/v/part1.mp4", "video/mp4"))
        assert(ResponseMetadata.isDownloadableVideo("https://cdn.example/segment-1.m3u8", "application/x-mpegurl"))
        assert(ResponseMetadata.isDownloadableVideo("https://cdn.example/v/full.mp4?token=secret", "video/mp4"))
        assert(ResponseMetadata.isDownloadableVideo("https://cdn.example/player/video.m3u8", "application/vnd.apple.mpegurl"))
        assert(!ResponseMetadata.isDownloadableVideo("https://cdn.example/v/full.mp4", "video/mp4", setOf("mp4")))
    }
}
