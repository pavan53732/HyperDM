package com.hyperdm.core.network

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

class HttpClientHeadTest {
    @Test
    fun `probe preserves response metadata without a body`() {
        val client = HttpClient(
            OkHttpClient().newBuilder().addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Fixture")
                    .header("Content-Type", "video/mp4")
                    .header("Content-Length", "100")
                    .header("Content-Range", "bytes 0-99/25000")
                    .header("Content-Disposition", "attachment; filename=clip.mp4")
                    .body(ByteArray(100).toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }.build(),
        )

        val result = kotlinx.coroutines.runBlocking {
            client.probe(RequestContext("https://example.com/video.mp4", useProxy = false), maxBytes = 0)
        }

        assertEquals(206, result.code)
        assertEquals("video/mp4", result.contentType)
        assertEquals(100L, result.contentLength)
        assertEquals("attachment; filename=clip.mp4", result.contentDisposition)
    }
}
