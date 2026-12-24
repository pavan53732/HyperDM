package com.hyperdm.media.manifest

import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.media.Availability
import com.hyperdm.media.MediaCandidate
import com.hyperdm.media.SourceType
import com.hyperdm.media.dash.DashTestFixtures
import com.hyperdm.media.hls.HlsTestFixtures
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestEnricherTest {

    private val hlsUrl = HlsTestFixtures.MASTER_URL
    private val hlsMediaUrl = "https://cdn.example.com/hls/video-1080.m3u8"
    private val dashUrl = DashTestFixtures.MPD_URL
    private val pageUrl = "https://cdn.example.com/page"

    private val context = RequestContext(
        url = pageUrl,
        headers = mapOf("Authorization" to "Bearer credential"),
        cookies = mapOf("session" to "cookie-value"),
        referrer = "https://cdn.example.com/referrer",
        tabId = "tab-1",
        documentId = "doc-1",
    )

    // ------------------------------------------------------------------ fakes

    private class RequestRecord(val context: RequestContext, val maxBytes: Long)

    private class FakeFetcher(
        private val responses: Map<String, HttpClient.ProbeResult>,
    ) : ManifestFetcher {
        val requests = mutableListOf<RequestRecord>()

        override suspend fun fetch(context: RequestContext, maxBytes: Long): HttpClient.ProbeResult {
            requests += RequestRecord(context, maxBytes)
            return responses[context.url] ?: throw AssertionError("unexpected fetch")
        }
    }

    private fun probe(
        code: Int = 200,
        contentType: String? = null,
        body: String? = null,
        bytes: ByteArray? = body?.toByteArray(Charsets.UTF_8),
        contentLength: Long? = bytes?.size?.toLong(),
    ): HttpClient.ProbeResult = HttpClient.ProbeResult(
        code = code,
        contentType = contentType,
        contentLength = contentLength,
        contentDisposition = null,
        finalUrl = "",
        headers = emptyMap(),
        bytes = bytes,
    )

    private fun candidate(
        sourceType: SourceType,
        url: String,
    ): MediaCandidate = MediaCandidate(
        id = "c1",
        url = url,
        hostLabel = "cdn.example.com/…",
        sourceType = sourceType,
        confirmed = true,
        tabId = "tab-1",
        documentId = "doc-1",
        contentType = null,
        contentLength = null,
        durationMs = null,
        displayName = null,
    )

    private fun hlsFetcher(master: HttpClient.ProbeResult, media: HttpClient.ProbeResult) =
        FakeFetcher(mapOf(hlsUrl to master, hlsMediaUrl to media))

    // ------------------------------------------------------------------ ready

    @Test
    fun `ready HLS maps variants, tracks and the selected rendition`() = runBlocking {
        val fetcher = hlsFetcher(
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MASTER),
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MEDIA_VOD),
        )

        val enriched = requireNotNull(
            ManifestEnricher(ManifestResolver(fetcher))
                .enrich(candidate(SourceType.HLS, hlsUrl), context),
        )

        assertEquals(Availability.AVAILABLE, enriched.availability)
        assertEquals(listOf("360p", "720p", "1080p"), enriched.variants.map { it.resolution })
        assertEquals("1080p", enriched.selectedVariant?.resolution)
        assertEquals(3_200_000, enriched.variants.last().bandwidth)
        assertEquals("avc1.4d401f,mp4a.40.2", enriched.variants[1].codecs)
        assertTrue(enriched.tracks.any { it.kind == "AUDIO" && it.language == "en" })
        assertTrue(enriched.tracks.any { it.kind == "SUBTITLES" })
        assertTrue(enriched.status.startsWith("Ready to download"))
        assertRedacted(enriched.status, hlsUrl)
    }

    @Test
    fun `ready DASH maps representations and the selected one`() = runBlocking {
        val fetcher = FakeFetcher(
            mapOf(dashUrl to probe(contentType = DASH_CONTENT_TYPE, body = DashTestFixtures.MPD_SEGMENT_LIST)),
        )

        val enriched = requireNotNull(
            ManifestEnricher(ManifestResolver(fetcher))
                .enrich(candidate(SourceType.DASH, dashUrl), context),
        )

        assertEquals(Availability.AVAILABLE, enriched.availability)
        assertEquals(listOf("720p", "360p"), enriched.variants.map { it.resolution })
        assertEquals("720p", enriched.selectedVariant?.resolution)
        assertEquals(1_500_000, enriched.variants.first().bandwidth)
        assertTrue(enriched.status.startsWith("Ready to download"))
        assertRedacted(enriched.status, dashUrl)
    }

    @Test
    fun `enriching ready VOD promotes the catalog and includes duration`() = runBlocking {
        val catalog = com.hyperdm.media.MediaCatalog()
        val observed = com.hyperdm.core.media.MediaObservation(
            url = hlsUrl, contentType = HLS_CONTENT_TYPE, statusCode = 200,
            tabId = "tab-1", documentId = "doc-1", contentLength = 256L,
            contentDisposition = null, resourceType = null,
        )
        catalog.observe(observed)
        val enriched = ManifestEnricher(ManifestResolver(hlsFetcher(
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MASTER),
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MEDIA_VOD),
        ))).enrich(catalog.candidates.value.single(), context, catalog)

        val promoted = catalog.candidates.value.single()
        // Exact sum of the fixture's fractional EXTINF durations.
        assertEquals(24_024L, enriched?.durationMs)
        assertTrue(promoted.confirmed)
        assertEquals(Availability.AVAILABLE, promoted.availability)
        assertEquals(24_024L, promoted.durationMs)
        assertEquals(3, promoted.variants.size)
        assertEquals(1, catalog.confirmedCount.value)
    }

    @Test
    fun `enriching live does not promote it to available`() = runBlocking {
        val catalog = com.hyperdm.media.MediaCatalog()
        catalog.observe(com.hyperdm.core.media.MediaObservation(
            url = hlsUrl, contentType = HLS_CONTENT_TYPE, statusCode = 200,
            tabId = "tab-1", documentId = "doc-1", contentLength = 256L,
            contentDisposition = null, resourceType = null,
        ))
        val fetcher = FakeFetcher(mapOf(hlsUrl to probe(
            contentType = HLS_CONTENT_TYPE,
            body = HlsTestFixtures.MEDIA_LIVE,
        )))
        ManifestEnricher(ManifestResolver(fetcher))
            .enrich(catalog.candidates.value.single(), context, catalog)
        assertEquals(Availability.LIVE, catalog.candidates.value.single().availability)
        assertEquals(0, catalog.confirmedCount.value)
    }

    @Test
    fun `enriching DRM does not promote it to available`() = runBlocking {
        val catalog = com.hyperdm.media.MediaCatalog()
        catalog.observe(com.hyperdm.core.media.MediaObservation(
            url = hlsUrl, contentType = HLS_CONTENT_TYPE, statusCode = 200,
            tabId = "tab-1", documentId = "doc-1", contentLength = 256L,
            contentDisposition = null, resourceType = null,
        ))
        ManifestEnricher(ManifestResolver(FakeFetcher(mapOf(hlsUrl to probe(body = "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"https://redacted.invalid/key\")\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nmedia-v1.ts\n#EXT-X-ENDLIST")))))
            .enrich(catalog.candidates.value.single(), context, catalog)
        assertEquals(Availability.DRM, catalog.candidates.value.single().availability)
        assertEquals(0, catalog.confirmedCount.value)
    }

    // ------------------------------------------------------------------ unavailable

    @Test
    fun `live HLS is reported as live with a redacted status`() = runBlocking {
        val fetcher = hlsFetcher(
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MASTER),
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MEDIA_LIVE),
        )

        val enriched = requireNotNull(
            ManifestEnricher(ManifestResolver(fetcher))
                .enrich(candidate(SourceType.HLS, hlsUrl), context),
        )

        assertEquals(Availability.LIVE, enriched.availability)
        assertTrue(enriched.variants.isEmpty())
        assertTrue(enriched.status.contains("Live or ongoing"))
        assertRedacted(enriched.status, hlsUrl)
    }

    @Test
    fun `DRM HLS is reported as DRM`() = runBlocking {
        val fetcher = hlsFetcher(
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MASTER),
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MEDIA_DRM),
        )

        val enriched = requireNotNull(
            ManifestEnricher(ManifestResolver(fetcher))
                .enrich(candidate(SourceType.HLS, hlsUrl), context),
        )

        assertEquals(Availability.DRM, enriched.availability)
        assertTrue(enriched.status.contains("DRM"))
    }

    @Test
    fun `HTTP 404 is unsupported and keeps the fixed reason text`() = runBlocking {
        val fetcher = FakeFetcher(mapOf(hlsUrl to probe(code = 404)))

        val enriched = requireNotNull(
            ManifestEnricher(ManifestResolver(fetcher))
                .enrich(candidate(SourceType.HLS, hlsUrl), context),
        )

        assertEquals(Availability.UNSUPPORTED, enriched.availability)
        assertTrue(enriched.status.contains("Stream not found"))
        assertTrue(enriched.status.contains("HTTP 404"))
        assertRedacted(enriched.status, hlsUrl)
    }

    @Test
    fun `oversized manifest is unsupported with the size reason`() = runBlocking {
        val fetcher = FakeFetcher(
            mapOf(
                hlsUrl to probe(
                    contentType = HLS_CONTENT_TYPE,
                    body = HlsTestFixtures.MASTER,
                    contentLength = ManifestResolver.MAX_MANIFEST_BYTES + 1,
                ),
            ),
        )

        val enriched = requireNotNull(
            ManifestEnricher(ManifestResolver(fetcher))
                .enrich(candidate(SourceType.HLS, hlsUrl), context),
        )

        assertEquals(Availability.UNSUPPORTED, enriched.availability)
        assertTrue(enriched.status.contains("too large"))
        assertRedacted(enriched.status, hlsUrl)
    }

    @Test
    fun `wrong content type is unsupported with the format reason`() = runBlocking {
        val fetcher = FakeFetcher(
            mapOf(hlsUrl to probe(contentType = DASH_CONTENT_TYPE, body = HlsTestFixtures.MASTER)),
        )

        val enriched = requireNotNull(
            ManifestEnricher(ManifestResolver(fetcher))
                .enrich(candidate(SourceType.HLS, hlsUrl), context),
        )

        assertEquals(Availability.UNSUPPORTED, enriched.availability)
        assertTrue(enriched.status.contains("Unexpected response format"))
        assertRedacted(enriched.status, hlsUrl)
    }

    // ------------------------------------------------------------------ redaction

    @Test
    fun `status never contains the signed URL, query or credential`() = runBlocking {
        val signedUrl = "https://cdn.example.com/hls/master.m3u8?token=SECRET&expires=123"
        val fetcher = FakeFetcher(mapOf(signedUrl to probe(code = 403)))

        val enriched = requireNotNull(
            ManifestEnricher(ManifestResolver(fetcher))
                .enrich(candidate(SourceType.HLS, signedUrl), context),
        )

        assertEquals(Availability.UNSUPPORTED, enriched.availability)
        assertTrue(enriched.status.contains("Sign in required"))
        assertRedacted(enriched.status, signedUrl)
        assertTrue(enriched.status.startsWith("cdn.example.com/…"))
    }

    // ------------------------------------------------------------------ boundaries

    @Test
    fun `non-manifest candidates are ignored without a fetch`() = runBlocking {
        val fetcher = FakeFetcher(emptyMap())
        val enricher = ManifestEnricher(ManifestResolver(fetcher))

        assertNull(enricher.enrich(candidate(SourceType.DIRECT, "https://cdn.example.com/video.mp4"), context))
        assertNull(enricher.enrich(candidate(SourceType.UNKNOWN, "https://cdn.example.com/blob"), context))
        assertNull(enricher.enrich(candidate(SourceType.HLS, "  "), context))
        assertTrue(fetcher.requests.isEmpty())
    }

    @Test
    fun `the authorized context is preserved and only the url is scoped to the candidate`() = runBlocking {
        val fetcher = hlsFetcher(
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MASTER),
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MEDIA_VOD),
        )

        ManifestEnricher(ManifestResolver(fetcher))
            .enrich(candidate(SourceType.HLS, hlsUrl), context)

        val first = fetcher.requests.first().context
        assertEquals(hlsUrl, first.url)
        assertEquals(context.headers, first.headers)
        assertEquals(context.cookies, first.cookies)
        assertEquals(context.referrer, first.referrer)
        assertEquals(context.tabId, first.tabId)
        assertEquals(context.documentId, first.documentId)
        assertEquals(ManifestResolver.MAX_MANIFEST_BYTES, fetcher.requests.first().maxBytes)
    }

    @Test
    fun `the candidate is not mutated`() = runBlocking {
        val fetcher = hlsFetcher(
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MASTER),
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MEDIA_VOD),
        )
        val original = candidate(SourceType.HLS, hlsUrl)

        ManifestEnricher(ManifestResolver(fetcher)).enrich(original, context)

        assertTrue(original.variants.isEmpty())
        assertTrue(original.tracks.isEmpty())
        assertEquals(Availability.AVAILABLE, original.availability)
    }

    private fun assertRedacted(text: String, sourceUrl: String) {
        assertFalse(text.contains(sourceUrl))
        assertFalse(text.contains("https://"))
        assertFalse(text.contains("token"))
        assertFalse(text.contains("SECRET"))
        assertFalse(text.contains("?"))
    }

    private companion object {
        const val HLS_CONTENT_TYPE = "application/vnd.apple.mpegurl"
        const val DASH_CONTENT_TYPE = "application/dash+xml"
    }
}
