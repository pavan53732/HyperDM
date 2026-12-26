package com.hyperdm.downloads.transfer

import com.google.common.truth.Truth.assertThat
import com.hyperdm.core.network.HttpClient
import com.hyperdm.downloads.DirectTransfer
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.TransferResult
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/**
 * End-to-end resume negotiation against canned OkHttp responses. No network is used: an
 * application interceptor serves scripted responses and records the requests the transfer
 * actually issued.
 */
class DirectTransferHttpTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val url = "https://cdn.example/videos/main.mp4"
    private val etag = "\"v1\""
    private val lastModified = "Sun, 06 Nov 1994 08:49:37 GMT"
    private val fullBody = "abcdefghijklmnopqrst".toByteArray()
    private val partialBytes = "0123456789".toByteArray()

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

    private fun key() = MessageDigest.getInstance("SHA-256")
        .digest(url.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun writePartial(file: File) {
        file.writeBytes(partialBytes)
        file.parentFile.mkdirs()
        File(file.path + ".etag").writeText("${key()}\n$etag")
    }

    private fun cannedClient(
        handler: (Request) -> Response,
        onRequest: (Request) -> Unit = {},
    ): HttpClient {
        val ok = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            onRequest(request)
            handler(request)
        }.build()
        return HttpClient(ok)
    }

    private fun response(
        request: Request,
        code: Int,
        body: ByteArray,
        headers: Map<String, String> = emptyMap(),
    ): Response {
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Status")
            .header("Content-Length", body.size.toString())
        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder.body(body.toResponseBody("video/mp4".toMediaType())).build()
    }

    @Test
    fun `resume continues from byte offset with a strong etag`() = runTest {
        val dir = tmp.newFolder()
        val file = File(dir, "job1.part")
        writePartial(file)
        val requests = mutableListOf<Request>()
        val http = cannedClient({ req ->
            if (req.header("Range") != null) {
                response(
                    req,
                    206,
                    "ABCDEFGHIJ".toByteArray(),
                    mapOf("Content-Range" to "bytes 10-19/20", "ETag" to etag, "Content-Type" to "video/mp4"),
                )
            } else {
                response(req, 200, fullBody, mapOf("ETag" to etag, "Content-Type" to "video/mp4"))
            }
        }) { requests += it }

        val result = DirectTransfer(http).run(job(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat((result as TransferResult.Completed).totalBytes).isEqualTo(20L)
        assertThat(file.readBytes()).isEqualTo(partialBytes + "ABCDEFGHIJ".toByteArray())
        val ranged = requests.first { it.header("Range") != null }
        assertThat(ranged.header("Range")).isEqualTo("bytes=10-")
        assertThat(ranged.header("If-Range")).isEqualTo(etag)
        assertThat(requests.size).isEqualTo(1) // no full fallback
    }

    @Test
    fun `malformed content-range falls back to a full request`() = runTest {
        val dir = tmp.newFolder()
        val file = File(dir, "job1.part")
        writePartial(file)
        val requests = mutableListOf<Request>()
        val http = cannedClient({ req ->
            if (req.header("Range") != null) {
                response(req, 206, "ABCDEFGHIJ".toByteArray(), mapOf("Content-Range" to "bytes 10-19/garbage", "ETag" to etag))
            } else {
                response(req, 200, fullBody, mapOf("ETag" to "\"v2\"", "Content-Type" to "video/mp4"))
            }
        }) { requests += it }

        val result = DirectTransfer(http).run(job(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(file.readBytes()).isEqualTo(fullBody) // rewritten from zero
        assertThat(requests.count { it.header("Range") != null }).isEqualTo(1)
        assertThat(requests.count { it.header("Range") == null }).isEqualTo(1)
    }

    @Test
    fun `416 falls back to a full request`() = runTest {
        val dir = tmp.newFolder()
        val file = File(dir, "job1.part")
        writePartial(file)
        val requests = mutableListOf<Request>()
        val http = cannedClient({ req ->
            if (req.header("Range") != null) {
                response(req, 416, ByteArray(0))
            } else {
                response(req, 200, fullBody, mapOf("ETag" to etag, "Content-Type" to "video/mp4"))
            }
        }) { requests += it }

        val result = DirectTransfer(http).run(job(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(file.readBytes()).isEqualTo(fullBody)
        assertThat(requests.count { it.header("Range") != null }).isEqualTo(1)
    }

    @Test
    fun `mismatched etag (server ignores if-range) rewrites from zero`() = runTest {
        val dir = tmp.newFolder()
        val file = File(dir, "job1.part")
        writePartial(file)
        val requests = mutableListOf<Request>()
        val http = cannedClient({ req ->
            if (req.header("Range") != null) {
                response(req, 200, fullBody, mapOf("ETag" to "\"v2\"", "Content-Type" to "video/mp4"))
            } else {
                response(req, 200, fullBody, mapOf("ETag" to "\"v2\"", "Content-Type" to "video/mp4"))
            }
        }) { requests += it }

        val result = DirectTransfer(http).run(job(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(file.readBytes()).isEqualTo(fullBody)
        // The saved validator is refreshed with the new strong etag.
        val saved = File(file.path + ".etag").readText()
        assertThat(saved).isEqualTo("${key()}\n\"v2\"")
    }

    @Test
    fun `last-modified can serve as the resume validator`() = runTest {
        val dir = tmp.newFolder()
        val file = File(dir, "job1.part")
        file.writeBytes(partialBytes)
        File(file.path + ".etag").writeText("${key()}\nlast-modified:$lastModified")
        val requests = mutableListOf<Request>()
        val http = cannedClient({ req ->
            if (req.header("Range") != null) {
                response(
                    req,
                    206,
                    "ABCDEFGHIJ".toByteArray(),
                    mapOf("Content-Range" to "bytes 10-19/20", "Last-Modified" to lastModified, "Content-Type" to "video/mp4"),
                )
            } else {
                response(req, 200, fullBody, mapOf("Last-Modified" to lastModified, "Content-Type" to "video/mp4"))
            }
        }) { requests += it }

        val result = DirectTransfer(http).run(job(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(file.readBytes()).isEqualTo(partialBytes + "ABCDEFGHIJ".toByteArray())
        assertThat(requests.single().header("If-Range")).isEqualTo(lastModified)
    }

    @Test
    fun `403 surfaces action required, never retryable`() = runTest {
        val dir = tmp.newFolder()
        val file = File(dir, "job1.part")
        val http = cannedClient({ req -> response(req, 403, ByteArray(0)) })

        val result = DirectTransfer(http).run(job(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.ActionRequired::class.java)
    }

    @Test
    fun `503 with retry-after is transient and carries the server delay`() = runTest {
        val dir = tmp.newFolder()
        val file = File(dir, "job1.part")
        val http = cannedClient({ req -> response(req, 503, ByteArray(0), mapOf("Retry-After" to "7")) })

        val result = DirectTransfer(http).run(job(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Failed::class.java)
        val failed = result as TransferResult.Failed
        assertThat(failed.retryable).isTrue()
        assertThat(failed.retryAfterMs).isEqualTo(7_000L)
        assertThat(failed.reason).contains("503")
    }

    @Test
    fun `404 is permanent`() = runTest {
        val dir = tmp.newFolder()
        val file = File(dir, "job1.part")
        val http = cannedClient({ req -> response(req, 404, ByteArray(0)) })

        val result = DirectTransfer(http).run(job(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Failed::class.java)
        assertThat((result as TransferResult.Failed).retryable).isFalse()
    }

    @Test
    fun `gzip full response is decoded and reports an unknown total`() = runTest {
        val dir = tmp.newFolder()
        val file = File(dir, "job1.part")
        val compressed = gzip(fullBody)
        val progress = mutableListOf<Pair<Long, Long>>()
        val http = cannedClient({ req ->
            response(req, 200, compressed, mapOf("Content-Encoding" to "gzip", "Content-Type" to "video/mp4"))
        })

        val result = DirectTransfer(http).run(job(), file) { done, total -> progress += done to total }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(file.readBytes()).isEqualTo(fullBody)
        assertThat(progress).isNotEmpty()
        assertThat(progress.all { it.second == -1L }).isTrue()
        assertThat(progress.last().first).isEqualTo(fullBody.size.toLong())
    }

    @Test
    fun `zlib deflate full response is decoded`() = runTest {
        val dir = tmp.newFolder()
        val file = File(dir, "job1.part")
        val progress = mutableListOf<Pair<Long, Long>>()
        val http = cannedClient({ req ->
            response(req, 200, deflate(fullBody, nowrap = false), mapOf("Content-Encoding" to "deflate", "Content-Type" to "video/mp4"))
        })

        val result = DirectTransfer(http).run(job(), file) { done, total -> progress += done to total }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(file.readBytes()).isEqualTo(fullBody)
        assertThat(progress.all { it.second == -1L }).isTrue()
    }

    @Test
    fun `raw deflate full response is decoded`() = runTest {
        val dir = tmp.newFolder()
        val file = File(dir, "job1.part")
        val http = cannedClient({ req ->
            response(req, 200, deflate(fullBody, nowrap = true), mapOf("Content-Encoding" to "deflate", "Content-Type" to "video/mp4"))
        })

        val result = DirectTransfer(http).run(job(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(file.readBytes()).isEqualTo(fullBody)
    }

    @Test
    fun `compressed 206 is not resumed and falls back to the full response`() = runTest {
        val dir = tmp.newFolder()
        val file = File(dir, "job1.part")
        writePartial(file)
        val requests = mutableListOf<Request>()
        val http = cannedClient({ req ->
            if (req.header("Range") != null) {
                response(
                    req,
                    206,
                    gzip("ABCDEFGHIJ".toByteArray()),
                    mapOf(
                        "Content-Range" to "bytes 10-19/20",
                        "ETag" to etag,
                        "Content-Encoding" to "gzip",
                        "Content-Type" to "video/mp4",
                    ),
                )
            } else {
                response(req, 200, fullBody, mapOf("ETag" to etag, "Content-Type" to "video/mp4"))
            }
        }) { requests += it }

        val result = DirectTransfer(http).run(job(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        // The ranged bytes were discarded and the body rewritten from zero.
        assertThat(file.readBytes()).isEqualTo(fullBody)
        assertThat(requests.count { it.header("Range") != null }).isEqualTo(1)
        assertThat(requests.count { it.header("Range") == null }).isEqualTo(1)
    }

    @Test
    fun `unsupported content encoding is rejected with the supported media message`() = runTest {
        val dir = tmp.newFolder()
        val file = File(dir, "job1.part")
        val http = cannedClient({ req ->
            response(req, 200, fullBody, mapOf("Content-Encoding" to "br", "Content-Type" to "video/mp4"))
        })

        val result = DirectTransfer(http).run(job(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Failed::class.java)
        assertThat((result as TransferResult.Failed).reason)
            .isEqualTo("The server did not return a supported media file")
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    private fun deflate(bytes: ByteArray, nowrap: Boolean): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(out, java.util.zip.Deflater(java.util.zip.Deflater.DEFAULT_COMPRESSION, nowrap)).use {
            it.write(bytes)
        }
        return out.toByteArray()
    }

    @Test
    fun `no validators means no checkpoint is written`() = runTest {
        val dir = tmp.newFolder()
        val file = File(dir, "job1.part")
        val http = cannedClient({ req -> response(req, 200, fullBody, mapOf("Content-Type" to "video/mp4")) })

        val result = DirectTransfer(http).run(job(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(File(file.path + ".etag").exists()).isFalse()
    }
}
