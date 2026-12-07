package com.hyperdm.downloads

/** The persisted lifecycle state of a download job. */
enum class DownloadState {
    QUEUED,
    HELD,
    RUNNING,
    PAUSED,
    RETRY_PENDING,
    FINALIZING,
    COMPLETED,
    FAILED,
    ACTION_REQUIRED,
    CANCELLED,
}

/**
 * A single persisted transfer. The job snapshots its source, destination, and the request headers
 * the authorized transfer needs. Cookies and other credentials stay in memory and are never stored.
 */
data class DownloadJob(
    val id: String,
    val url: String,
    val hostLabel: String,
    val fileName: String,
    val state: DownloadState,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val tempPath: String?,
    val publishedUri: String?,
    val destination: String?,
    val errorReason: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val tabId: String? = null,
    val documentId: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val referrer: String? = null,
)