package com.hyperdm.app.testing

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Minimal loopback HTTP/1.1 server for transfer-resilience instrumentation tests.
 *
 * Unlike the app's asset [com.hyperdm.app.FixtureServer], this server speaks byte ranges so the
 * download queue's resume, fallback and cancellation paths can be driven deterministically:
 *
 * - `Range: bytes=start-` and `bytes=start-end` are answered with `206`, an exact
 *   `Content-Range`, a matching `Content-Length`, `Accept-Ranges: bytes` and a stable strong
 *   `ETag` that is honored through `If-Range`.
 * - [rangeMode] can make a ranged request answer with a malformed `Content-Range`
 *   ([RangeMode.MALFORMED_CONTENT_RANGE]) or `416` ([RangeMode.REJECT_RANGE]); both are signals
 *   the downloader's single-stream fallback reacts to.
 * - [stallAfter] stops writing in the middle of a response body until [releaseStall], so a test
 *   can pause or cancel a transfer exactly while bytes are in flight.
 *
 * Counters ([rangedRequests], [fullRequests], [bytesSent]) let assertions describe what happened
 * without printing the fixture URL. Every connection gets its own daemon worker; [close]
 * releases stalled writers and closes open sockets.
 */
class RangeFixtureServer(private val body: ByteArray) : Closeable {

    /** How ranged requests are answered. */
    enum class RangeMode {
        /** Correct `206` with an exact `Content-Range`. */
        HONOR,

        /** `206` whose `Content-Range` cannot be parsed, so the downloader must distrust it. */
        MALFORMED_CONTENT_RANGE,

        /** `416` for every ranged request, as a server that cannot satisfy the range. */
        REJECT_RANGE,
    }

    private val etag = "\"hyperdm-range-fixture-v1\""

    private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val running = AtomicBoolean(true)
    private val clientsLock = Any()
    private val clients = HashSet<Socket>()
    private val workers = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "RangeFixtureWorker").apply { isDaemon = true }
    }

    /** Loopback port this server is bound to. */
    val port: Int = server.localPort

    /** Ranged requests seen so far (a request carrying a usable `Range` header). */
    val rangedRequests = AtomicInteger()

    /** Full-body requests seen so far (no `Range` header). */
    val fullRequests = AtomicInteger()

    /** Body bytes handed to client sockets so far. */
    val bytesSent = AtomicLong()

    @Volatile
    var rangeMode: RangeMode = RangeMode.HONOR

    private val stallLock = Any()
    private var stallThreshold = -1L
    private var stallGate: CountDownLatch? = null

    private val acceptThread = Thread({ acceptLoop() }, "RangeFixtureServer").apply {
        isDaemon = true
        start()
    }

    /** Loopback URL of the single fixture resource. */
    fun url(): String = "http://127.0.0.1:$port/fixture.bin"

    /** Starts stalling every response body after [bytes] bytes, until [releaseStall]. */
    fun stallAfter(bytes: Long) {
        synchronized(stallLock) {
            stallThreshold = bytes
            stallGate = CountDownLatch(1)
        }
    }

    /** Releases (and disables) the current stall so the server can finish writing. */
    fun releaseStall() {
        synchronized(stallLock) {
            stallThreshold = -1L
            stallGate?.countDown()
            stallGate = null
        }
    }

    override fun close() {
        running.set(false)
        releaseStall()
        runCatching { server.close() }
        synchronized(clientsLock) { clients.toList() }.forEach { runCatching { it.close() } }
        workers.shutdownNow()
        runCatching { acceptThread.join(TimeUnit.SECONDS.toMillis(5)) }
    }

    private fun acceptLoop() {
        while (running.get()) {
            val client = try {
                server.accept()
            } catch (_: Exception) {
                if (running.get()) continue else break
            }
            synchronized(clientsLock) { clients.add(client) }
            try {
                workers.execute { handle(client) }
            } catch (_: RejectedExecutionException) {
                untrack(client)
                runCatching { client.close() }
            }
        }
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = SOCKET_TIMEOUT_MS
            val input = BufferedInputStream(client.getInputStream())
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0)?.uppercase() ?: return
            var rangeHeader: String? = null
            var ifRange: String? = null
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val name = line.substringBefore(':').trim()
                val value = line.substringAfter(':', "").trim()
                when {
                    name.equals("Range", ignoreCase = true) -> rangeHeader = value
                    name.equals("If-Range", ignoreCase = true) -> ifRange = value
                }
            }
            val headOnly = method == "HEAD"
            if (method != "GET" && !headOnly) {
                respond(client.getOutputStream(), "405 Method Not Allowed", null, 0L, 0L, headOnly = true)
                return
            }
            serve(client.getOutputStream(), rangeHeader, ifRange, headOnly)
        } catch (_: Exception) {
            // The client went away or the request was malformed; the socket closes below.
        } finally {
            untrack(client)
            runCatching { client.close() }
        }
    }

    private fun untrack(client: Socket) {
        synchronized(clientsLock) { clients.remove(client) }
    }

    private fun serve(rawOut: OutputStream, rangeHeader: String?, ifRange: String?, headOnly: Boolean) {
        val out = BufferedOutputStream(rawOut)
        val total = body.size.toLong()
        val range = if (ifRange == null || ifRange == etag) parseRange(rangeHeader, total) else null
        if (rangeHeader != null) rangedRequests.incrementAndGet() else fullRequests.incrementAndGet()
        when {
            range != null && range.first >= total ->
                respond(out, "416 Range Not Satisfiable", "Content-Range" to "bytes */$total", 0L, 0L, headOnly)
            range != null && rangeMode == RangeMode.REJECT_RANGE ->
                respond(out, "416 Range Not Satisfiable", "Content-Range" to "bytes */$total", 0L, 0L, headOnly)
            range != null && rangeMode == RangeMode.MALFORMED_CONTENT_RANGE ->
                respond(
                    out,
                    "206 Partial Content",
                    "Content-Range" to "bytes malformed/$total",
                    range.first,
                    range.last - range.first + 1,
                    headOnly,
                )
            range != null ->
                respond(
                    out,
                    "206 Partial Content",
                    "Content-Range" to "bytes ${range.first}-${range.last}/$total",
                    range.first,
                    range.last - range.first + 1,
                    headOnly,
                )
            else ->
                respond(out, "200 OK", null, 0L, total, headOnly)
        }
    }

    private fun respond(
        out: OutputStream,
        status: String,
        contentRange: Pair<String, String>?,
        bodyStart: Long,
        bodyLength: Long,
        headOnly: Boolean,
    ) {
        val header = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            append("Content-Type: application/octet-stream\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("ETag: ").append(etag).append("\r\n")
            if (contentRange != null) {
                append(contentRange.first).append(": ").append(contentRange.second).append("\r\n")
            }
            append("Content-Length: ").append(bodyLength).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        if (!headOnly && bodyLength > 0) writeBody(out, bodyStart, bodyLength)
        out.flush()
    }

    private fun writeBody(out: OutputStream, start: Long, length: Long) {
        var sent = 0L
        var stalled = false
        while (sent < length) {
            if (!stalled) {
                val threshold = synchronized(stallLock) { stallThreshold }
                if (threshold >= 0 && sent >= threshold) {
                    out.flush()
                    awaitStallRelease()
                    stalled = true
                }
            }
            val count = minOf(CHUNK_BYTES.toLong(), length - sent).toInt()
            out.write(body, (start + sent).toInt(), count)
            sent += count
            bytesSent.addAndGet(count.toLong())
        }
        out.flush()
    }

    /** Blocks the worker until [releaseStall], bounded so a broken test cannot leak a thread. */
    private fun awaitStallRelease() {
        val gate = synchronized(stallLock) { stallGate } ?: return
        try {
            gate.await(STALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun parseRange(header: String?, total: Long): LongRange? {
        if (header == null || !header.startsWith("bytes=", ignoreCase = true)) return null
        val spec = header.substringAfter('=').substringBefore(',').trim()
        val startText = spec.substringBefore('-').trim()
        val endText = spec.substringAfter('-', "").trim()
        val start = startText.toLongOrNull() ?: return null
        if (start < 0) return null
        if (start >= total) return start..start // Unsatisfiable; the caller answers 416.
        val end = if (endText.isEmpty()) total - 1 else endText.toLongOrNull() ?: return null
        if (end < start) return null
        return start..minOf(end, total - 1)
    }

    private fun readLine(input: InputStream): String? {
        val line = StringBuilder()
        while (true) {
            val byte = input.read()
            if (byte == -1) return if (line.isEmpty()) null else line.toString()
            if (byte == '\n'.code) return line.toString().trimEnd('\r')
            line.append(byte.toChar())
        }
    }

    private companion object {
        const val CHUNK_BYTES = 8 * 1024
        const val SOCKET_TIMEOUT_MS = 10_000
        const val STALL_TIMEOUT_SECONDS = 30L
    }
}
