package com.hyperdm.downloads

import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream

/**
 * Legacy sequential helper that downloads a list of pre-resolved HLS/DASH segments and
 * concatenates them into a single output file. Segment-level transfer only; no playlist parsing,
 * checkpointing, retry scheduling, or mux.
 *
 * Kept intentionally as a minimal sequential fallback API (no production callers remain in
 * `DownloadQueue`). All production segmented and manifest downloads use
 * [com.hyperdm.downloads.transfer.SegmentedExecutor] for parallel fetching, checkpointing, and
 * retry semantics.
 */
class HlsSegmentDownloader(private val http: HttpClient) {

    data class Segment(val uri: String, val headers: Map<String, String> = emptyMap(), val referrer: String? = null)

    suspend fun download(segments: List<Segment>, output: File, onProgress: (Long) -> Unit = {}): Boolean {
        if (segments.isEmpty()) return false
        output.parentFile?.mkdirs()
        val tmp = File(output.parentFile, "${output.name}.part")
        var total = 0L
        var lastReportedAt = 0L
        var lastReportedBytes = 0L

        fun report(force: Boolean) {
            val now = System.nanoTime() / 1_000_000L
            val due = force ||
                total - lastReportedBytes >= PROGRESS_MIN_BYTES ||
                now - lastReportedAt >= PROGRESS_MIN_INTERVAL_MS
            if (!due) return
            lastReportedAt = now
            lastReportedBytes = total
            onProgress(total)
        }

        FileOutputStream(tmp, false).use { out ->
            for (seg in segments) {
                val ctx = RequestContext(seg.uri, seg.headers, referrer = seg.referrer)
                val ok = http.withTransferResponse(ctx) { response: Response ->
                    if (response.code !in 200..299) return@withTransferResponse false
                    val body = response.body ?: return@withTransferResponse false
                    body.byteStream().use { input ->
                        val buf = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            total += n
                            report(force = false)
                        }
                    }
                    true
                }
                if (!ok) return false
            }
        }
        report(force = true)
        return tmp.renameTo(output)
    }

    private companion object {
        const val COPY_BUFFER_BYTES = 64 * 1024
        const val PROGRESS_MIN_INTERVAL_MS = 150L
        const val PROGRESS_MIN_BYTES = 256L * 1024L
    }
}
