package com.hyperdm.app.features.scheduler

import com.hyperdm.downloads.DownloadJob
import kotlinx.coroutines.CancellationException

data class CompletionAutomationOptions(
    val renameTo: String? = null,
    val moveToTreeUri: String? = null,
    val removeLink: Boolean = false,
)

interface CompletionFileOperations {
    suspend fun rename(job: DownloadJob, newName: String): DownloadJob
    suspend fun move(job: DownloadJob, treeUri: String): DownloadJob
}

/** Only a completed, published download can enter completion automation. */
class CompletionAutomation(
    private val operations: CompletionFileOperations,
    private val save: suspend (DownloadJob) -> Unit,
    private val remove: suspend (String) -> Unit,
) {
    suspend fun apply(job: DownloadJob, options: CompletionAutomationOptions): CompletionResult {
        if (job.state != com.hyperdm.downloads.DownloadState.COMPLETED || job.publishedUri == null) {
            return CompletionResult.NotReady
        }
        var current = job
        try {
            options.renameTo?.takeIf { it.isNotBlank() && it != current.fileName }?.let {
                current = operations.rename(current, it)
            }
            options.moveToTreeUri?.takeIf { it.isNotBlank() }?.let {
                current = operations.move(current, it)
            }
            if (current != job) save(current)
            if (options.removeLink) remove(job.id)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            return CompletionResult.RetainedForRetry
        }
        return CompletionResult.Completed
    }
}

enum class CompletionResult { Completed, RetainedForRetry, NotReady }
