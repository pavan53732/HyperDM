package com.hyperdm.downloads.transfer

import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.TransferResult
import java.io.File

/**
 * Executes one transfer plan into the job's partial file. The queue owns scheduling, state
 * transitions, publication, and retry orchestration; an executor performs a single coherent
 * attempt (which may itself compose several HTTP requests, e.g. segments).
 *
 * [onProgress] reports (downloadedBytes, totalBytes); total may be -1 when unknown. The file
 * may already contain bytes from a previous interrupted attempt (resume/checkpoint).
 */
interface TransferExecutor {
    suspend fun execute(
        plan: TransferPlan,
        job: DownloadJob,
        file: File,
        onProgress: suspend (downloaded: Long, total: Long) -> Unit,
    ): TransferResult
}
