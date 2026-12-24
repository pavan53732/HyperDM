package com.hyperdm.app.features.downloadmanager

import com.hyperdm.downloads.DownloadState
import java.io.InputStream
import java.security.MessageDigest

class DownloadFileDigest(private val open: (String) -> InputStream?) {
    fun sha256(publishedUri: String): String? = try {
        val input = open(publishedUri)
        if (input == null) null else input.use { stream ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
            digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        }
    } catch (_: Exception) {
        null
    }
}

data class DownloadMetricValue(val activeMs: Long, val averageBytesPerSecond: Long)

/** Call for every state transition. In-memory session metrics are explicitly not persisted. */
class DownloadMetrics private constructor(
    private val samples: Map<String, Sample>,
    private val accumulated: Map<String, Long>,
    private val totals: Map<String, Long>,
) {
    constructor() : this(emptyMap(), emptyMap(), emptyMap())

    fun sample(id: String, state: DownloadState, atMs: Long, bytes: Long): DownloadMetrics {
        val old = samples[id] ?: Sample(state, atMs, bytes)
        val active = (accumulated[id] ?: 0) +
            if (old.state == DownloadState.RUNNING) (atMs - old.atMs).coerceAtLeast(0) else 0
        return DownloadMetrics(
            samples + (id to Sample(state, atMs, bytes)),
            accumulated + (id to active),
            totals + (id to maxOf(totals[id] ?: 0, bytes.coerceAtLeast(0))),
        )
    }

    fun forJob(id: String): DownloadMetricValue {
        val active = accumulated[id] ?: 0
        val bytes = totals[id] ?: 0
        return DownloadMetricValue(active, if (active > 0) bytes * 1_000 / active else 0)
    }

    private data class Sample(val state: DownloadState, val atMs: Long, val bytes: Long)
}
