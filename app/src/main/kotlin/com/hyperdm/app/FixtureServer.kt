package com.hyperdm.app

import android.content.Context
import android.content.res.AssetManager
import java.net.ServerSocket
import java.net.Socket
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.CountDownLatch

/**
 * Debug-only loopback server that serves the synthetic fixtures under
 * `assets/hyperdm-fixtures/`. It is inert in release builds (guarded by BuildConfig.DEBUG).
 */
object FixtureServer {

    private const val FIXTURE_DIR = "hyperdm-fixtures"
    private var port: Int = -1
    private val ready = CountDownLatch(1)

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
        runCatching { ready.await() }
        return if (port > 0) pageUrl() else null
    }

    fun pageUrl(): String = "http://127.0.0.1:$port/test_page.html"

    private fun runServer(assets: AssetManager) {
        try {
            ServerSocket(0).use { socket ->
                port = socket.localPort
                ready.countDown()
                while (true) {
                    handle(socket.accept(), assets)
                }
            }
        } catch (_: Exception) {
            // Server stopped.
        }
    }

    private fun handle(client: Socket, assets: AssetManager) {
        client.use { s ->
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
            val requestLine = reader.readLine() ?: return
            val path = requestLine.split(" ").getOrNull(1)?.substringBefore('?') ?: "/"
            val assetPath = if (path == "/") "$FIXTURE_DIR/test_page.html" else "$FIXTURE_DIR$path"
            val bytes = runCatching {
                assets.open(assetPath).use { it.readBytes() }
            }.getOrNull()
            val out = s.getOutputStream()
            if (bytes == null) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
            } else {
                val contentType = contentTypeFor(assetPath)
                out.write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: $contentType\r\n" +
                        "Content-Length: ${bytes.size}\r\nAccess-Control-Allow-Origin: *\r\n\r\n")
                        .toByteArray(),
                )
                out.write(bytes)
            }
            out.flush()
        }
    }

    private fun contentTypeFor(path: String): String = when {
        path.endsWith(".html") -> "text/html; charset=utf-8"
        path.endsWith(".mp4") -> "video/mp4"
        path.endsWith(".webm") -> "video/webm"
        else -> "application/octet-stream"
    }
}