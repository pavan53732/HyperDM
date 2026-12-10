package com.hyperdm.media.discovery

import com.hyperdm.core.media.MediaObservation
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.media.Availability
import com.hyperdm.media.MediaCandidate
import com.hyperdm.media.MediaCatalog
import com.hyperdm.media.SessionRequirement
import com.hyperdm.media.SourceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bounded probe behaviour against canned OkHttp responses (no network): eligibility, content
 * validation, failure handling, duplicate suppression, and document boundaries.
 */
class MediaProberTest {

    private val store = DiscoveryStore.empty()
    private val catalog = MediaCatalog.empty()
    private val requests: MutableList<Request> =
        Collections.synchronizedList(mutableListOf<Request>())

    private val mp4Bytes: ByteArray =
        byteArrayOf(0, 0, 0, 0x18) + "ftypisom".toByteArray() + ByteArray(8)
    private val htmlBytes = "<html><body>not media</body></html>".toByteArray()
    private val hlsBytes = "#EXTM3U\n#EXT-X-VERSION:3\n".toByteArray()

    private fun http(handler: (Request) -> Response): HttpClient {
        val ok = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            handler(request)
        }.build()
        return HttpClient(ok)
    }

    private fun prober(handler: (Request) -> Response): MediaProber =
        MediaProber({ catalog }, store, http(handler))

    private fun response(
        request: Request,
        code: Int = 200,
        body: ByteArray = ByteArray(0),
        contentType: String? = null,
    ): Response {
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Status")
            .header("Content-Length", body.size.toString())
        if (contentType != null) builder.header("Content-Type", contentType)
        return builder.body(body.toResponseBody(contentType?.toMediaTypeOrNull())).build()
    }

    private fun candidate(
        url: String,
        documentId: String = "d1",
        confirmed: Boolean = false,
        sessionRequirement: SessionRequirement = SessionRequirement.UNKNOWN,
    ) = MediaCandidate(
        id = "c-$url",
        url = url,
        hostLabel = "cdn.example/…",
        sourceType = SourceType.DIRECT,
        confirmed = confirmed,
        tabId = "t1",
        documentId = documentId,
        contentType = null,
        contentLength = null,
        durationMs = null,
        displayName = null,
        sessionRequirement = sessionRequirement,
        availability = Availability.AVAILABLE,
    )

    private fun context(url: String, documentId: String = "d1") = RequestContext(
        url = url,
        tabId = "t1",
        documentId = documentId,
    )

    private fun seedPossible(url: String, documentId: String = "d1") {
        store.beginDocument("t1", documentId)
        store.submitDeclarations(
            documentId,
            listOf(DeclaredMedia(url, DeclarationKind.VIDEO_ELEMENT)),
        )
    }

    private fun mediaObservation(url: String, contentType: String = "video/mp4") = MediaObservation(
        url = url,
        contentType = contentType,
        statusCode = 200,
        tabId = "t1",
        documentId = "d1",
        contentLength = null,
        contentDisposition = null,
        resourceType = null,
    )

    @Test
    fun `eligible direct candidate is probed once and confirmed`() = runTest {
        val url = "https://cdn.example/video.mp4"
        seedPossible(url)
        val prober = prober { req -> response(req, body = mp4Bytes, contentType = "video/mp4") }

        prober.consider(candidate(url), context(url))

        assertEquals(1, requests.size)
        assertEquals(url, requests.single().url.toString())
        assertEquals(ProbeStatus.SUPPORTED, store.probeStatus(url))
        assertEquals(listOf(url), store.confirmedCandidates().map { it.key })
        val catalogCandidate = catalog.candidates.value.single()
        assertTrue(catalogCandidate.confirmed)
        assertEquals(Availability.AVAILABLE, catalogCandidate.availability)
    }

    @Test
    fun `signature alone validates when the content type is generic`() = runTest {
        val url = "https://cdn.example/opaque"
        seedPossible(url)
        val prober = prober {
            response(it, body = mp4Bytes, contentType = "application/octet-stream")
        }

        prober.consider(candidate(url), context(url))

        assertEquals(ProbeStatus.SUPPORTED, store.probeStatus(url))
        assertEquals(Confidence.CONFIRMED, store.snapshot().single().confidence)
    }

    @Test
    fun `signed query is not probed`() = runTest {
        val url = "https://cdn.example/video.mp4?token=secret"
        seedPossible(url)
        val prober = prober { req -> response(req, body = mp4Bytes, contentType = "video/mp4") }

        prober.consider(candidate(url), context(url))

        assertTrue(requests.isEmpty())
        assertNull(store.probeStatus(url))
        assertEquals(Confidence.POSSIBLE, store.snapshot().single().confidence)
    }

    @Test
    fun `session-required candidate is not probed`() = runTest {
        val url = "https://cdn.example/video.mp4"
        seedPossible(url)
        val prober = prober { req -> response(req, body = mp4Bytes, contentType = "video/mp4") }

        prober.consider(
            candidate(url, sessionRequirement = SessionRequirement.REQUIRED),
            context(url),
        )

        assertTrue(requests.isEmpty())
        assertNull(store.probeStatus(url))
    }

    @Test
    fun `wrong content type leaves the candidate possible`() = runTest {
        val url = "https://cdn.example/video.mp4"
        seedPossible(url)
        val prober = prober { req -> response(req, body = htmlBytes, contentType = "text/html") }

        prober.consider(candidate(url), context(url))

        assertEquals(ProbeStatus.UNSUPPORTED, store.probeStatus(url))
        assertEquals(Confidence.POSSIBLE, store.snapshot().single().confidence)
        assertTrue(store.confirmedCandidates().isEmpty())
    }

    @Test
    fun `non-2xx probe is terminal but keeps the candidate`() = runTest {
        val url = "https://cdn.example/video.mp4"
        seedPossible(url)
        val prober = prober { req -> response(req, code = 404, body = htmlBytes) }

        prober.consider(candidate(url), context(url))

        assertEquals(ProbeStatus.FAILED, store.probeStatus(url))
        assertEquals(Confidence.POSSIBLE, store.snapshot().single().confidence)
    }

    @Test
    fun `network failure keeps the candidate possible`() = runTest {
        val url = "https://cdn.example/video.mp4"
        seedPossible(url)
        val prober = prober { throw IOException("connection reset") }

        prober.consider(candidate(url), context(url))

        assertEquals(ProbeStatus.FAILED, store.probeStatus(url))
        assertEquals(Confidence.POSSIBLE, store.snapshot().single().confidence)
    }

    @Test
    fun `failed probe never demotes a confirmed candidate`() = runTest {
        val url = "https://cdn.example/video.mp4"
        seedPossible(url)
        store.observe(mediaObservation(url)) // browser-confirmed
        assertEquals(Confidence.CONFIRMED, store.snapshot().single().confidence)

        val prober = prober { req -> response(req, body = htmlBytes, contentType = "text/html") }
        prober.consider(candidate(url), context(url))

        assertEquals(ProbeStatus.UNSUPPORTED, store.probeStatus(url))
        assertEquals(Confidence.CONFIRMED, store.snapshot().single().confidence)
    }

    @Test
    fun `an already confirmed candidate is not probed`() = runTest {
        val url = "https://cdn.example/video.mp4"
        seedPossible(url)
        val prober = prober { req -> response(req, body = mp4Bytes, contentType = "video/mp4") }

        prober.consider(candidate(url, confirmed = true), context(url))

        assertTrue(requests.isEmpty())
        assertTrue(store.probeRecords().isEmpty())
    }

    @Test
    fun `duplicate consider calls issue one probe for a terminal result`() = runTest {
        val url = "https://cdn.example/video.mp4"
        seedPossible(url)
        val prober = prober { req -> response(req, body = mp4Bytes, contentType = "video/mp4") }

        prober.consider(candidate(url), context(url))
        prober.consider(candidate(url), context(url))

        assertEquals(1, requests.size)
    }

    @Test
    fun `manifest probe stays possible until eligibility`() = runTest {
        val url = "https://cdn.example/live.m3u8"
        seedPossible(url)
        val prober = prober {
            response(it, body = hlsBytes, contentType = "application/vnd.apple.mpegurl")
        }

        prober.consider(candidate(url), context(url))

        assertEquals(ProbeStatus.SUPPORTED_MANIFEST, store.probeStatus(url))
        assertEquals(Confidence.POSSIBLE, store.snapshot().single().confidence)
    }

    @Test
    fun `document change discards old probe results`() = runTest {
        val url = "https://cdn.example/video.mp4"
        seedPossible(url, documentId = "d1")
        val prober = prober { req -> response(req, body = mp4Bytes, contentType = "video/mp4") }

        prober.consider(candidate(url, documentId = "d1"), context(url, "d1"))
        assertEquals(1, requests.size)
        assertEquals(Confidence.CONFIRMED, store.snapshot().single().confidence)

        store.beginDocument("t1", "d2")
        assertTrue(store.probeRecords().isEmpty())
        store.submitDeclarations("d2", listOf(DeclaredMedia(url, DeclarationKind.VIDEO_ELEMENT)))

        prober.consider(candidate(url, documentId = "d2"), context(url, "d2"))

        assertEquals(2, requests.size)
        assertEquals(1, store.probeRecords().size)
        assertEquals(ProbeStatus.SUPPORTED, store.probeStatus(url))
        assertEquals(Confidence.CONFIRMED, store.snapshot().single().confidence)
    }

    @Test
    fun `at most two probes run concurrently`() = runTest {
        val urls = (1..5).map { "https://cdn.example/v$it.mp4" }
        store.beginDocument("t1", "d1")
        store.submitDeclarations(
            "d1",
            urls.map { DeclaredMedia(it, DeclarationKind.VIDEO_ELEMENT) },
        )

        val inFlight = AtomicInteger()
        val maxInFlight = AtomicInteger()
        val twoStarted = CountDownLatch(2)
        val release = CountDownLatch(1)
        val prober = prober { req ->
            val now = inFlight.incrementAndGet()
            maxInFlight.updateAndGet { maxOf(it, now) }
            twoStarted.countDown()
            release.await(5, TimeUnit.SECONDS)
            inFlight.decrementAndGet()
            response(req, body = mp4Bytes, contentType = "video/mp4")
        }

        val jobs = urls.map { url ->
            async(Dispatchers.IO) { prober.consider(candidate(url), context(url)) }
        }
        try {
            assertTrue(twoStarted.await(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
        }
        jobs.awaitAll()

        assertTrue(maxInFlight.get() <= MediaProber.MAX_CONCURRENT_PROBES)
        assertEquals(urls.size, requests.size)
    }

    @Test
    fun `stale document candidate is not probed`() = runTest {
        val url = "https://cdn.example/video.mp4"
        seedPossible(url, documentId = "d1")
        val prober = prober { req -> response(req, body = mp4Bytes, contentType = "video/mp4") }

        prober.consider(candidate(url, documentId = "d-old"), context(url, "d-old"))

        assertTrue(requests.isEmpty())
        assertNull(store.probeStatus(url))
    }
}
