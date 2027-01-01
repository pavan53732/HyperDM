package com.hyperdm.app.features.savedpages

import com.hyperdm.app.di.PendingSavedPageHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** One-shot request from the browser to archive the current page (HTML or PDF). */
data class PendingSavedPageRequest(
    val title: String,
    val url: String,
    val html: String,
    val asPdf: Boolean,
)

/**
 * State now lives in [PendingSavedPageHolder]; this object is a source-compatible facade kept for
 * existing call sites.
 */
object PendingSavedPage {

    @Volatile
    internal var holder: PendingSavedPageHolder = PendingSavedPageHolder()

    val request: StateFlow<PendingSavedPageRequest?> get() = holder.request

    fun set(request: PendingSavedPageRequest?) = holder.set(request)

    fun consume(): PendingSavedPageRequest? = holder.consume()

    internal fun resetForTest() {
        holder = PendingSavedPageHolder()
    }
}

/**
 * Best-effort HTML fetch for "Save page". http(s) only, bounded size and timeouts, never logged.
 * Pages that require the live session (e.g. authenticated DOM) are not captured.
 */
object PageArchiveFetcher {
    private const val MAX_BYTES = 4 * 1024 * 1024
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000

    suspend fun fetchHtml(url: String): String? = withContext(Dispatchers.IO) {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return@withContext null
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("Accept", "text/html,application/xhtml+xml")
            }
            if (connection.responseCode !in 200..299) return@withContext null
            val bytes = connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (total < MAX_BYTES) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    val keep = minOf(read, MAX_BYTES - total)
                    out.write(buffer, 0, keep)
                    total += keep
                }
                out.toByteArray()
            }
            val text = bytes.toString(Charsets.UTF_8)
            Regex("<body[^>]*>([\\s\\S]*?)</body>", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1) ?: text
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }
}
