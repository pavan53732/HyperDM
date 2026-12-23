package com.hyperdm.downloads

/**
 * Rate limiter helper for per-download speed limits (KiB/s). Pure, JVM-testable.
 * [limitKbps] <= 0 means unlimited.
 */
object Throttle {
    fun delayMsForBytes(bytes: Long, limitKbps: Int): Long {
        if (limitKbps <= 0 || bytes <= 0) return 0L
        val bytesPerSecond = limitKbps.toLong() * 1024L
        val ms = (bytes * 1000L) / bytesPerSecond
        return ms.coerceAtLeast(0L)
    }
}
