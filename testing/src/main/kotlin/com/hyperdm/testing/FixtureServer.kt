package com.hyperdm.testing

import android.content.Context
import com.hyperdm.testing.media.SyntheticMedia
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Loopback HTTP server that serves the HyperDM synthetic fixtures.
 *
 * All fixture authorities share one port; the server routes requests by their `Host`
 * header (see [FixtureHosts]). This keeps site classification (same-site vs
 * cross-site) a property of the request, independent of the listener.
 *
 * The server is dependency-free (pure `java.net` + Kotlin stdlib) so `:testing`
 * stays a test-only library with no production dependencies.
 *
 * Pages are loaded from packaged assets under `hyperdm-fixtures/` and rendered with
 * the live port before being served, so absolute cross-host links (which must carry
 * the port) always point at the running listener.
 */
class FixtureServer private constructor(
    private val context: Context,
    private val config: Config,
    private val serverSocket: ServerSocket,
) {
    /**
     * Runtime switches used by the ad-dependency and starvation fixtures. Tests flip
     * these to simulate a guard blocking network resources (manifest or segments).
     */
    class Config {
        /** When false, /media/<path> endpoints answer 403. */
        @Volatile var mediaAvailable: Boolean = true

        /** When false, HLS manifest and segment endpoints answer 403. */
        @Volatile var segmentsEnabled: Boolean = true

        /** Status code used for blocked media responses. */
        var blockedStatusCode: Int = 403
    }

    data class RequestRecord(
        val host: String,
        val method: String,
        val path: String,
        val status: Int,
    )

    private val acceptLoop = Thread(null, { acceptLoop() }, "hyperdm-fixture-accept")
    private val running = AtomicBoolean(true)
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val log = CopyOnWriteArrayList<RequestRecord>()

    val port: Int get() = serverSocket.localPort

    init {
        acceptLoop.start()
    }

    /** Base URL for [host] on this server, e.g. `http://player.media.test:54321`. */
    fun baseUrl(host: String): String = "http://$host:$port"

    /** Copy of every request handled so far, in arrival order. */
    fun requestLog(): List<RequestRecord> = log.toList()

    /** Clears the request log (does not change routing state). */
    fun resetStats() {
        log.clear()
    }

    /** Stops accepting connections, closes the socket, and joins the accept loop. */
    fun stop() {
        running.set(false)
        try {
            serverSocket.close()
        } catch (_: IOException) {
        }
        for (s in sockets) {
            try {
                s.close()
            } catch (_: IOException) {
            }
        }
        try {
            acceptLoop.join(2_000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun acceptLoop() {
        try {
            while (running.get()) {
                val socket = serverSocket.accept()
                if (!running.get()) break
                sockets.add(socket)
                Thread(null, { handle(socket) }, "hyperdm-fixture-conn").start()
            }
        } catch (_: SocketException) {
            // Expected on stop().
        } catch (_: IOException) {
            // Expected on stop().
        }
    }

    private fun handle(socket: Socket) {
        try {
            socket.use { s ->
                s.soTimeout = 15_000
                val request = readRequest(BufferedInputStream(s.getInputStream()))
                val response = dispatch(request)
                writeResponse(BufferedOutputStream(s.getOutputStream()), response)
                log.add(
                    RequestRecord(
                        host = request.host,
                        method = request.method,
                        path = request.path,
                        status = response.status,
                    )
                )
            }
        } catch (_: IOException) {
            // Connection-level error: drop it. The client side decides what to do.
        } finally {
            sockets.remove(socket)
        }
    }

    // ------------------------------------------------------------------
    // HTTP plumbing
    // ------------------------------------------------------------------

    private class HttpRequest(
        val method: String,
        val path: String,
        val version: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    ) {
        val host: String get() = headers["host"].orEmpty()
    }

    private class HttpResponse(
        val status: Int,
        val contentType: String?,
        val body: ByteArray,
        val headers: List<Pair<String, String>> = emptyList(),
    )

    private fun readRequest(input: InputStream): HttpRequest {
        val head = ByteArrayOutputStream()
        var state = 0
        // state: 0 = no CR yet, 1 = saw CR, 2 = saw CRLF, 3 = saw CRLFCR
        while (state < 3) {
            val b = input.read()
            if (b < 0) throw IOException("connection closed before request headers finished")
            head.write(b)
            when {
                state == 0 && b == '\r'.code -> state = 1
                state == 1 && b == '\n'.code -> state = 2
                state == 2 && b == '\r'.code -> state = 3
                state == 3 && b == '\n'.code -> break
                else -> state = 0
            }
        }
        val headText = head.toString(Charsets.ISO_8859_1)
        val lines = headText.split("\r\n")
        val requestLine = lines.firstOrNull() ?: throw IOException("empty request line")
        val parts = requestLine.split(" ")
        if (parts.size < 2) throw IOException("malformed request line: $requestLine")
        val method = parts[0].uppercase(Locale.ROOT)
        val target = parts[1]
        val version = parts.getOrElse(2) { "HTTP/1.1" }

        val headers = LinkedHashMap<String, String>()
        for (line in lines.drop(1)) {
            if (line.isEmpty()) continue
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            val name = line.substring(0, idx).trim().lowercase(Locale.ROOT)
            val value = line.substring(idx + 1).trim()
            headers[name] = value
        }

        var body = ByteArray(0)
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength > 0) {
            body = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(body, read, contentLength - read)
                if (n < 0) throw IOException("connection closed mid-body")
                read += n
            }
        }
        return HttpRequest(method, target, version, headers, body)
    }

    private fun writeResponse(out: BufferedOutputStream, response: HttpResponse) {
        val statusText = STATUS_TEXT[response.status] ?: "Unknown"
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(response.status).append(' ').append(statusText).append("\r\n")
        if (response.contentType != null) {
            sb.append("Content-Type: ").append(response.contentType).append("\r\n")
        }
        for ((name, value) in response.headers) {
            sb.append(name).append(": ").append(value).append("\r\n")
        }
        sb.append("Content-Length: ").append(response.body.size).append("\r\n")
        sb.append("Connection: close\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(response.body)
        out.flush()
    }

    private fun text(status: Int, body: String, contentType: String = "text/html; charset=utf-8") =
        HttpResponse(status, contentType, body.toByteArray(Charsets.UTF_8))

    private fun bytes(status: Int, body: ByteArray, contentType: String) =
        HttpResponse(status, contentType, body)

    private fun redirect(location: String, status: Int = 302) =
        HttpResponse(status, null, ByteArray(0), listOf("Location" to location))

    private fun notFound(message: String) = text(404, "<html><body><h1>404</h1><p>$message</p></body></html>")

    // ------------------------------------------------------------------
    // Routing
    // ------------------------------------------------------------------

    private fun dispatch(request: HttpRequest): HttpResponse {
        val host = request.host.substringBefore(':').lowercase(Locale.ROOT)
        val path = request.path.substringBefore('?')
        val query = request.path.substringAfter('?', "")

        return when (host) {
            FixtureHosts.PLAYER_HOST -> playerRoutes(request, path, query)
            FixtureHosts.CDN_HOST -> cdnRoutes(path)
            FixtureHosts.JUMP_HOST -> jumpRoutes(path, query)
            FixtureHosts.DELIVERY_HOST -> deliveryRoutes(path)
            else -> notFound("Unknown fixture host: $host")
        }
    }

    private fun playerRoutes(request: HttpRequest, path: String, query: String): HttpResponse {
        return when (path) {
            "/" -> redirect("/player-independent.html")
            "/player-independent.html" -> html("player-independent.html")
            "/player-ad-dependency.html" -> html("player-ad-dependency.html")
            "/signin.html" -> html("signin.html")
            "/signin/destination.html" -> html("signin-destination.html")
            "/signin/submit" -> {
                if (request.method == "POST") html("signin-done.html") else redirect("/signin/destination.html")
            }
            "/media/clip.mp4" -> clipResponse()
            "/media/audio.wav" -> bytes(200, SyntheticMedia.wav(), "audio/wav")
            "/media/poster.gif" -> bytes(200, SyntheticMedia.gif(), "image/gif")
            "/hls/master.m3u8" -> hlsResponse { SyntheticMedia.hlsMasterPlaylist() }
            "/hls/index.m3u8" -> hlsResponse { SyntheticMedia.hlsMediaPlaylist() }
            "/hls/seg-0.ts", "/hls/seg-1.ts", "/hls/seg-2.ts",
            "/hls/seg-3.ts", "/hls/seg-4.ts", "/hls/seg-5.ts",
            "/hls/seg-6.ts", "/hls/seg-7.ts" -> segmentResponse(path)
            "/counters" -> text(200, countersJson(), "application/json")
            else -> notFound("No player fixture at $path")
        }
    }

    private fun cdnRoutes(path: String): HttpResponse {
        return when (path) {
            "/" -> redirect("/embed-player.html")
            "/embed-player.html" -> html("embed-player.html")
            "/media/clip.mp4" -> clipResponse()
            "/media/poster.gif" -> bytes(200, SyntheticMedia.gif(), "image/gif")
            "/ads/fill.js" -> script("ads-fill.js")
            "/hls/master.m3u8" -> hlsResponse { SyntheticMedia.hlsMasterPlaylist() }
            "/hls/index.m3u8" -> hlsResponse { SyntheticMedia.hlsMediaPlaylist() }
            "/hls/seg-0.ts", "/hls/seg-1.ts", "/hls/seg-2.ts",
            "/hls/seg-3.ts", "/hls/seg-4.ts", "/hls/seg-5.ts",
            "/hls/seg-6.ts", "/hls/seg-7.ts" -> segmentResponse(path)
            else -> notFound("No CDN fixture at $path")
        }
    }

    private fun jumpRoutes(path: String, query: String): HttpResponse {
        return when (path) {
            "/" -> redirect("/trap.html")
            "/redirector" -> redirector(query)
            "/redirector/blocked" -> redirect(baseUrl(FixtureHosts.JUMP_HOST) + "/trap.html")
            "/redirector/external" -> redirect(EXTERNAL_APP_SCHEME)
            "/trap.html" -> html("trap.html")
            "/popup-target.html" -> html("popup-target.html")
            "/ad-landing.html" -> html("ad-landing.html")
            else -> notFound("No redirect fixture at $path")
        }
    }

    private fun deliveryRoutes(path: String): HttpResponse {
        return when (path) {
            "/" -> redirect("/files/landing.html")
            "/files/landing.html" -> html("landing.html")
            "/files/clip.mp4" -> clipResponse()
            "/media/playlist.m3u8" -> hlsResponse { SyntheticMedia.hlsMediaPlaylist() }
            "/media/seg-0.ts", "/media/seg-1.ts", "/media/seg-2.ts",
            "/media/seg-3.ts", "/media/seg-4.ts", "/media/seg-5.ts",
            "/media/seg-6.ts", "/media/seg-7.ts" -> segmentResponse(path)
            else -> notFound("No delivery fixture at $path")
        }
    }

    /** Cross-site redirector: only allows `to` pointing at an allowed fixture host page. */
    private fun redirector(query: String): HttpResponse {
        val target = query.split('&').mapNotNull { pair ->
            val (k, v) = pair.split('=', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            if (k != "to") return@mapNotNull null
            try {
                java.net.URLDecoder.decode(v, Charsets.UTF_8.name())
            } catch (_: IllegalArgumentException) {
                null
            }
        }.firstOrNull()

        val allowed = target?.let { t ->
            val host = t.substringAfter("://").substringBefore(':').substringBefore('/').lowercase(Locale.ROOT)
            host in ALLOWED_REDIRECT_HOSTS && t.startsWith("http://")
        } == true

        return if (allowed) {
            redirect(target!!)
        } else {
            // Blocked variant: land on the trap page instead of the requested target.
            redirect(baseUrl(FixtureHosts.JUMP_HOST) + "/trap.html")
        }
    }

    private fun clipResponse(): HttpResponse {
        return if (config.mediaAvailable) {
            bytes(200, FixtureAssets.bytes(context, "media.mp4"), "video/mp4")
        } else {
            status(config.blockedStatusCode, "media unavailable by fixture config")
        }
    }

    private fun hlsResponse(playlist: () -> String): HttpResponse {
        return if (config.segmentsEnabled) {
            text(200, playlist(), SyntheticMedia.HLS_CONTENT_TYPE)
        } else {
            status(config.blockedStatusCode, "hls disabled by fixture config")
        }
    }

    private fun segmentResponse(path: String): HttpResponse {
        return if (config.segmentsEnabled) {
            val index = path.substringAfterLast("seg-").substringBefore(".ts").toIntOrNull() ?: return status(400, "bad segment path")
            bytes(200, SyntheticMedia.segment(index), SyntheticMedia.SEGMENT_CONTENT_TYPE)
        } else {
            status(config.blockedStatusCode, "segments disabled by fixture config")
        }
    }

    private fun script(assetName: String): HttpResponse {
        val raw = try {
            FixtureAssets.text(context, assetName)
        } catch (e: IOException) {
            return notFound("Missing fixture asset hyperdm-fixtures/$assetName: ${e.message}")
        }
        return text(200, renderTemplates(raw), "application/javascript; charset=utf-8")
    }

    private fun status(code: Int, message: String) =
        text(code, message, "text/plain; charset=utf-8")

    private fun countersJson(): String {
        val grouped = requestLog().groupBy { it.host }
        val sb = StringBuilder()
        sb.append("{\n")
        grouped.forEach { (host, records) ->
            sb.append("  \"").append(host).append("\": {\n")
            sb.append("    \"count\": ").append(records.size).append(",\n")
            sb.append("    \"paths\": [")
            sb.append(records.joinToString(", ") { "\"${it.path}\"" })
            sb.append("]\n  },\n")
        }
        sb.append("}")
        return sb.toString()
    }

    // ------------------------------------------------------------------
    // Asset HTML rendering
    // ------------------------------------------------------------------

    private fun html(assetName: String): HttpResponse {
        val raw = try {
            FixtureAssets.text(context, assetName)
        } catch (e: IOException) {
            return notFound("Missing fixture asset hyperdm-fixtures/$assetName: ${e.message}")
        }
        val rendered = renderTemplates(raw)
        return text(200, rendered)
    }

    /** Replaces `{{HOST_BASE}}` tokens with absolute URLs carrying the live port. */
    fun renderTemplates(raw: String): String {
        var out = raw
        out = out.replace("{{PLAYER_BASE}}", baseUrl(FixtureHosts.PLAYER_HOST))
        out = out.replace("{{CDN_BASE}}", baseUrl(FixtureHosts.CDN_HOST))
        out = out.replace("{{JUMP_BASE}}", baseUrl(FixtureHosts.JUMP_HOST))
        out = out.replace("{{DELIVERY_BASE}}", baseUrl(FixtureHosts.DELIVERY_HOST))
        return out
    }

    companion object {
        const val EXTERNAL_APP_SCHEME = "hyperdm-fake-app://open?from=fixture"

        private val ALLOWED_REDIRECT_HOSTS = setOf(
            FixtureHosts.PLAYER_HOST,
            FixtureHosts.CDN_HOST,
            FixtureHosts.DELIVERY_HOST,
        )

        private val STATUS_TEXT = mapOf(
            200 to "OK",
            301 to "Moved Permanently",
            302 to "Found",
            400 to "Bad Request",
            403 to "Forbidden",
            404 to "Not Found",
            405 to "Method Not Allowed",
            500 to "Internal Server Error",
        )

        /**
         * Starts a fixture server on an ephemeral loopback port. Use [port] to choose
         * a specific port (0 = ephemeral).
         */
        fun start(context: Context, port: Int = 0, config: Config = Config()): FixtureServer {
            val socket = ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"))
            return FixtureServer(context, config, socket)
        }
    }
}
