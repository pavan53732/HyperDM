package com.hyperdm.app.downloads

import com.google.common.truth.Truth.assertThat
import com.hyperdm.core.network.HttpClient
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import com.hyperdm.media.output.AssemblyPlan
import com.hyperdm.media.output.AssemblyResult
import com.hyperdm.media.output.MediaAssembler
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
import java.io.IOException

/**
 * Verifies that the remux hook replays the job's authorized request onto the shared client and
 * never builds text that could carry the manifest URL or a header value outward.
 */
class RemuxSegmentsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val manifestUrl = "https://cdn.example/videos/index.m3u8"
    private val authValue = "Bearer SECRET-TOKEN-VALUE"
    private val cookieValue = "sid=COOKIE-VALUE"
    private val referrerValue = "https://site.example/watch/123"

    private val playlist = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:10
        #EXTINF:10.0,
        segment0.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    private fun job() = DownloadJob(
        id = "job-remux",
        url = manifestUrl,
        hostLabel = "cdn.example/…",
        fileName = "video.mp4",
        state = DownloadState.FINALIZING,
        totalBytes = 0L,
        downloadedBytes = 0L,
        tempPath = null,
        publishedUri = null,
        destination = null,
        errorReason = null,
        createdAt = 1L,
        updatedAt = 1L,
        headers = mapOf("Authorization" to authValue, "Cookie" to cookieValue),
        referrer = referrerValue,
    )

    /** Records the outgoing request and serves [body] with [code]. */
    private fun recordingClient(
        code: Int = 200,
        body: String = "",
        onRequest: (Request) -> Unit = {},
    ): HttpClient {
        val ok = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            onRequest(request)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("Status")
                .header("Content-Type", "application/vnd.apple.mpegurl")
                .body(body.toByteArray().toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                .build()
        }.build()
        return HttpClient(ok)
    }

    private object NoopAssembler : MediaAssembler {
        override suspend fun assemble(
            plan: AssemblyPlan,
            targetFile: String,
            onProgress: suspend (Long, Long) -> Unit,
        ): AssemblyResult = AssemblyResult.Completed(targetFile, 0L)
    }

    @Test
    fun `job headers and referrer reach the manifest probe`() = runTest {
        val target = File(tmp.newFolder(), "out.mp4").absolutePath
        val captured = mutableListOf<Request>()
        val http = recordingClient(body = playlist) { captured += it }

        remuxSegments(http, NoopAssembler, job(), target) { _, _ -> }

        val request = captured.single()
        assertThat(request.url.toString()).isEqualTo(manifestUrl)
        assertThat(request.header("Authorization")).isEqualTo(authValue)
        assertThat(request.header("Cookie")).isEqualTo(cookieValue)
        assertThat(request.header("Referer")).isEqualTo(referrerValue)
    }

    /**
     * `remuxSegments` reports failure only as a bare `null`: it wraps the probe in `runCatching`
     * and returns without building any message, so no text can leak because none is produced. These
     * assertions lock that in for both failure routes — a 500 whose body echoes the secrets, and an
     * interceptor that throws an exception carrying the URL.
     *
     * Route 2 matters most: the `IOException` thrown by the interceptor *does* carry the manifest
     * URL and a header value in its message. `runCatching` swallows it, and these assertions exist
     * to prove it is never rethrown, wrapped, or embedded into anything the caller can observe.
     */
    @Test
    fun `failures never surface the manifest url or header values`() = runTest {
        val target = File(tmp.newFolder(), "out.mp4").absolutePath
        val secrets = listOf(manifestUrl, authValue, cookieValue, referrerValue)

        // Route 1: HTTP 500 whose body deliberately echoes the sensitive values.
        val echoedBody = "$manifestUrl $authValue $cookieValue $referrerValue"
        val failingHttp = recordingClient(code = 500, body = echoedBody)
        var escapedFailure: Throwable? = null
        val returned = try {
            remuxSegments(failingHttp, NoopAssembler, job(), target) { _, _ -> }
        } catch (e: Throwable) {
            escapedFailure = e
            null
        }
        // Positive control: the body really did carry the secrets, so a leak would be detectable.
        assertThat(echoedBody).contains(manifestUrl)
        assertThat(returned).isNull()
        assertNoSecretIn(returned, escapedFailure, secrets, "500 body path")

        // Route 2: the transport throws an IOException whose message carries the URL and a token.
        val thrownMessage = "failed $manifestUrl $authValue"
        val throwingHttp = HttpClient(
            OkHttpClient.Builder().addInterceptor { chain ->
                throw IOException("failed ${chain.request().url} $authValue")
            }.build(),
        )
        val escaped = runCatching {
            remuxSegments(throwingHttp, NoopAssembler, job(), target) { _, _ -> }
        }
        assertThat(escaped.isSuccess).isTrue()
        // The interceptor's own message is secret-bearing; the function must not forward it.
        assertThat(thrownMessage).contains(manifestUrl)
        assertThat(escaped.exceptionOrNull()).isNull()
        assertNoSecretIn(escaped.getOrNull(), escaped.exceptionOrNull(), secrets, "thrown IOException path")
    }

    /**
     * Scans every string the function could have produced — a returned message or a propagated
     * exception, message and `toString()` — and fails if any carries a secret. Normally both inputs
     * are null because `remuxSegments` returns bare `null`; that emptiness is asserted explicitly
     * rather than left implied, and the sweep still holds if a message is ever added.
     */
    private fun assertNoSecretIn(
        returned: String?,
        escaped: Throwable?,
        secrets: List<String>,
        path: String,
    ) {
        val scan = buildString {
            append(returned ?: "")
            escaped?.let { append(it.message ?: "").append(it.toString()) }
        }
        if (returned == null && escaped == null) {
            com.google.common.truth.Truth.assertWithMessage("$path produced no text at all").that(scan).isEmpty()
        }
        secrets.forEach { secret ->
            com.google.common.truth.Truth.assertWithMessage("$path leaked a secret").that(scan.contains(secret)).isFalse()
        }
    }
}
