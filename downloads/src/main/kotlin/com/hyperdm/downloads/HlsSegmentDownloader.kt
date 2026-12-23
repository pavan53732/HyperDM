package com.hyperdm.downloads

import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream

/**
 * Downloads a list of HLS/DASH segments (already resolved by the caller) and concatenates
 * them into a single output file. Segment-level transfer only; no playlist parsing or mux.
 */
class HlsSegmentDownloader(private val http: HttpClient) {

    data class Segment(val uri: String, val headers: Map<String, String> = emptyMap(), val referrer: String? = null)

    suspend fun download(segments: List<Segment>, output: File, onProgress: (Long) -> Unit = {}): Boolean {
        if (segments.isEmpty()) return false
        output.parentFile?.mkdirs()
        val tmp = File(output.parentFile, "${output.name}.part")
        var total = 0L
        FileOutputStream(tmp, false).use { out ->
            for (seg in segments) {
                val ctx = RequestContext(seg.uri, seg.headers, referrer = seg.referrer)
                val ok = http.withTransferResponse(ctx) { response: Response ->
                    if (response.code !in 200..299) return@withTransferResponse false
                    val body = response.body ?: return@withTransferResponse false
                    body.byteStream().use { input ->
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            total += n
                            onProgress(total)
                        }
                    }
                    true
                }
                if (!ok) return false
            }
        }
        return tmp.renameTo(output)
    }
}
