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
        // The verified path drives the request from the job (headers, referrer, options), but the
        // plan's URL wins when it differs: the plan was built from the resolved source, so its
        // URL is the one the transfer must fetch.
        val effectiveJob = if (job.url == direct.url) job else job.copy(url = direct.url)
        return transfer.run(effectiveJob, file, onProgress)
    }
}
