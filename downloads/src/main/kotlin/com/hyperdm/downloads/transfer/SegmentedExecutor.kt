package com.hyperdm.downloads.transfer

import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.TransferResult
import kotlinx.coroutines.delay
import java.io.File

/**
 * Executes a [SegmentedTransferPlan] (HLS/DASH) in playlist order.
 *
 * Each segment is fetched into a staging file first and appended to the partial file only after
 * it arrives intact; completion is recorded per segment in a sidecar checkpoint so an
 * interrupted transfer resumes without re-fetching completed segments. Transient segment
 * failures retry with bounded backoff; action-required failures abort the whole transfer.
 */
class SegmentedExecutor(
    private val fetcher: SegmentFetcher,
    private val retryPolicy: RetryPolicy = RetryPolicy(),
    private val scheduler: RetryScheduler = RetryScheduler(retryPolicy),
) : TransferExecutor {

    override suspend fun execute(
        plan: TransferPlan,
        job: DownloadJob,
        file: File,
        onProgress: suspend (downloaded: Long, total: Long) -> Unit,
    ): TransferResult {
        val segmented = plan as? SegmentedTransferPlan ?: return TransferResult.Failed("Unsupported transfer plan")
        val checkpoint = SegmentCheckpoint(file)
        val estimate = segmented.estimatedTotalBytes ?: -1L
        var downloaded = file.length()
        onProgress(downloaded, estimate)

        // Init segment first, at most once.
        segmented.initSegment?.let { init ->
            if (!checkpoint.hasInit()) {
                val attempt = fetchWithRetries(init.toRequest(), checkpoint.stagingFile(INIT_INDEX))
                if (!attempt.success) return attempt.toResult()
                appendStaging(file, checkpoint.stagingFile(INIT_INDEX))
                checkpoint.markInit()
                downloaded = file.length()
                onProgress(downloaded, estimate)
            }
        }

        val completed = checkpoint.completedSegments()
        segmented.requests.forEachIndexed { index, request ->
            if (index in completed) return@forEachIndexed
            val attempt = fetchWithRetries(request, checkpoint.stagingFile(index))
            if (!attempt.success) return attempt.toResult()
            appendStaging(file, checkpoint.stagingFile(index))
            checkpoint.markSegment(index)
            downloaded = file.length()
            onProgress(downloaded, estimate)
        }

        return if (downloaded > 0) TransferResult.Completed(downloaded)
        else TransferResult.Failed("The server delivered an empty file")
    }

    private fun InitSegmentRequest.toRequest() = SegmentRequest(uri, byteRangeOffset, byteRangeLength)

    private data class SegmentAttempt(
        val success: Boolean,
        val failureClass: FailureClass? = null,
        val message: String = "",
    ) {
        fun toResult(): TransferResult = when (failureClass) {
            FailureClass.ACTION_REQUIRED -> TransferResult.ActionRequired(
                "The source refused access. Reopen the page and detect the video again.",
            )
            FailureClass.TRANSIENT -> TransferResult.Failed("Transient transfer failure: $message")
            else -> TransferResult.Failed("The server refused a segment request: $message")
        }
    }

    private suspend fun fetchWithRetries(request: SegmentRequest, staging: File): SegmentAttempt {
        var attempt = 0
        while (true) {
            attempt++
            val outcome = fetcher.fetch(request, staging)
            if (outcome.success) return SegmentAttempt(true)
            val cls = outcome.failureClass ?: FailureClass.PERMANENT
            // RetryScheduler.shouldRetry counts attempts already completed *before* the next one
            // (0 before the first attempt). The just-failed attempt is #attempt, so only
            // `attempt - 1` failures have been consumed; the retry would be attempt #attempt + 1.
            if (!scheduler.shouldRetry(attempt - 1, cls)) {
                return SegmentAttempt(false, cls, "segment fetch failed after $attempt attempt(s)")
            }
            delay(scheduler.delayMs(attempt + 1))
        }
    }

    private fun appendStaging(file: File, staging: File) {
        // Append, never truncate: the partial file already holds the init segment and any
        // earlier segments (or a resumed base), and each segment was fetched into its own
        // staging file first. Overwriting here would discard everything but the last segment.
        staging.inputStream().use { input ->
            java.io.FileOutputStream(file, true).use { output -> input.copyTo(output) }
        }
        staging.delete()
    }

    private companion object {
        const val INIT_INDEX = -1
    }
}

/**
 * Sidecar checkpoint for segmented transfers: records which segments completed and whether the
 * init segment was fetched. The file lives next to the partial file and survives process death.
 */
internal class SegmentCheckpoint(private val partial: File) {

    private val file: File get() = File(partial.path + ".segments")

    fun stagingFile(index: Int): File = File(partial.parentFile ?: File("."), partial.name + ".staging." + index)

    fun hasInit(): Boolean = read().contains(INIT_MARKER)

    fun completedSegments(): Set<Int> = read().mapNotNull { line -> line.toIntOrNull() }.toSet()

    fun markInit() = append(INIT_MARKER)

    fun markSegment(index: Int) = append(index.toString())

    private fun read(): List<String> {
        if (!file.exists()) return emptyList()
        return runCatching {
            file.readLines().map { it.trim() }.filter { it.isNotEmpty() }
        }.getOrDefault(emptyList())
    }

    private fun append(line: String) {
        file.parentFile?.mkdirs()
        file.appendText(line + "\n")
    }

    private companion object {
        const val INIT_MARKER = "init"
    }
}
