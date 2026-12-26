package com.hyperdm.media

import com.hyperdm.core.media.MediaObservation
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.media.hls.HlsSourcePolicy
import com.hyperdm.media.manifest.ManifestEnricher
import com.hyperdm.media.manifest.ManifestFetcher
import com.hyperdm.media.manifest.ManifestResolver
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestDetectionAndEnrichmentTest {

    @Test
    fun catalogClassifiesM3u8ServedAsPlainTextOrOctetStream() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(
            MediaObservation(
                url = "https://cdn30091.shedv455ess.com/stream2/master.m3u8?token=secret",
                contentType = "text/plain",
                statusCode = 200,
                tabId = "t1",
                documentId = "d1",
                contentLength = null,
                contentDisposition = null,
                resourceType = "xmlhttprequest",
            ),
        )
        catalog.observe(
            MediaObservation(
                url = "https://cdn30091.shedv455ess.com/stream2/alt.mpd",
                contentType = "application/octet-stream",
                statusCode = 200,
                tabId = "t1",
                documentId = "d1",
                contentLength = null,
                contentDisposition = null,
                resourceType = "xmlhttprequest",
            ),
        )
        val byUrl = catalog.candidates.value.associateBy { it.url }
        assertEquals(SourceType.HLS, byUrl["https://cdn30091.shedv455ess.com/stream2/master.m3u8?token=secret"]?.sourceType)
        assertEquals(SourceType.DASH, byUrl["https://cdn30091.shedv455ess.com/stream2/alt.mpd"]?.sourceType)
    }

    @Test
    fun anyHttpPolicyAllowsCrossHostCdnAndRejectsNonHttp() {
        val policy = HlsSourcePolicy.anyHttp()
        assertTrue(policy.isAuthorized("https://cdn30091.shedv455ess.com/stream2/index.m3u8"))
        assertTrue(policy.isAuthorized("http://edge.example.org/seg0.mp4"))
        assertFalse(policy.isAuthorized("file:///etc/passwd"))
        assertFalse(policy.isAuthorized("javascript:alert(1)"))
        assertFalse(policy.isAuthorized("data:text/plain;base64,abc"))
    }

    @Test
    fun enricherHandlesCrossHostCdnAndPopulatesSegmentCountAndFirstFileName() = runTest {
        val masterUrl = "https://embed.example.net/player/master.m3u8"
        val variantUrl = "https://cdn30091.shedv455ess.com/stream2/1080/index.m3u8"
        val masterBody = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1920x800
            $variantUrl
            #EXT-X-STREAM-INF:BANDWIDTH=1600000,RESOLUTION=1280x532
            https://cdn30091.shedv455ess.com/stream2/720/index.m3u8
        """.trimIndent()
        val mediaBody = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:5.0,
            https://cdn30091.shedv455ess.com/stream2/1080/segment0.mp4
            #EXTINF:5.0,
            https://cdn30091.shedv455ess.com/stream2/1080/segment1.mp4
            #EXT-X-ENDLIST
        """.trimIndent()

        val fetcher = ManifestFetcher { context, _ ->
            val body = if (context.url == masterUrl) masterBody else mediaBody
            HttpClient.ProbeResult(
                code = 200,
                contentType = "text/plain",
                contentLength = body.toByteArray().size.toLong(),
                contentDisposition = null,
                headers = emptyMap(),
                finalUrl = context.url,
                bytes = body.toByteArray(),
            )
        }
        val enricher = ManifestEnricher(ManifestResolver(fetcher))
        val candidate = MediaCandidate(
            id = "c1",
            url = masterUrl,
            hostLabel = "embed.example.net",
            sourceType = SourceType.HLS,
            confirmed = false,
            tabId = "t1",
            documentId = "d1",
            contentType = "text/plain",
            contentLength = null,
            durationMs = null,
            displayName = null,
        )
        val enriched = enricher.enrich(candidate, RequestContext(url = masterUrl, referrer = "https://movierulzt.com/page.html"))
        assertNotNull(enriched)
        assertEquals(Availability.AVAILABLE, enriched!!.availability)
        assertEquals(2, enriched.variants.size)
        assertEquals(2, enriched.segmentCount)
        assertEquals("segment0.mp4", enriched.firstSegmentFileName)
        assertEquals(10_000L, enriched.durationMs)
    }
}
