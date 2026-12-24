package com.hyperdm.media.manifest

import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.media.dash.DashTestFixtures
import com.hyperdm.media.hls.HlsQualityContext
import com.hyperdm.media.hls.HlsSourcePolicy
import com.hyperdm.media.hls.HlsTestFixtures
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ManifestResolverTest {

    private val hlsMasterUrl = HlsTestFixtures.MASTER_URL
    private val hlsMediaUrl = "https://cdn.example.com/hls/video-1080.m3u8"
    private val hlsPolicy = HlsTestFixtures.SAME_ORIGIN_POLICY
    private val dashUrl = DashTestFixtures.MPD_URL
    private val dashPolicy = DashTestFixtures.SAME_ORIGIN_POLICY

    private val context = RequestContext(
        url = hlsMasterUrl,
        headers = mapOf("Authorization" to "Bearer credential"),
        cookies = mapOf("session" to "cookie-value"),
        referrer = "https://cdn.example.com/page",
        tabId = "tab-1",
        documentId = "doc-1",
    )

    // ------------------------------------------------------------------ fakes

    private class RequestRecord(val context: RequestContext, val maxBytes: Long)

    private class FakeFetcher(
        private val responses: Map<String, HttpClient.ProbeResult>,
        private val error: Exception? = null,
    ) : ManifestFetcher {
        val requests = mutableListOf<RequestRecord>()

        override suspend fun fetch(context: RequestContext, maxBytes: Long): HttpClient.ProbeResult {
            requests += RequestRecord(context, maxBytes)
            error?.let { throw it }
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

    private fun hlsFetcher(
        master: HttpClient.ProbeResult,
        media: HttpClient.ProbeResult = probe(
            contentType = HLS_CONTENT_TYPE,
            body = HlsTestFixtures.MEDIA_VOD,
        ),
    ) = FakeFetcher(mapOf(hlsMasterUrl to master, hlsMediaUrl to media))

    // ------------------------------------------------------------------ HLS

    @Test
    fun `finite HLS master and media playlist resolve to Ready`() = runBlocking {
        val fetcher = hlsFetcher(probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MASTER))

        val result = ManifestResolver(fetcher).resolve(
            ManifestSource.Hls(hlsMasterUrl, hlsPolicy, HlsQualityContext(maxHeight = 1080)),
            context,
        )

        val ready = result as ManifestResolution.Ready
        val plan = (ready.plan as ManifestPlan.Hls).plan
        assertEquals(
            listOf(
                "https://cdn.example.com/hls/seg-0.ts",
                "https://cdn.example.com/hls/seg-1.ts",
                "https://cdn.example.com/hls/seg-2.ts",
            ),
            plan.segments.map { it.uri },
        )
        assertEquals(listOf(0, 1, 2), plan.segments.map { it.index })
        assertEquals(3, ready.variants.size)
        assertEquals("v2", ready.selectedVariant?.id)
        assertEquals("1080p", ready.selectedVariant?.resolutionLabel)
        assertTrue(ready.tracks.any { it.kind == ManifestTrackKind.AUDIO })
        assertTrue(ready.tracks.any { it.kind == ManifestTrackKind.SUBTITLES })
        assertEquals(2, fetcher.requests.size)
        assertFalse(ready.displayText.contains("cdn.example.com"))
    }

    @Test
    fun `HLS media playlist without ENDLIST is Unsupported LIVE`() = runBlocking {
        val fetcher = hlsFetcher(
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MASTER),
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MEDIA_LIVE),
        )

        val result = ManifestResolver(fetcher).resolve(ManifestSource.Hls(hlsMasterUrl, hlsPolicy), context)

        val unsupported = result as ManifestResolution.Unsupported
        assertEquals(ManifestUnsupportedReason.LIVE, unsupported.reason)
        assertTrue(unsupported.displayText.contains("Live or ongoing"))
    }

    @Test
    fun `AES-128 HLS resolves to a decryptable plan`() = runBlocking {
        // Aes128SegmentDecryptor handles METHOD=AES-128; SAMPLE-AES/DRM stay unsupported.
        val fetcher = hlsFetcher(
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MASTER),
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MEDIA_AES128),
        )

        val result = ManifestResolver(fetcher).resolve(ManifestSource.Hls(hlsMasterUrl, hlsPolicy), context)

        val ready = result as ManifestResolution.Ready
        val plan = (ready.plan as ManifestPlan.Hls).plan
        assertEquals(2, plan.segments.size)
        assertTrue(ready.displayText.startsWith("Ready to download"))
    }

    @Test
    fun `DRM HLS is Unsupported DRM`() = runBlocking {
        val fetcher = hlsFetcher(
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MASTER),
            probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MEDIA_DRM),
        )

        val result = ManifestResolver(fetcher).resolve(ManifestSource.Hls(hlsMasterUrl, hlsPolicy), context)

        assertEquals(
            ManifestUnsupportedReason.DRM,
            (result as ManifestResolution.Unsupported).reason,
        )
    }

    // ------------------------------------------------------------------ DASH

    @Test
    fun `static DASH MPD resolves to Ready`() = runBlocking {
        val fetcher = FakeFetcher(
            mapOf(dashUrl to probe(contentType = DASH_CONTENT_TYPE, body = DashTestFixtures.MPD_SEGMENT_LIST)),
        )

        val result = ManifestResolver(fetcher).resolve(
            ManifestSource.Dash(dashUrl, dashPolicy),
            context.copy(url = dashUrl),
        )

        val ready = result as ManifestResolution.Ready
        val plan = (ready.plan as ManifestPlan.Dash).plan
        assertEquals(3, plan.segments.size)
        assertEquals("https://cdn.example.com/dash/seg-0.m4s", plan.segments.first().uri)
        assertEquals(2, ready.variants.size)
        assertEquals("v720", ready.selectedVariant?.id)
        assertEquals("720p", ready.selectedVariant?.resolutionLabel)
        assertFalse(ready.displayText.contains("cdn.example.com"))
    }

    @Test
    fun `dynamic DASH MPD is Unsupported LIVE`() = runBlocking {
        val fetcher = FakeFetcher(
            mapOf(dashUrl to probe(contentType = DASH_CONTENT_TYPE, body = DashTestFixtures.MPD_DYNAMIC)),
        )

        val result = ManifestResolver(fetcher).resolve(
            ManifestSource.Dash(dashUrl, dashPolicy),
            context.copy(url = dashUrl),
        )

        assertEquals(
            ManifestUnsupportedReason.LIVE,
            (result as ManifestResolution.Unsupported).reason,
        )
    }

    // ------------------------------------------------------------------ failures

    @Test
    fun `404 manifest resolves to Failed NOT_FOUND`() = runBlocking {
        val fetcher = FakeFetcher(mapOf(hlsMasterUrl to probe(code = 404)))

        val result = ManifestResolver(fetcher).resolve(ManifestSource.Hls(hlsMasterUrl, hlsPolicy), context)

        val failed = result as ManifestResolution.Failed
        assertEquals(ManifestFailureReason.NOT_FOUND, failed.reason)
        assertEquals(404, failed.httpStatus)
        assertTrue(failed.displayText.contains("HTTP 404"))
    }

    @Test
    fun `500 manifest resolves to Failed HOST_UNAVAILABLE`() = runBlocking {
        val fetcher = FakeFetcher(mapOf(hlsMasterUrl to probe(code = 500)))

        val result = ManifestResolver(fetcher).resolve(ManifestSource.Hls(hlsMasterUrl, hlsPolicy), context)

        val failed = result as ManifestResolution.Failed
        assertEquals(ManifestFailureReason.HOST_UNAVAILABLE, failed.reason)
        assertEquals(500, failed.httpStatus)
    }

    @Test
    fun `401 manifest resolves to Failed SIGN_IN_REQUIRED`() = runBlocking {
        val fetcher = FakeFetcher(mapOf(hlsMasterUrl to probe(code = 401)))

        val result = ManifestResolver(fetcher).resolve(ManifestSource.Hls(hlsMasterUrl, hlsPolicy), context)

        assertEquals(
            ManifestFailureReason.SIGN_IN_REQUIRED,
            (result as ManifestResolution.Failed).reason,
        )
    }

    @Test
    fun `malformed manifest resolves to Failed INVALID_MANIFEST`() = runBlocking {
        val fetcher = FakeFetcher(
            mapOf(hlsMasterUrl to probe(contentType = HLS_CONTENT_TYPE, body = "this is not a playlist")),
        )

        val result = ManifestResolver(fetcher).resolve(ManifestSource.Hls(hlsMasterUrl, hlsPolicy), context)

        assertEquals(
            ManifestFailureReason.INVALID_MANIFEST,
            (result as ManifestResolution.Failed).reason,
        )
    }

    @Test
    fun `content type of the other stream kind is rejected`() = runBlocking {
        val fetcher = FakeFetcher(
            mapOf(hlsMasterUrl to probe(contentType = DASH_CONTENT_TYPE, body = HlsTestFixtures.MASTER)),
        )

        val result = ManifestResolver(fetcher).resolve(ManifestSource.Hls(hlsMasterUrl, hlsPolicy), context)

        assertEquals(
            ManifestFailureReason.CONTENT_TYPE_MISMATCH,
            (result as ManifestResolution.Failed).reason,
        )
    }

    @Test
    fun `a response over the manifest cap is rejected`() = runBlocking {
        val fetcher = FakeFetcher(
            mapOf(
                hlsMasterUrl to probe(
                    contentType = HLS_CONTENT_TYPE,
                    body = HlsTestFixtures.MASTER,
                    contentLength = ManifestResolver.MAX_MANIFEST_BYTES + 1,
                ),
            ),
        )

        val result = ManifestResolver(fetcher).resolve(ManifestSource.Hls(hlsMasterUrl, hlsPolicy), context)

        assertEquals(
            ManifestFailureReason.RESPONSE_TOO_LARGE,
            (result as ManifestResolution.Failed).reason,
        )
    }

    @Test
    fun `a transport error resolves to Failed NETWORK_ERROR without leaking the URL`() = runBlocking {
        val fetcher = FakeFetcher(
            responses = emptyMap(),
            error = IOException("connection failed for $hlsMasterUrl?token=SECRET"),
        )

        val result = ManifestResolver(fetcher).resolve(ManifestSource.Hls(hlsMasterUrl, hlsPolicy), context)

        val failed = result as ManifestResolution.Failed
        assertEquals(ManifestFailureReason.NETWORK_ERROR, failed.reason)
        assertFalse(failed.displayText.contains("https://"))
        assertFalse(failed.displayText.contains("SECRET"))
    }

    // ------------------------------------------------------------------ authorization scope

    @Test
    fun `the original RequestContext is passed through unchanged`() = runBlocking {
        val fetcher = hlsFetcher(probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MASTER))

        ManifestResolver(fetcher).resolve(ManifestSource.Hls(hlsMasterUrl, hlsPolicy), context)

        assertSame(context, fetcher.requests[0].context)
        assertEquals(ManifestResolver.MAX_MANIFEST_BYTES, fetcher.requests[0].maxBytes)

        val mediaContext = fetcher.requests[1].context
        assertEquals(hlsMediaUrl, mediaContext.url)
        assertEquals(context.headers, mediaContext.headers)
        assertEquals(context.cookies, mediaContext.cookies)
        assertEquals(context.referrer, mediaContext.referrer)
        assertEquals(context.tabId, mediaContext.tabId)
        assertEquals(context.documentId, mediaContext.documentId)
    }

    @Test
    fun `display text never contains the source URL or query`() = runBlocking {
        val signedUrl = "https://cdn.example.com/hls/master.m3u8?token=SECRET&expires=123"
        val policy = HlsSourcePolicy.sameOriginAs(signedUrl)
        val signedContext = context.copy(url = signedUrl)

        val failed = ManifestResolver(FakeFetcher(mapOf(signedUrl to probe(code = 404))))
            .resolve(ManifestSource.Hls(signedUrl, policy), signedContext)
        assertEquals(ManifestFailureReason.NOT_FOUND, (failed as ManifestResolution.Failed).reason)
        assertRedacted(failed.displayText, signedUrl)

        val live = ManifestResolver(
            FakeFetcher(
                mapOf(
                    signedUrl to probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MASTER),
                    hlsMediaUrl to probe(contentType = HLS_CONTENT_TYPE, body = HlsTestFixtures.MEDIA_LIVE),
                ),
            ),
        ).resolve(ManifestSource.Hls(signedUrl, policy), signedContext)
        assertEquals(ManifestUnsupportedReason.LIVE, (live as ManifestResolution.Unsupported).reason)
        assertRedacted(live.displayText, signedUrl)
    }

    private fun assertRedacted(text: String, sourceUrl: String) {
        assertFalse(text.contains(sourceUrl))
        assertFalse(text.contains("token"))
        assertFalse(text.contains("SECRET"))
        assertFalse(text.contains("?"))
        assertTrue(text.startsWith("cdn.example.com/…"))
    }

    private companion object {
        const val HLS_CONTENT_TYPE = "application/vnd.apple.mpegurl"
        const val DASH_CONTENT_TYPE = "application/dash+xml"
    }
}
