package com.hyperdm.downloads.transfer

import com.google.common.truth.Truth.assertThat
import com.hyperdm.core.network.HttpClient
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Range-capability signals the queue's wiring decision relies on. */
class HttpSegmentFetcherTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val url = "https://cdn.example/videos/main.mp4"

    private fun job() = DownloadJob(
        id = "job1",
        url = url,
        hostLabel = "cdn.example/…",
        fileName = "main.mp4",
        state = DownloadState.QUEUED,
        totalBytes = 20L,
        downloadedBytes = 0L,
        tempPath = null,
        publishedUri = null,
        destination = null,
        errorReason = null,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private fun client(handler: (Request) -> Response): HttpClient =
        HttpClient(OkHttpClient.Builder().addInterceptor { chain -> handler(chain.request()) }.build())

    private fun response(
        request: Request,
        code: Int,
        body: ByteArray,
        headers: Map<String, String> = emptyMap(),
        contentType: String = "video/mp4",
    ): Response {
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("Status")
            .header("Content-Length", body.size.toString())
        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder.body(body.toResponseBody(contentType.toMediaType())).build()
    }

    @Test
    fun `200 for a ranged request reports range unsupported`() = runTest {
        val http = client { req -> response(req, 200, ByteArray(20)) }
        val target = File(tmp.newFolder(), "seg")

        val outcome = HttpSegmentFetcher(http, job())
            .fetch(SegmentRequest(url, byteRangeOffset = 0, byteRangeLength = 10), target)

        assertThat(outcome.success).isFalse()
        assertThat(outcome.rangeUnsupported).isTrue()
        assertThat(target.length()).isEqualTo(0L)
    }

    @Test
    fun `416 reports range not satisfiable`() = runTest {
        val http = client { req -> response(req, 416, ByteArray(0)) }

        val outcome = HttpSegmentFetcher(http, job())
            .fetch(SegmentRequest(url, byteRangeOffset = 10, byteRangeLength = 10), File(tmp.newFolder(), "seg"))

        assertThat(outcome.success).isFalse()
        assertThat(outcome.rangeNotSatisfiable).isTrue()
    }

    @Test
    fun `206 matching the requested range writes the segment`() = runTest {
        val http = client { req ->
            response(
                req,
                206,
                "ABCDEFGHIJ".toByteArray(),
                mapOf("Content-Range" to "bytes 10-19/20"),
            )
        }
        val target = File(tmp.newFolder(), "seg")

        val outcome = HttpSegmentFetcher(http, job())
            .fetch(SegmentRequest(url, byteRangeOffset = 10, byteRangeLength = 10), target)

        assertThat(outcome.success).isTrue()
        assertThat(outcome.bytesTransferred).isEqualTo(10L)
        assertThat(target.readText()).isEqualTo("ABCDEFGHIJ")
    }

    @Test
    fun `206 starting at a different offset is rejected`() = runTest {
        val http = client { req ->
            response(
                req,
                206,
                "ABCDEFGHIJ".toByteArray(),
                mapOf("Content-Range" to "bytes 0-9/20"),
            )
        }

        val outcome = HttpSegmentFetcher(http, job())
            .fetch(SegmentRequest(url, byteRangeOffset = 10, byteRangeLength = 10), File(tmp.newFolder(), "seg"))

        assertThat(outcome.success).isFalse()
    }

    @Test
    fun `ranged response must match declared and requested lengths`() = runTest {
        val tooWide = HttpSegmentFetcher(
            client { req -> response(req, 206, ByteArray(995), mapOf("Content-Range" to "bytes 5-999/1000")) },
            job(),
        ).fetch(SegmentRequest(url, byteRangeOffset = 5, byteRangeLength = 15), File(tmp.newFolder(), "part"))

        val oversized = HttpSegmentFetcher(
            client { req -> response(req, 206, ByteArray(16), mapOf("Content-Range" to "bytes 5-19/1000")) },
            job(),
        ).fetch(SegmentRequest(url, byteRangeOffset = 5, byteRangeLength = 15), File(tmp.newFolder(), "part"))

        assertThat(tooWide.success).isFalse()
        assertThat(tooWide.bytesTransferred).isEqualTo(0L)
        assertThat(oversized.success).isFalse()
    }

    @Test
    fun `a gzip encoded full response is rejected without writing bytes`() = runTest {
        // A segment is stored verbatim, so compressed bytes would corrupt the output.
        val http = client { req ->
            response(req, 200, ByteArray(20), mapOf("Content-Encoding" to "gzip"))
        }
        val target = File(tmp.newFolder(), "seg")

        val outcome = HttpSegmentFetcher(http, job()).fetch(SegmentRequest(url), target)

        assertThat(outcome.success).isFalse()
        assertThat(outcome.failureClass).isEqualTo(FailureClass.PERMANENT)
        assertThat(outcome.rangeUnsupported).isFalse()
        assertThat(target.length()).isEqualTo(0L)
    }

    @Test
    fun `a gzip encoded ranged response is rejected without writing bytes`() = runTest {
        val http = client { req ->
            response(
                req,
                206,
                ByteArray(10),
                mapOf("Content-Encoding" to "gzip", "Content-Range" to "bytes 10-19/20"),
            )
        }
        val target = File(tmp.newFolder(), "seg")

        val outcome = HttpSegmentFetcher(http, job())
            .fetch(SegmentRequest(url, byteRangeOffset = 10, byteRangeLength = 10), target)

        assertThat(outcome.success).isFalse()
        assertThat(outcome.failureClass).isEqualTo(FailureClass.PERMANENT)
        assertThat(target.length()).isEqualTo(0L)
    }

    @Test
    fun `an html response is rejected without writing bytes`() = runTest {
        // A login or error page must never be appended to the partial file as media.
        val http = client { req ->
            response(
                req,
                200,
                "<html><body>Sign in</body></html>".toByteArray(),
                contentType = "text/html; charset=utf-8",
            )
        }
        val target = File(tmp.newFolder(), "seg")

        val outcome = HttpSegmentFetcher(http, job()).fetch(SegmentRequest(url), target)

        assertThat(outcome.success).isFalse()
        assertThat(outcome.failureClass).isEqualTo(FailureClass.PERMANENT)
        assertThat(target.length()).isEqualTo(0L)
    }

    @Test
    fun `an identity encoded media response is still written`() = runTest {
        // The safety check must not reject ordinary media payloads.
        val http = client { req ->
            response(req, 200, "ABCD".toByteArray(), mapOf("Content-Encoding" to "identity"))
        }
        val target = File(tmp.newFolder(), "seg")

        val outcome = HttpSegmentFetcher(http, job()).fetch(SegmentRequest(url), target)

        assertThat(outcome.success).isTrue()
        assertThat(outcome.bytesTransferred).isEqualTo(4L)
        assertThat(target.readText()).isEqualTo("ABCD")
    }

}
