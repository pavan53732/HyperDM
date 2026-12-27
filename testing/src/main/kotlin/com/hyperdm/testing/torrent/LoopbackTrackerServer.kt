package com.hyperdm.testing.torrent

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * In-process BitTorrent HTTP tracker fake bound to loopback `127.0.0.1` on an ephemeral
 * port, for instrumentation tests.
 *
 * It speaks the plain-HTTP announce protocol (BEP 3): `GET /announce?...` with a raw
 * percent-encoded 20-byte `info_hash` and answers bencoded `interval` / `peers`
 * responses (compact 6-byte peer entries or the dictionary-list form), or bencoded
 * `failure reason` dictionaries. Every announce is recorded for assertions.
 *
 * Negative-test support:
 *  - [ScriptedResponse] queue (`enqueue`) for one-shot success/failure/HTTP-error/
 *    garbage/drop/hang responses in order;
 *  - configuration switches for persistent failure reasons, HTTP error statuses,
 *    non-bencode bodies, dropped connections and delayed responses (timeouts).
 *
 * Dependency-free (pure `java.net` + Kotlin stdlib). Peers only ever use loopback
 * `127.0.0.0/8` IPv4 addresses, and no external network host is contacted.
 *
 * This class lives in `:testing`, which is attached with `androidTestImplementation`
 * only and never enters production APKs.
 */
class LoopbackTrackerServer private constructor(
    private val serverSocket: ServerSocket,
    val config: Config,
) : Closeable {

    /** Runtime switches; may be flipped between requests. */
    class Config {
        /** `interval` value in seconds returned on success. */
        @Volatile var intervalSeconds: Int = 1800

        /** Optional `min interval` value in seconds; omitted when null. */
        @Volatile var minIntervalSeconds: Int? = null

        /** Peers returned on success (loopback IPv4 only). */
        @Volatile var peers: List<TrackerPeer> = listOf(TrackerPeer(LOOPBACK_HOST, 6881))

        /** `complete` (seeder) count returned on success. */
        @Volatile var complete: Int = 1

        /** `incomplete` (leecher) count returned on success. */
        @Volatile var incomplete: Int = 0

        /** Optional `tracker id` string returned on success. */
        @Volatile var trackerId: String? = null

        /** When non-null, every unscripted announce answers with this `failure reason`. */
        @Volatile var failureReason: String? = null

        /** HTTP status for unscripted responses; 200 is the normal tracker answer. */
        @Volatile var httpStatus: Int = 200

        /** Delay applied before unscripted responses (clamped to [MAX_DELAY_MS]). */
        @Volatile var responseDelayMillis: Long = 0L

        /** When true, unscripted announces close the connection without writing a response. */
        @Volatile var dropConnection: Boolean = false

        /** When non-null, unscripted announces return these raw bytes with `httpStatus`. */
        @Volatile var garbageBody: ByteArray? = null

        /** When true, announces without a 20-byte `info_hash` get a failure response. */
        @Volatile var requireValidInfoHash: Boolean = true

        /** When true, the client's `compact` parameter decides the peer list format. */
        @Volatile var honorCompact: Boolean = true

        /** Peer list format used when [honorCompact] is false. */
        @Volatile var forceCompact: Boolean = false
    }

    /** One peer returned in a tracker response. Only loopback IPv4 addresses are allowed. */
    class TrackerPeer(val ip: String, val port: Int) {
        private val ipv4: ByteArray

        init {
            ipv4 = parseLoopbackIpv4(ip)
                ?: throw IllegalArgumentException(
                    "tracker fixture peers must use a loopback 127.0.0.0/8 IPv4 address (got '$ip')"
                )
            require(port in 1..65535) { "peer port must be in 1..65535 (was $port)" }
        }

        internal fun ipv4Bytes(): ByteArray = ipv4.copyOf()
    }

    /** Scripted one-shot response consumed in FIFO order by the next announce. */
    sealed class ScriptedResponse {
        /** Bencoded success with explicit interval, peers and optional extras. */
        class Success(
            val intervalSeconds: Int,
            val peers: List<TrackerPeer> = listOf(TrackerPeer(LOOPBACK_HOST, 6881)),
            val minIntervalSeconds: Int? = null,
            val trackerId: String? = null,
            val complete: Int = 1,
            val incomplete: Int = 0,
        ) : ScriptedResponse()

        /** Bencoded `failure reason` response (HTTP 200 per BEP 3). */
        class Failure(val reason: String) : ScriptedResponse()

        /** Plain HTTP error with the given status and optional text body. */
        class HttpError(val status: Int, val body: String = "") : ScriptedResponse()

        /** HTTP 200 with a non-bencode body. */
        class Garbage(val body: ByteArray) : ScriptedResponse()

        /** Close the connection without writing any response. */
        object DropConnection : ScriptedResponse()

        /** Wait up to [millis] (clamped) then close without responding — client timeout test. */
        class Hang(val millis: Long) : ScriptedResponse()
    }

    /** One recorded announce request and the response that was produced for it. */
    class AnnounceRecord internal constructor(
        val rawQuery: String,
        private val infoHashBytes: ByteArray?,
        val peerIdHex: String?,
        val port: Int?,
        val uploaded: Long?,
        val downloaded: Long?,
        val left: Long?,
        val compact: Boolean,
        val event: String?,
        val numWant: Int?,
        val userAgent: String?,
        val responseKind: ResponseKind,
        val httpStatus: Int,
        body: ByteArray,
        val scripted: Boolean,
    ) {
        private val responseBody: ByteArray = body.copyOf()

        /** Hex of the raw `info_hash` bytes as received (40 hex for a v1 20-byte hash). */
        val infoHashHex: String? get() = infoHashBytes?.let { TorrentHashes.hex(it) }

        /** Byte length of the received `info_hash`, 0 when it was missing. */
        val infoHashLength: Int get() = infoHashBytes?.size ?: 0

        /** Copy of the received raw `info_hash` bytes. */
        fun infoHash(): ByteArray? = infoHashBytes?.copyOf()

        /** Copy of the raw response body (empty when the connection was dropped). */
        fun responseBody(): ByteArray = responseBody.copyOf()

        /** Response body decoded as UTF-8 (for bencoded bodies this is the raw bencode text). */
        fun responseText(): String = String(responseBody, Charsets.UTF_8)

        /** True when the response was a successful bencoded announce answer. */
        val succeeded: Boolean get() = responseKind == ResponseKind.SUCCESS

        enum class ResponseKind { SUCCESS, FAILURE, HTTP_ERROR, GARBAGE, DROPPED, HANG }
    }

    private val acceptThread = Thread(null, { acceptLoop() }, "hyperdm-tracker-accept").apply {
        isDaemon = true
    }
    private val running = AtomicBoolean(true)
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val records = CopyOnWriteArrayList<AnnounceRecord>()
    private val scriptLock = Any()
    private val script = ArrayDeque<ScriptedResponse>()

    init {
        acceptThread.start()
    }

    /** Loopback port the fake tracker is listening on. */
    val port: Int get() = serverSocket.localPort

    /** `http://127.0.0.1:<port>`. */
    val baseUrl: String get() = "http://$LOOPBACK_HOST:$port"

    /** Tracker announce URL (no query) to embed in a `.torrent`'s `announce` field. */
    val trackerUrl: String get() = "$baseUrl/announce"

    /**
     * Ready-to-GET announce URL for tests using a plain HTTP client. The `info_hash`
     * (and `peer_id`, when given) are percent-encoded as raw bytes.
     */
    fun announceRequestUrl(
        infoHash: ByteArray,
        peerId: ByteArray? = null,
        port: Int = 6881,
        compact: Boolean = true,
        uploaded: Long = 0L,
        downloaded: Long = 0L,
        left: Long = 0L,
        event: String? = null,
        numWant: Int? = null,
    ): String {
        val params = ArrayList<String>()
        params.add("info_hash=" + TorrentHashes.percentEncode(infoHash))
        if (peerId != null) params.add("peer_id=" + TorrentHashes.percentEncode(peerId))
        params.add("port=$port")
        params.add("uploaded=$uploaded")
        params.add("downloaded=$downloaded")
        params.add("left=$left")
        params.add("compact=" + if (compact) "1" else "0")
        if (event != null) params.add("event=" + TorrentHashes.percentEncode(event.toByteArray(Charsets.UTF_8)))
        if (numWant != null) params.add("numwant=$numWant")
        return "$trackerUrl?" + params.joinToString("&")
    }

    /** Queues a one-shot response to be used by the next announce. */
    fun enqueue(response: ScriptedResponse) {
        synchronized(scriptLock) { script.addLast(response) }
    }

    /** Number of scripted responses still waiting. */
    fun pendingScripted(): Int = synchronized(scriptLock) { script.size }

    /** Drops all queued scripted responses. */
    fun clearScript() {
        synchronized(scriptLock) { script.clear() }
    }

    /** Copy of every announce handled so far, in arrival order. */
    fun announces(): List<AnnounceRecord> = records.toList()

    /** Number of announces handled so far. */
    fun announceCount(): Int = records.size

    /** Clears the recorded announces (routing/config/script are unchanged). */
    fun clearAnnounces() {
        records.clear()
    }

    /** Stops accepting connections, closes open sockets and joins the accept loop. */
    fun stop() {
        running.set(false)
        try {
            serverSocket.close()
        } catch (_: IOException) {
        }
        for (socket in sockets) {
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
        try {
            acceptThread.join(2_000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    override fun close() = stop()

    private fun acceptLoop() {
        try {
            while (running.get()) {
                val socket = serverSocket.accept()
                if (!running.get()) break
                sockets.add(socket)
                Thread(null, { handle(socket) }, "hyperdm-tracker-conn").apply { isDaemon = true }.start()
            }
        } catch (_: SocketException) {
            // Expected when stop() closes the listen socket.
        } catch (_: IOException) {
            // Expected when stop() closes the listen socket.
        }
    }

    private class ParsedRequest(
        val method: String,
        val path: String,
        val query: String,
        val headers: Map<String, String>,
    )

    private fun handle(socket: Socket) {
        try {
            socket.use { s ->
                s.soTimeout = READ_TIMEOUT_MS
                val input = BufferedInputStream(s.getInputStream())
                val output = BufferedOutputStream(s.getOutputStream())
                val head = readHead(input) ?: return
                val request = parseHead(head)
                if (request == null) {
                    writeResponse(output, 400, "malformed tracker request".toByteArray(Charsets.UTF_8))
                    return
                }
                if (request.path != "/announce" && !request.path.startsWith("/announce/")) {
                    writeResponse(output, 404, "not a tracker endpoint".toByteArray(Charsets.UTF_8))
                    return
                }
                if (request.method != "GET") {
                    writeResponse(output, 405, "tracker accepts GET only".toByteArray(Charsets.UTF_8))
                    return
                }
                handleAnnounce(request, output)
            }
        } catch (_: IOException) {
            // Connection-level error (client went away, timeout, stop()): drop silently.
        } finally {
            sockets.remove(socket)
        }
    }

    private fun handleAnnounce(request: ParsedRequest, output: BufferedOutputStream) {
        val params = parseQuery(request.query)
        val infoHash = params["info_hash"]?.firstOrNull()
        val peerId = params["peer_id"]?.firstOrNull()
        fun textParam(key: String): String? = params[key]?.firstOrNull()?.let { String(it, Charsets.UTF_8) }
        fun intParam(key: String): Int? = textParam(key)?.toIntOrNull()
        fun longParam(key: String): Long? = textParam(key)?.toLongOrNull()

        val port = intParam("port")
        val uploaded = longParam("uploaded")
        val downloaded = longParam("downloaded")
        val left = longParam("left")
        val event = textParam("event")
        val numWant = intParam("numwant")
        val compactParam = textParam("compact")
        val compact = if (config.honorCompact) {
            compactParam == "1" || compactParam == "true"
        } else {
            config.forceCompact
        }

        val scripted = pollScript()
        var kind: AnnounceRecord.ResponseKind
        var status: Int
        var body: ByteArray
        var writeResponse = true

        when (scripted) {
            is ScriptedResponse.Success -> {
                body = encodeSuccess(
                    intervalSeconds = scripted.intervalSeconds,
                    minIntervalSeconds = scripted.minIntervalSeconds,
                    trackerId = scripted.trackerId,
                    complete = scripted.complete,
                    incomplete = scripted.incomplete,
                    peers = scripted.peers,
                    compact = compact,
                )
                kind = AnnounceRecord.ResponseKind.SUCCESS
                status = 200
            }
            is ScriptedResponse.Failure -> {
                body = encodeFailure(scripted.reason)
                kind = AnnounceRecord.ResponseKind.FAILURE
                status = 200
            }
            is ScriptedResponse.HttpError -> {
                body = scripted.body.toByteArray(Charsets.UTF_8)
                kind = AnnounceRecord.ResponseKind.HTTP_ERROR
                status = scripted.status
            }
            is ScriptedResponse.Garbage -> {
                body = scripted.body.copyOf()
                kind = AnnounceRecord.ResponseKind.GARBAGE
                status = 200
            }
            ScriptedResponse.DropConnection -> {
                body = ByteArray(0)
                kind = AnnounceRecord.ResponseKind.DROPPED
                status = 0
                writeResponse = false
            }
            is ScriptedResponse.Hang -> {
                sleepClamped(scripted.millis)
                body = ByteArray(0)
                kind = AnnounceRecord.ResponseKind.HANG
                status = 0
                writeResponse = false
            }
            null -> {
                if (config.dropConnection) {
                    body = ByteArray(0)
                    kind = AnnounceRecord.ResponseKind.DROPPED
                    status = 0
                    writeResponse = false
                } else {
                    val delay = config.responseDelayMillis.coerceIn(0L, MAX_DELAY_MS)
                    if (delay > 0L) sleepClamped(delay)
                    val configuredStatus = config.httpStatus
                    val garbage = config.garbageBody
                    val failure = config.failureReason
                    when {
                        garbage != null -> {
                            body = garbage.copyOf()
                            kind = AnnounceRecord.ResponseKind.GARBAGE
                            status = configuredStatus
                        }
                        configuredStatus != 200 -> {
                            body = "tracker error $configuredStatus".toByteArray(Charsets.UTF_8)
                            kind = AnnounceRecord.ResponseKind.HTTP_ERROR
                            status = configuredStatus
                        }
                        failure != null -> {
                            body = encodeFailure(failure)
                            kind = AnnounceRecord.ResponseKind.FAILURE
                            status = 200
                        }
                        config.requireValidInfoHash && (infoHash == null || infoHash.size != 20) -> {
                            body = encodeFailure("invalid info_hash")
                            kind = AnnounceRecord.ResponseKind.FAILURE
                            status = 200
                        }
                        else -> {
                            body = encodeSuccess(
                                intervalSeconds = config.intervalSeconds,
                                minIntervalSeconds = config.minIntervalSeconds,
                                trackerId = config.trackerId,
                                complete = config.complete,
                                incomplete = config.incomplete,
                                peers = config.peers,
                                compact = compact,
                            )
                            kind = AnnounceRecord.ResponseKind.SUCCESS
                            status = 200
                        }
                    }
                }
            }
        }

        val record = AnnounceRecord(
            rawQuery = request.query,
            infoHashBytes = infoHash,
            peerIdHex = peerId?.let { TorrentHashes.hex(it) },
            port = port,
            uploaded = uploaded,
            downloaded = downloaded,
            left = left,
            compact = compact,
            event = event,
            numWant = numWant,
            userAgent = request.headers["user-agent"],
            responseKind = kind,
            httpStatus = status,
            body = body,
            scripted = scripted != null,
        )
        if (writeResponse) {
            writeResponse(output, status, body)
        }
        records.add(record)
    }

    private fun sleepClamped(millis: Long) {
        val wait = millis.coerceIn(0L, MAX_DELAY_MS)
        if (wait <= 0L) return
        try {
            Thread.sleep(wait)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun pollScript(): ScriptedResponse? = synchronized(scriptLock) {
        if (script.isEmpty()) null else script.removeFirst()
    }

    private fun readHead(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        var state = 0
        // state: 0 = none, 1 = CR, 2 = CRLF, 3 = CRLFCR
        while (state < 4) {
            val b = input.read()
            if (b < 0) {
                if (out.size() == 0) return null
                throw IOException("connection closed before tracker request headers finished")
            }
            out.write(b)
            if (out.size() > MAX_HEAD_BYTES) throw IOException("tracker request head exceeds $MAX_HEAD_BYTES bytes")
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
        }
        return out.toString(Charsets.ISO_8859_1.name())
    }

    private fun parseHead(head: String): ParsedRequest? {
        val lines = head.split("\r\n")
        val requestLine = lines.firstOrNull() ?: return null
        val parts = requestLine.split(" ")
        if (parts.size < 2) return null
        val method = parts[0].uppercase(Locale.ROOT)
        val target = parts[1]
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "")
        val headers = LinkedHashMap<String, String>()
        for (line in lines.drop(1)) {
            if (line.isEmpty()) continue
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            headers[line.substring(0, idx).trim().lowercase(Locale.ROOT)] = line.substring(idx + 1).trim()
        }
        return ParsedRequest(method, path, query, headers)
    }

    private fun parseQuery(query: String): Map<String, List<ByteArray>> {
        val result = LinkedHashMap<String, MutableList<ByteArray>>()
        if (query.isEmpty()) return result
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            val rawKey = if (idx >= 0) pair.substring(0, idx) else pair
            val rawValue = if (idx >= 0) pair.substring(idx + 1) else ""
            val key = try {
                String(TorrentHashes.percentDecodeToBytes(rawKey, plusAsSpace = true), Charsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                continue
            }
            val value = try {
                TorrentHashes.percentDecodeToBytes(rawValue, plusAsSpace = false)
            } catch (_: IllegalArgumentException) {
                ByteArray(0)
            }
            result.getOrPut(key) { ArrayList() }.add(value)
        }
        return result
    }

    private fun encodeSuccess(
        intervalSeconds: Int,
        minIntervalSeconds: Int?,
        trackerId: String?,
        complete: Int,
        incomplete: Int,
        peers: List<TrackerPeer>,
        compact: Boolean,
    ): ByteArray {
        val entries = LinkedHashMap<String, BencodeValue>()
        entries["interval"] = Bencode.int(intervalSeconds)
        if (minIntervalSeconds != null) entries["min interval"] = Bencode.int(minIntervalSeconds)
        if (trackerId != null) entries["tracker id"] = Bencode.string(trackerId)
        entries["complete"] = Bencode.int(complete)
        entries["incomplete"] = Bencode.int(incomplete)
        entries["peers"] = if (compact) {
            val out = ByteArrayOutputStream(peers.size * 6)
            for (peer in peers) {
                out.write(peer.ipv4Bytes())
                out.write((peer.port ushr 8) and 0xFF)
                out.write(peer.port and 0xFF)
            }
            Bencode.string(out.toByteArray())
        } else {
            Bencode.list(
                peers.mapIndexed { index, peer ->
                    Bencode.dict(
                        linkedMapOf(
                            "peer id" to Bencode.string(nonCompactPeerId(index)),
                            "ip" to Bencode.string(peer.ip),
                            "port" to Bencode.int(peer.port),
                        )
                    )
                }
            )
        }
        return Bencode.encode(Bencode.dict(entries))
    }

    private fun encodeFailure(reason: String): ByteArray =
        Bencode.encode(Bencode.dict(linkedMapOf("failure reason" to Bencode.string(reason))))

    private fun nonCompactPeerId(index: Int): ByteArray {
        val prefix = "-HD0001-".toByteArray(Charsets.US_ASCII)
        val suffix = String.format(Locale.ROOT, "%012d", index).toByteArray(Charsets.US_ASCII)
        return prefix + suffix
    }

    private fun writeResponse(out: BufferedOutputStream, status: Int, body: ByteArray) {
        val reason = STATUS_TEXT[status] ?: "Status"
        val head = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n" +
            "\r\n"
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    companion object {
        /** The only host the fake tracker binds to and advertises. */
        const val LOOPBACK_HOST = "127.0.0.1"

        /** Maximum accepted request-head size. */
        const val MAX_HEAD_BYTES = 16 * 1024

        /** Upper bound for scripted/configurable delays so tests cannot hang unboundedly. */
        const val MAX_DELAY_MS = 10_000L

        private const val READ_TIMEOUT_MS = 10_000

        private val STATUS_TEXT = mapOf(
            200 to "OK",
            400 to "Bad Request",
            404 to "Not Found",
            405 to "Method Not Allowed",
            500 to "Internal Server Error",
            503 to "Service Unavailable",
        )

        /** Starts a fake tracker on an ephemeral loopback port. Call [stop] or use `use`. */
        fun start(config: Config = Config()): LoopbackTrackerServer {
            val socket = ServerSocket()
            socket.bind(InetSocketAddress(InetAddress.getByName(LOOPBACK_HOST), 0))
            return LoopbackTrackerServer(socket, config)
        }

        private fun parseLoopbackIpv4(ip: String): ByteArray? {
            val parts = ip.split('.')
            if (parts.size != 4) return null
            val octets = IntArray(4)
            for (i in parts.indices) {
                val value = parts[i].toIntOrNull() ?: return null
                if (value !in 0..255) return null
                octets[i] = value
            }
            if (octets[0] != 127) return null
            return ByteArray(4) { i -> octets[i].toByte() }
        }
    }
}
