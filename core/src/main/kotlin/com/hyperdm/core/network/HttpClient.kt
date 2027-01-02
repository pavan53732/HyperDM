package com.hyperdm.core.network

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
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
        // Parallel byte-range segments hit the same host; a larger pool keeps their TLS
        // connections alive between segments instead of re-handshaking per request.
        .connectionPool(ConnectionPool(32, 5, TimeUnit.MINUTES))
        .build(),
    /**
     * When true, DNS resolution refuses any host that resolves to a loopback, private,
     * link-local, any-local, multicast or IPv6 unique-local address, so a redirect or a
     * user-supplied URL cannot reach the local network. Defaults to true so callers fail closed;
     * debug builds and loopback fixtures must opt out explicitly with `false`.
     */
    blockPrivateAddresses: Boolean = true,
) {

    private data class HeaderScope(val origin: HttpUrl, val names: Set<String>)

    private val proxyClient = client.newBuilder()
        .applyAddressPolicy(blockPrivateAddresses)
        .credentialScope()
        .build()
    private val directClient = client.newBuilder()
        .proxy(java.net.Proxy.NO_PROXY)
        .applyAddressPolicy(blockPrivateAddresses)
        .credentialScope()
        .build()

    /**
     * Transfer variants of [proxyClient] and [directClient]. Derived with `newBuilder()` so they
     * share the same connection pool, DNS policy and interceptors, and differ only in the read
     * timeout: a large or slow byte-range segment must not be cut off mid-body the way a probe
     * should be. Probes and JSON calls keep the shorter timeout through [clientFor].
     */
    private val transferProxyClient = proxyClient.newBuilder()
        .readTimeout(TRANSFER_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()
    private val transferDirectClient = directClient.newBuilder()
        .readTimeout(TRANSFER_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    private fun OkHttpClient.Builder.applyAddressPolicy(blockPrivate: Boolean): OkHttpClient.Builder =
        if (blockPrivate) {
            dns(PublicOnlyDns)
                .addInterceptor { chain ->
                    val request = chain.request()
                    PublicOnlyDns.rejectIfPrivateLiteral(request.url.host)
                    chain.proceed(request)
                }
        } else {
            this
        }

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

    /** Client for body transfers: same policy as [clientFor], with the longer read timeout. */
    private fun transferClientFor(ctx: RequestContext): OkHttpClient =
        if (ctx.useProxy) transferProxyClient else transferDirectClient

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
        val call = transferClientFor(ctx).newCall(builder.build())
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
        // Reported as an I/O failure rather than IllegalArgumentException so probe()/postJson()/
        // withTransferResponse() callers see a typed network error instead of a crash.
        if (origin.username.isNotEmpty() || origin.password.isNotEmpty()) {
            throw IOException("credentials in URL are not allowed")
        }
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

        /** Read timeout for body transfers, in seconds; probes keep the client's shorter one. */
        private const val TRANSFER_READ_TIMEOUT_SECONDS = 60L
    }
}

/**
 * [Dns] implementation that refuses to resolve a host to any non-public address, so a redirect, a
 * user-supplied URL or a DNS-rebinding host cannot reach loopback, the local network or a
 * link-local metadata endpoint. Installed only when [HttpClient] is built with
 * `blockPrivateAddresses = true`.
 */
object PublicOnlyDns : Dns {

    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = Dns.SYSTEM.lookup(hostname)
        return validateAddresses(hostname, addresses)
    }

    /** Throws [UnknownHostException] if any resolved address is non-public. */
    fun validateAddresses(hostname: String, addresses: List<InetAddress>): List<InetAddress> {
        if (addresses.any { !it.isPublicAddress() }) {
            throw UnknownHostException("$hostname resolves to a non-public address")
        }
        return addresses
    }

    /**
     * Rejects raw IPv4/IPv6 literal hosts that point to loopback, private, link-local, or
     * unique-local ranges before OkHttp sends a request (OkHttp may bypass [Dns.lookup] for
     * IP literals, including on HTTP 3xx redirects).
     */
    fun rejectIfPrivateLiteral(host: String) {
        val stripped = host.trim().removePrefix("[").removeSuffix("]")
        if (stripped.equals("localhost", ignoreCase = true)) {
            throw UnknownHostException("$host resolves to a non-public address")
        }
        if (isIpLiteral(stripped)) {
            val addr = InetAddress.getByName(stripped)
            if (!addr.isPublicAddress()) {
                throw UnknownHostException("$host resolves to a non-public address")
            }
        }
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true
        val parts = host.split('.')
        return parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }
    }

    /** NAT64 well-known prefix 64:ff9b::/96, which embeds an arbitrary IPv4 destination. */
    private val NAT64_PREFIX = byteArrayOf(
        0x00, 0x64, 0xFF.toByte(), 0x9B.toByte(), 0, 0, 0, 0, 0, 0, 0, 0,
    )

    internal fun InetAddress.isPublicAddress(): Boolean {
        if (isLoopbackAddress || isSiteLocalAddress || isLinkLocalAddress ||
            isAnyLocalAddress || isMulticastAddress
        ) {
            return false
        }
        val raw = address
        if (this is Inet4Address) {
            val first = raw[0].toInt() and 0xFF
            val second = raw[1].toInt() and 0xFF
            // 0.0.0.0/8 "this network" (isAnyLocalAddress only matches 0.0.0.0 itself).
            if (first == 0) return false
            // 100.64.0.0/10 carrier-grade NAT.
            if (first == 100 && second in 64..127) return false
            // 198.18.0.0/15 benchmarking.
            if (first == 198 && second in 18..19) return false
            // 240.0.0.0/4 reserved, including the 255.255.255.255 limited broadcast address.
            if (first >= 240) return false
            return true
        }
        if (this is Inet6Address) {
            // IPv6 unique-local fc00::/7 is not covered by isSiteLocalAddress (which only matches
            // the deprecated fec0::/10 site-local range).
            val first = raw[0].toInt() and 0xFF
            if (first and 0xFE == 0xFC) return false
            // NAT64 64:ff9b::/96 tunnels to an arbitrary IPv4 address.
            if (raw.size == 16 && NAT64_PREFIX.indices.all { raw[it] == NAT64_PREFIX[it] }) return false
        }
        return true
    }
}
