package com.hyperdm.core.network

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * The single shared HTTP client. All probes, manifest fetches, and transfers go through this client
 * so redirect handling and credential scope are enforced in one place. [RequestContext] credentials
 * are resolved per destination and never forwarded to an unrelated host.
 */
class HttpClient(
    client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
) {

    private data class HeaderScope(val origin: HttpUrl, val names: Set<String>)

    private val proxyClient = client.newBuilder().credentialScope().build()
    private val directClient = client.newBuilder().proxy(java.net.Proxy.NO_PROXY).credentialScope().build()

    private fun OkHttpClient.Builder.credentialScope(): OkHttpClient.Builder = addNetworkInterceptor { chain ->
        val request = chain.request()
        val scope = request.tag(HeaderScope::class.java)
        if (scope == null || request.url.sameOrigin(scope.origin)) {
            chain.proceed(request)
        } else {
            val safeRequest = request.newBuilder()
            scope.names.forEach(safeRequest::removeHeader)
            chain.proceed(safeRequest.build())
        }
    }

    private fun clientFor(ctx: RequestContext): OkHttpClient = if (ctx.useProxy) proxyClient else directClient

    data class ProbeResult(
        val code: Int,
        val contentType: String?,
        val contentLength: Long?,
        val contentDisposition: String?,
        val finalUrl: String,
        val headers: Map<String, String>,
        val bytes: ByteArray?,
    )

    /** Performs a bounded read and returns metadata plus at most [maxBytes] of the body. */
    suspend fun probe(ctx: RequestContext, maxBytes: Long = DEFAULT_PROBE_BYTES): ProbeResult =
        withContext(Dispatchers.IO) {
            val request = buildRequest(ctx)
            clientFor(ctx).newCall(request).execute().use { response -> mapToProbeResult(response, maxBytes) }
        }

    /**
     * Executes a POST with a JSON body through the same scoped redirect/credential policy as
     * [probe]. Used by the AI ranking connection test; scoped headers (including Authorization)
     * are stripped on cross-origin redirects by the network interceptor.
     */
    suspend fun postJson(ctx: RequestContext, body: String, maxBytes: Long = DEFAULT_PROBE_BYTES): ProbeResult =
        withContext(Dispatchers.IO) {
            val request = buildRequest(ctx).newBuilder()
                .header("Content-Type", "application/json")
                .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            clientFor(ctx).newCall(request).execute().use { response -> mapToProbeResult(response, maxBytes) }
        }

    private fun mapToProbeResult(response: Response, maxBytes: Long): ProbeResult {
        val body = response.body
        val bytes = body?.let { readLimited(it.byteStream(), maxBytes) }
        return ProbeResult(
            code = response.code,
            contentType = response.header("Content-Type"),
            contentLength = body?.contentLength()?.takeIf { it >= 0 },
            contentDisposition = response.header("Content-Disposition"),
            finalUrl = response.request.url.toString(),
            headers = response.headers.toMap(),
            bytes = bytes,
        )
    }

    /**
     * Cancels the network call if the caller stops while connecting or reading the body.
     *
     * A byte range is requested only when [offset] > 0 and [validator] is present (resume
     * semantics). When [rangeLength] is also provided, the range is bounded
     * (`bytes=offset-(offset+rangeLength-1)`) and is sent for any offset, which supports
     * segment transfers that fetch explicit partial resources.
     */
    suspend fun <T> withTransferResponse(
        ctx: RequestContext,
        offset: Long = 0,
        validator: String? = null,
        rangeLength: Long? = null,
        consume: suspend (Response) -> T,
    ): T = coroutineScope {
        val builder = buildRequest(ctx).newBuilder()
            .header("Accept-Encoding", "identity")
            .removeHeader("Range")
            .removeHeader("If-Range")
        if (rangeLength != null && rangeLength > 0) {
            require(offset >= 0) { "offset must be >= 0" }
            builder.header("Range", "bytes=$offset-${offset + rangeLength - 1}")
        } else if (offset > 0 && validator != null) {
            builder.header("Range", "bytes=$offset-").header("If-Range", validator)
        }
        val call = clientFor(ctx).newCall(builder.build())
        val cancelCall = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) {
                call.execute().use { consume(it) }
            }
        } finally {
            cancelCall.cancel()
        }
    }

    private fun buildRequest(ctx: RequestContext): Request {
        val origin = ctx.url.toHttpUrl()
        require(origin.username.isEmpty() && origin.password.isEmpty())
        val builder = Request.Builder().url(origin)
        val scopedNames = ctx.headers.keys.toMutableSet()
        ctx.headers.forEach { (name, value) -> builder.header(name, value) }
        if (ctx.cookies.isNotEmpty()) {
            val cookie = ctx.cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
            builder.header("Cookie", cookie)
            scopedNames += "Cookie"
        }
        ctx.referrer?.let {
            builder.header("Referer", it)
            scopedNames += "Referer"
        }
        return builder.tag(HeaderScope::class.java, HeaderScope(origin, scopedNames)).build()
    }

    private fun HttpUrl.sameOrigin(other: HttpUrl): Boolean =
        scheme == other.scheme && host == other.host && port == other.port

    private fun readLimited(input: InputStream, max: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0L
        while (total < max) {
            val want = minOf(buffer.size.toLong(), max - total).toInt()
            val read = input.read(buffer, 0, want)
            if (read < 0) break
            out.write(buffer, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    companion object {
        const val DEFAULT_PROBE_BYTES = 64_000L
    }
}