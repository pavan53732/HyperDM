package com.hyperdm.media

import com.hyperdm.core.media.MediaObservation
import com.hyperdm.media.manifest.EnrichedManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.test.runTest

class Wave4CatalogTest {
    @Test fun `sixty seven chunks never become confirmed ready rows`() = runTest {
        val catalog = MediaCatalog()
        repeat(67) { index ->
            catalog.observe(observation("https://cdn.example/media/chunk-$index.ts", "video/mp2t", 225_000L))
            catalog.observe(observation("https://cdn.example/media/segment-$index.m4s", "video/mp4", 225_000L))
        }
        assertTrue(catalog.candidates.value.isEmpty())
        catalog.observeDeclared(observation("https://cdn.example/media/segment-1.ts", null, null, status = 0))
        assertTrue(catalog.candidates.value.isEmpty())
    }

    @Test fun `verified HLS VOD is available confirmed and exposes variants and duration`() = runTest {
        val catalog = MediaCatalog()
        catalog.observe(observation("https://cdn.example/main.m3u8?token=private", "application/vnd.apple.mpegurl", 321L))
        val result = catalog.applyEnrichment(catalog.candidates.value.single().id, EnrichedManifest(
            availability = Availability.AVAILABLE,
            variants = listOf(MediaVariant("https://cdn.example/hi.m3u8?token=private", "1080p", "avc1", 8_000_000)),
            tracks = emptyList(),
            durationMs = 120_000L,
        ))
        assertTrue(result)
        val video = catalog.candidates.value.single()
        assertTrue(video.confirmed)
        assertEquals(Availability.AVAILABLE, video.availability)
        assertEquals(120_000L, video.durationMs)
        assertEquals("1080p", video.variants.single().resolution)
        assertEquals(321L, video.contentLength)
    }

    @Test fun `live and DRM are explicit but never promote to AVAILABLE`() = runTest {
        listOf(Availability.LIVE, Availability.DRM, Availability.UNSUPPORTED).forEach { state ->
            val catalog = MediaCatalog()
            catalog.observe(observation("https://cdn.example/main.mpd", "application/dash+xml", null))
            assertTrue(catalog.applyEnrichment(catalog.candidates.value.single().id, EnrichedManifest(variants = emptyList(), tracks = emptyList(), selectedVariant = null, availability = state)))
            val video = catalog.candidates.value.single()
            assertEquals(state, video.availability)
            assertFalse(video.confirmed)
        }
    }

    @Test fun `sniffer skips extensions and content types while retaining real media`() = runTest {
        val catalog = MediaCatalog(initialSkip = MediaSnifferSkip(setOf("mp4"), setOf("video/webm")))
        catalog.observe(observation("https://cdn.example/movie.mp4?signed=yes", "video/mp4", 2000L))
        catalog.observe(observation("https://cdn.example/movie.webm", "video/webm", 2000L))
        catalog.observe(observation("https://cdn.example/live.m3u8?token=private", "application/vnd.apple.mpegurl", 2000L))
        assertEquals("application/vnd.apple.mpegurl", catalog.candidates.value.single().contentType)
    }

    @Test fun `registry skip settings apply to existing and future catalogs`() = runTest {
        val existingCatalog = MediaCatalogRegistry()
        existingCatalog.catalogFor("existing")
        existingCatalog.configureSkip(MediaSnifferSkip(setOf("mp4")))
        val observation = observation("https://cdn.example/movie.mp4", "video/mp4", 2000L)
        existingCatalog.observe(observation)
        assertTrue(existingCatalog.catalogFor("existing").candidates.value.isEmpty())
        existingCatalog.observe(observation.copy(tabId = "future"))
        assertTrue(existingCatalog.catalogFor("future").candidates.value.isEmpty())
    }

    private fun observation(url: String, type: String?, size: Long?, status: Int = 200) = MediaObservation(
        url = url, contentType = type, statusCode = status, tabId = "tab", documentId = "document", contentLength = size,
        contentDisposition = null, resourceType = null,
    )
}
