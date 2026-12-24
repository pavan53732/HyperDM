package com.hyperdm.downloads.transport

import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import java.net.URI

enum class SystemSourceKind { DIRECT_FILE, MANIFEST_FRAGMENT }

enum class SystemTransportIneligibility {
    MANIFEST_CONTENT,
    ZERO_OR_UNKNOWN_CONTENT_LENGTH,
    UNSUPPORTED_URL,
    UNSAFE_FILE_NAME,
    UNSUPPORTED_DESTINATION,
    JOB_NOT_STARTABLE,
}

/** Sanitized lifecycle information. URL, headers, referrer and cookies never enter status objects. */
sealed interface SystemTransportDecision {
    data class Eligible(val request: SystemDownloadRequest) : SystemTransportDecision
    data class Ineligible(val reason: SystemTransportIneligibility) : SystemTransportDecision
}

/** One-time Android DownloadManager request. This is handed to the OS, never logged. */
data class SystemDownloadRequest(
    val jobId: String,
    val url: String,
    val fileName: String,
    val contentLengthBytes: Long,
    val headers: Map<String, String> = emptyMap(),
    val referrer: String? = null,
    val mimeType: String? = null,
    val wifiOnly: Boolean = false,
)

data class SystemDownloadStatus(
    val jobId: String,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val state: SystemTransferState,
    /** Platform reason code, not arbitrary platform text which may contain private URLs. */
    val platformReason: Int? = null,
)

enum class SystemTransferState { PENDING, RUNNING, PAUSED, COMPLETED, FAILED, CANCELLED, MISSING }

sealed interface SystemTransportResult {
    data class Submitted(val platformId: Long) : SystemTransportResult
    data class Ineligible(val reason: SystemTransportIneligibility) : SystemTransportResult, Failure
    data object DevicePolicyFailure : SystemTransportResult, Failure
    data object QueueWriteFailure : SystemTransportResult, Failure
    sealed interface Failure : SystemTransportResult
}

/** Contract for app DI and queue routing; normal transfers remain in DownloadQueue. */
interface SystemDownloadTransport {
    suspend fun submit(request: SystemDownloadRequest): SystemTransportResult
    suspend fun status(jobId: String): SystemDownloadStatus
    suspend fun cancel(jobId: String): Boolean
    /** Explicit user action; false when neither app nor OS can open the saved item. */
    suspend fun openSavedDownload(jobId: String): Boolean
}

/** Adapts existing job fields, without adding system IDs or engine state to DownloadJob. */
object SystemDownloadPolicy {
    fun adapt(
        job: DownloadJob,
        sourceKind: SystemSourceKind = SystemSourceKind.DIRECT_FILE,
        mimeType: String?,
        wifiOnly: Boolean = false,
    ): SystemTransportDecision {
        val path = try { URI(job.url).path?.lowercase().orEmpty() } catch (_: Exception) { "" }
        val kind = if (path.endsWith(".m3u8") || path.endsWith(".mpd") ||
            job.url.contains(com.hyperdm.downloads.MANIFEST_VARIANT_MARKER)
        ) SystemSourceKind.MANIFEST_FRAGMENT else sourceKind
        if (kind != SystemSourceKind.DIRECT_FILE) {
            return SystemTransportDecision.Ineligible(SystemTransportIneligibility.MANIFEST_CONTENT)
        }
        if (job.totalBytes <= 0) {
            return SystemTransportDecision.Ineligible(
                SystemTransportIneligibility.ZERO_OR_UNKNOWN_CONTENT_LENGTH,
            )
        }
        val uri = try {
            URI(job.url)
        } catch (_: Exception) {
            return SystemTransportDecision.Ineligible(SystemTransportIneligibility.UNSUPPORTED_URL)
        }
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrBlank() ||
            !uri.userInfo.isNullOrEmpty() || uri.fragment != null
        ) {
            return SystemTransportDecision.Ineligible(SystemTransportIneligibility.UNSUPPORTED_URL)
        }
        if (job.destination != null) {
            return SystemTransportDecision.Ineligible(SystemTransportIneligibility.UNSUPPORTED_DESTINATION)
        }
        if (job.fileName.isBlank() || job.fileName.length > 255 ||
            job.fileName in setOf(".", "..") || job.fileName.any {
            it == '/' || it == '\\' || it == ':' || it == '*' || it == '?' || it == '"' ||
                it == '<' || it == '>' || it == '|' || it.isISOControl()
        } || job.fileName.startsWith('.') || job.fileName.endsWith('.') || job.fileName.endsWith(' ')
        ) {
            return SystemTransportDecision.Ineligible(SystemTransportIneligibility.UNSAFE_FILE_NAME)
        }
        if (job.state != DownloadState.QUEUED || job.options.conflictAction ==
            com.hyperdm.downloads.DuplicateConflictAction.OVERWRITE
        ) {
            return SystemTransportDecision.Ineligible(SystemTransportIneligibility.JOB_NOT_STARTABLE)
        }
        return SystemTransportDecision.Eligible(
            SystemDownloadRequest(
                jobId = job.id,
                url = job.url,
                fileName = job.fileName,
                contentLengthBytes = job.totalBytes,
                headers = job.headers.toMap(),
                referrer = job.referrer,
                mimeType = mimeType?.takeIf { VALID_MIME.matches(it) },
                wifiOnly = wifiOnly,
            ),
        )
    }

    private val VALID_MIME = Regex("[\\p{Alnum}!#$&^_.+-]+/[\\p{Alnum}!#$&^_.+-]+")
}
