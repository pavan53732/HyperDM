package com.hyperdm.app

import android.content.Context
import android.content.res.AssetManager
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Debug-only loopback server for the synthetic fixtures.
 *
 * Routes:
 *  - `/stress/<id>?mode=fast|slow|timeout|heavy` serves generated stress pages. Every page has a
 *    unique `STRESS-<id>-READY` document title (and a visible body marker), so a completion is
 *    observed from the page itself through GeckoView's onTitleChange, never from a request count.
 *  - Any other path keeps the original asset behaviour: `/` serves `test_page.html`, and
 *    `/media.mp4`, `/test_page.html`, ... are read from `assets/hyperdm-fixtures/`.
 *
 * HLS and DASH fixtures (all served from `assets/hyperdm-fixtures/`, same origin as the page):
 *
 * | Route | Body | Content-Type | Exercises |
 * |---|---|---|---|
 * | `GET /hls/master.m3u8` | Master playlist, 2 variants (`v0` 640x360, `v1` 1280x720) | `application/vnd.apple.mpegurl` | variant listing and selection |
 * | `GET /hls/v0/index.m3u8` | Finite VOD media playlist, 3 segments, `EXT-X-ENDLIST` | `application/vnd.apple.mpegurl` | eligible VOD plan |
 * | `GET /hls/v1/index.m3u8` | Finite VOD media playlist, 3 segments, `EXT-X-ENDLIST` | `application/vnd.apple.mpegurl` | eligible VOD plan (higher variant) |
 * | `GET /hls/v0/seg{0,1,2}.ts`, `/hls/v1/seg{0,1,2}.ts` | Synthetic MPEG-TS packets (not playable) | `video/mp2t` | segment transfer |
 * | `GET /hls/live.m3u8` | Media playlist without `EXT-X-ENDLIST` | `application/vnd.apple.mpegurl` | live/ongoing unsupported state |
 * | `GET /hls/drm.m3u8` | Media playlist with a Widevine `EXT-X-KEY` (`SAMPLE-AES`) | `application/vnd.apple.mpegurl` | DRM unsupported state |
 * | `GET /hls/key.bin` | 16 synthetic key bytes | `application/octet-stream` | key reference (not fetched for DRM) |
 * | `GET /dash/manifest.mpd` | Static MPD, 2 representations, 3 segments each via `SegmentTemplate` | `application/dash+xml` | eligible static DASH plan |
 * | `GET /dash/live.mpd` | `type="dynamic"` MPD | `application/dash+xml` | live/ongoing unsupported state |
 * | `GET /dash/media/{v0,v1}/init.mp4` | Synthetic fMP4 initialization box | `video/mp4` | initialization segment |
 * | `GET /dash/media/{v0,v1}/seg-{1,2,3}.m4s` | Synthetic fMP4 media segments (not playable) | `video/mp4` | segment transfer |
 *
 * Every response carries an accurate `Content-Length`; the HLS/DASH segment bytes are synthetic,
 * so manifests parse and plan, but the media is not expected to play.
 *
 * Every connection is handled on a bounded daemon worker pool: one stalled page can no longer
 * block the accept loop or every other tab. `timeout` connections are held open without a
 * response and closed by a daemon scheduler, so a 120 s hold costs no worker thread and does not
 * block shutdown.
 *
 * It is inert in release builds (guarded by [BuildConfig.DEBUG]).
 */
object FixtureServer {

    private const val FIXTURE_DIR = "hyperdm-fixtures"
    private const val STRESS_PREFIX = "/stress/"
    private const val SLOW_DELAY_MS = 300L
    private const val TIMEOUT_HOLD_MS = 120_000L
    private const val REQUEST_TIMEOUT_MS = 2_000
    private const val WORKER_THREADS = 16
    private const val WORKER_QUEUE = 512
    private const val HEAVY_PAGE_MIN_CHARS = 200_000
    private const val HEAVY_ROWS = 2_000
    private val STRESS_ID = Regex("[A-Za-z0-9_-]{1,32}")

    /**
     * Preferred loopback port, so a restored tab keeps working across process restarts.
     *
     * A persisted fixture tab records an absolute `127.0.0.1:<port>` URL. Binding an ephemeral
     * port each start would leave that tab pointing at a dead port, which surfaces as a
     * permanent "Preparing tab…" state. Falling back to an ephemeral port keeps the server
     * available when the preferred one is taken.
     */
    private const val PREFERRED_PORT = 43497

    @Volatile
    private var port: Int = -1

    private val ready = CountDownLatch(1)

    /** Serializes reads from the asset manager, which is shared by every worker thread. */
    private val assetLock = Any()

    /** Bounded worker pool: at most [WORKER_THREADS] requests are handled at once. */
    private val workers: ThreadPoolExecutor by lazy {
        ThreadPoolExecutor(
            WORKER_THREADS,
            WORKER_THREADS,
            30L,
            TimeUnit.SECONDS,
            ArrayBlockingQueue<Runnable>(WORKER_QUEUE),
            ThreadFactory { runnable ->
                Thread(runnable, "HyperDMFixtureWorker").apply { isDaemon = true }
            },
        ).apply { allowCoreThreadTimeOut(true) }
    }

    /** Closes held `timeout` connections; daemon so it never blocks process shutdown. */
    private val holds: ScheduledThreadPoolExecutor by lazy {
        ScheduledThreadPoolExecutor(
            1,
            ThreadFactory { runnable ->
                Thread(runnable, "HyperDMFixtureHold").apply { isDaemon = true }
            },
        ).apply { removeOnCancelPolicy = true }
    }

    /** Sockets held open for `timeout` pages, closed by [holds] or never (process exit). */
    private val heldSockets: MutableSet<Socket> =
        Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())

    @Synchronized
    fun start(context: Context): String? {
        if (!BuildConfig.DEBUG) return null
        if (port > 0) return pageUrl()
        val assets = context.applicationContext.assets
        Thread({
            runServer(assets)
        }, "HyperDMFixtureServer").apply {
            isDaemon = true
            start()
        }
        runCatching { ready.await(5, TimeUnit.SECONDS) }
        return if (port > 0) pageUrl() else null
    }

    fun pageUrl(): String = "http://127.0.0.1:$port/test_page.html"

    /** Loopback base URL, or null before [start] bound the port. */
    fun baseUrl(): String? = port.takeIf { it > 0 }?.let { "http://127.0.0.1:$it" }

    /**
     * Binds the fixture listener on loopback, preferring [PREFERRED_PORT].
     *
     * The preferred port is tried first so a persisted `127.0.0.1:<port>` tab survives a process
     * restart. A taken port (another HyperDM process, or anything else) is not fatal: falling back
     * to an ephemeral port keeps the fixtures reachable, and the stale-tab cleanup in
     * `BrowserScreen` drops the tabs that now point at the old port.
     */
    private fun bindServer(): ServerSocket {
        val loopback = InetAddress.getByName("127.0.0.1")
        return try {
            ServerSocket(PREFERRED_PORT, 64, loopback)
        } catch (_: Exception) {
            ServerSocket(0, 64, loopback)
        }
    }

    private fun runServer(assets: AssetManager) {
        try {
            // Bound to loopback only: the fixtures are for this device, not the network.
            bindServer().use { socket ->
                port = socket.localPort
                ready.countDown()
                while (!socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (_: Exception) {
                        if (socket.isClosed) break else {
                            Thread.sleep(10)
                            continue
                        }
                    }
                    try {
                        workers.execute { handle(client, assets) }
                    } catch (_: RejectedExecutionException) {
                        // Bounded pool saturated: drop this connection instead of blocking accept.
                        runCatching { client.close() }
                    }
                }
            }
        } catch (_: Exception) {
            // Server stopped.
        }
    }

    private fun handle(client: Socket, assets: AssetManager) {
        var held = false
        try {
            client.tcpNoDelay = true
            client.soTimeout = REQUEST_TIMEOUT_MS
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0)?.uppercase() ?: return
            val target = parts.getOrNull(1) ?: "/"
            val headOnly = method == "HEAD"
            if (method != "GET" && !headOnly) {
                respond(client, "405 Method Not Allowed", null, ByteArray(0), headOnly = true)
                return
            }

            val path = target.substringBefore('?')
            if (path.startsWith(STRESS_PREFIX)) {
                val id = path.removePrefix(STRESS_PREFIX)
                val mode = queryParameter(target, "mode") ?: "fast"
                if (!STRESS_ID.matches(id)) {
                    respond(client, "400 Bad Request", TEXT, "bad stress id".toByteArray(), headOnly)
                    return
                }
                when (mode) {
                    "fast" -> servePage(client, stressPage(id, mode), headOnly)
                    "slow" -> {
                        Thread.sleep(SLOW_DELAY_MS)
                        servePage(client, stressPage(id, mode), headOnly)
                    }
                    "heavy" -> servePage(client, stressPage(id, mode), headOnly)
                    "timeout" -> {
                        holdOpen(client)
                        held = true
                    }
                    else -> respond(client, "400 Bad Request", TEXT, "unknown mode".toByteArray(), headOnly)
                }
                return
            }

            val assetPath = if (path == "/") "$FIXTURE_DIR/test_page.html" else "$FIXTURE_DIR$path"
            val bytes = synchronized(assetLock) {
                runCatching { assets.open(assetPath).use { it.readBytes() } }.getOrNull()
            }
            if (bytes == null) {
                respond(client, "404 Not Found", null, ByteArray(0), headOnly)
            } else {
                respond(client, "200 OK", contentTypeFor(assetPath), bytes, headOnly)
            }
        } catch (_: Exception) {
            // Client went away or the request was malformed; the socket is closed below.
        } finally {
            if (!held) runCatching { client.close() }
        }
    }

    /** Holds [client] without sending a response; a daemon task closes it after the hold. */
    private fun holdOpen(client: Socket) {
        heldSockets.add(client)
        holds.schedule({
            heldSockets.remove(client)
            runCatching { client.close() }
        }, TIMEOUT_HOLD_MS, TimeUnit.MILLISECONDS)
    }

    private fun servePage(client: Socket, body: ByteArray, headOnly: Boolean) =
        respond(client, "200 OK", "text/html; charset=utf-8", body, headOnly)

    private fun respond(
        client: Socket,
        status: String,
        contentType: String?,
        body: ByteArray,
        headOnly: Boolean,
    ) {
        val header = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            if (contentType != null) append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Connection: close\r\n\r\n")
        }
        val out = client.getOutputStream()
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        if (!headOnly && body.isNotEmpty()) out.write(body)
        out.flush()
    }

    /**
     * One synthetic page. Its title is the unique ready marker; the body repeats it visibly so a
     * screenshot or a DOM read can confirm the same document.
     */
    private fun stressPage(id: String, mode: String): ByteArray {
        val marker = "STRESS-$id-READY"
        val page = StringBuilder(if (mode == "heavy") HEAVY_PAGE_MIN_CHARS else 512)
        page.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n")
        page.append("<meta charset=\"utf-8\" />\n")
        page.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\" />\n")
        page.append("<title>").append(marker).append("</title>\n")
        page.append("<style>body{font-family:sans-serif;margin:0;padding:16px;background:#111;color:#eee}")
        page.append(".row{font-size:12px;color:#888;margin:2px 0}</style>\n")
        page.append("</head>\n<body>\n")
        page.append("<h1 id=\"marker\">").append(marker).append("</h1>\n")
        page.append("<p id=\"mode\">mode=").append(mode).append("</p>\n")
        if (mode == "heavy") {
            repeat(HEAVY_ROWS) { index ->
                page.append("<div class=\"row\" data-i=\"").append(index).append("\">row ")
                    .append(index).append(" lorem ipsum dolor sit amet consectetur adipiscing elit</div>\n")
            }
            var pad = 0
            while (page.length < HEAVY_PAGE_MIN_CHARS) {
                page.append("<p class=\"pad\">padding ").append(pad++)
                    .append(" text for memory pressure runs</p>\n")
            }
        }
        page.append("</body>\n</html>\n")
        return page.toString().toByteArray(Charsets.UTF_8)
    }

    private fun queryParameter(target: String, name: String): String? {
        val query = target.substringAfter('?', "")
        if (query.isEmpty()) return null
        return query.split('&')
            .firstOrNull { it.substringBefore('=') == name }
            ?.substringAfter('=', "")
    }

    private fun contentTypeFor(path: String): String = when {
        path.endsWith(".html") -> "text/html; charset=utf-8"
        path.endsWith(".m3u8") -> "application/vnd.apple.mpegurl"
        path.endsWith(".mpd") -> "application/dash+xml"
        path.endsWith(".ts") -> "video/mp2t"
        path.endsWith(".m4s") -> "video/mp4"
        path.endsWith(".mp4") -> "video/mp4"
        path.endsWith(".webm") -> "video/webm"
        else -> "application/octet-stream"
    }

    private const val TEXT = "text/plain; charset=utf-8"
}
