package com.hyperdm.downloads

/**
 * Derived statistics for the Download properties sheet (2.9.11): active time and average
 * speed, computed from the persisted job timestamps and byte counters. Pure and JVM-testable.
 */
object DownloadMetrics {

    /** Terminal states stop the clock at [DownloadJob.updatedAt]. */
    private val TERMINAL = setOf(
        DownloadState.COMPLETED,
        DownloadState.FAILED,
        DownloadState.CANCELLED,
        DownloadState.ACTION_REQUIRED,
    )

    /** Active time of [job] in milliseconds; never negative. */
    fun activeMillis(job: DownloadJob, now: Long): Long {
        val end = if (job.state in TERMINAL) job.updatedAt else maxOf(now, job.updatedAt)
        return (end - job.createdAt).coerceAtLeast(0L)
    }

    /**
     * Average bytes per second over the active time, using the full size when known and the
     * downloaded bytes otherwise. Null when the active time or the byte count is zero.
     */
    fun averageBytesPerSecond(job: DownloadJob, now: Long): Long? {
        val active = activeMillis(job, now)
        if (active <= 0L) return null
        val bytes = if (job.totalBytes > 0 && job.state == DownloadState.COMPLETED) {
            job.totalBytes
        } else if (job.downloadedBytes > 0) {
            job.downloadedBytes
        } else {
            job.totalBytes
        }
        if (bytes <= 0L) return null
        return bytes * 1000L / active
    }
}
