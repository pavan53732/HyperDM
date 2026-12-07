package com.hyperdm.downloads.transfer

import com.hyperdm.downloads.DirectTransfer
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.TransferResult
import java.io.File

/**
 * Executes a [DirectFilePlan] through the verified direct-download path ([DirectTransfer]),
 * preserving its resume/validator behavior unchanged.
 */
class DirectFileExecutor(
    private val transfer: DirectTransfer,
) : TransferExecutor {

    override suspend fun execute(
        plan: TransferPlan,
        job: DownloadJob,
        file: File,
        onProgress: suspend (downloaded: Long, total: Long) -> Unit,
    ): TransferResult {
        val direct = plan as? DirectFilePlan ?: return TransferResult.Failed("Unsupported transfer plan")
        // The verified path drives the request entirely from the job (URL, headers, referrer).
        // DirectFilePlan.url is expected to equal job.url; when they differ, prefer the job's
        // URL for the request but keep the plan's expected size for progress reporting.
        val effectiveJob = if (job.url == direct.url) job else job.copy(url = direct.url)
        return transfer.run(effectiveJob, file, onProgress)
    }
}
