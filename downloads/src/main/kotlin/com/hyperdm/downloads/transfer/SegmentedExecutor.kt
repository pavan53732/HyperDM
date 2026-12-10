package com.hyperdm.downloads.transfer

import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.TransferResult
import kotlinx.coroutines.delay
import java.io.File

/**
 * Executes a [SegmentedTransferPlan] in order: HLS/DASH playlists and byte-range parts of a
 * single file alike.
 *
 * Each segment is fetched into a staging file first and appended to the partial file only after
 * it arrives intact; completion is recorded per segment in a sidecar checkpoint so an
 * interrupted transfer resumes without re-fetching completed segments. Transient segment
 * failures retry with bounded backoff; action-required failures abort the whole transfer. A
 * failure that proves the server cannot serve ranges (HTTP 200 to a ranged request, or 416) is
 * reported on the result so the caller can fall back to a single stream.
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
                if (!attempt.success) return attempt.toResult("the init segment")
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
            if (!attempt.success) return attempt.toResult("segment ${index + 1} of ${segmented.requests.size}")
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
        val rangeUnsupported: Boolean = false,
        val rangeNotSatisfiable: Boolean = false,
    ) {
        fun toResult(position: String): TransferResult = when (failureClass) {
            FailureClass.ACTION_REQUIRED -> TransferResult.ActionRequired(
                "The source refused access. Reopen the page and detect the video again.",
            )
            FailureClass.TRANSIENT -> TransferResult.Failed(
                "Transient transfer failure at $position: $message",
                retryable = true,
            )
            else -> TransferResult.Failed(
                "The server refused $position: $message",
                rangeUnsupported = rangeUnsupported,
                rangeNotSatisfiable = rangeNotSatisfiable,
            )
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
                return SegmentAttempt(
                    success = false,
                    failureClass = cls,
                    message = "segment fetch failed after $attempt attempt(s)",
                    rangeUnsupported = outcome.rangeUnsupported,
                    rangeNotSatisfiable = outcome.rangeNotSatisfiable,
                )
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

    /** True when at least one part of the transfer was appended and recorded. */
    fun hasProgress(): Boolean = hasInit() || completedSegments().isNotEmpty()

    /**
     * Identity of the plan that produced this checkpoint (total size / requested parts). A
     * resumed attempt whose plan differs must not trust the recorded indices.
     */
    fun planSignature(): String? = read()
        .firstOrNull { it.startsWith(PLAN_PREFIX) }
        ?.removePrefix(PLAN_PREFIX)

    fun markPlan(signature: String) {
        if (planSignature() == null) append(PLAN_PREFIX + signature)
    }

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

    companion object {
        private const val INIT_MARKER = "init"
        private const val PLAN_PREFIX = "plan:"

        /** Staging files written next to [partial] by an interrupted segmented attempt. */
        fun stagingFiles(partial: File): List<File> {
            val dir = partial.parentFile ?: File(".")
            val prefix = partial.name + ".staging."
            return dir.listFiles { file -> file.name.startsWith(prefix) }?.toList().orEmpty()
        }
    }
}
