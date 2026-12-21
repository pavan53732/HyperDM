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
        reconcile(checkpoint, file)
        val estimate = segmented.estimatedTotalBytes ?: -1L
        var downloaded = file.length()
        onProgress(downloaded, estimate)

        // Init segment first, at most once.
        segmented.initSegment?.let { init ->
            if (!checkpoint.hasInit()) {
                if (checkpoint.completedSegments().isNotEmpty()) {
                    // Media bytes are already appended, so the init segment can no longer go in
                    // front of them. Restart rather than produce a file with it at the end.
                    checkpoint.discard()
                    file.delete()
                }
                val attempt = fetchWithRetries(init.toRequest(), checkpoint.stagingFile(INIT_INDEX))
                if (!attempt.success) return attempt.toResult("the init segment")
                val end = appendStaging(file, checkpoint.stagingFile(INIT_INDEX))
                checkpoint.markInit(end)
                downloaded = file.length()
                onProgress(downloaded, estimate)
            }
        }

        val completed = checkpoint.completedSegments()
        segmented.requests.forEachIndexed { index, request ->
            if (index in completed) return@forEachIndexed
            val attempt = fetchWithRetries(request, checkpoint.stagingFile(index))
            if (!attempt.success) return attempt.toResult("segment ${index + 1} of ${segmented.requests.size}")
            val end = appendStaging(file, checkpoint.stagingFile(index))
            checkpoint.markSegment(index, end)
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

    /**
     * Trims the partial file back to the length the checkpoint recorded.
     *
     * Trailing bytes beyond it come from a partial append or a kill between appending a segment
     * and recording it; a resumed transfer would append a fresh copy after them and shift every
     * later segment. A file shorter than recorded is inconsistent, so its checkpoint and bytes
     * are discarded and the transfer restarts cleanly.
     */
    private fun reconcile(checkpoint: SegmentCheckpoint, file: File) {
        val recorded = checkpoint.recordedEnd() ?: return
        when {
            file.length() > recorded ->
                java.io.RandomAccessFile(file, "rw").use { it.setLength(recorded) }

            file.length() < recorded -> {
                checkpoint.discard()
                file.delete()
            }
        }
    }

    /** Appends [staging] to [file] and returns the new length; a failed append leaves no tail. */
    private fun appendStaging(file: File, staging: File): Long {
        // Append, never truncate: the partial file already holds the init segment and any
        // earlier segments (or a resumed base), and each segment was fetched into its own
        // staging file first. Overwriting here would discard everything but the last segment.
        val before = file.length()
        try {
            staging.inputStream().use { input ->
                java.io.FileOutputStream(file, true).use { output ->
                    input.copyTo(output)
                    // The bytes must be durable before the checkpoint records them.
                    output.fd.sync()
                }
            }
        } catch (failure: Throwable) {
            // A half-written segment is not in the checkpoint, so a retry would append the
            // whole segment again after the partial bytes.
            runCatching {
                java.io.RandomAccessFile(file, "rw").use { it.setLength(before) }
            }
            throw failure
        } finally {
            staging.delete()
        }
        return file.length()
    }

    private companion object {
        const val INIT_INDEX = -1
    }
}

/**
 * Sidecar checkpoint for segmented transfers: records which segments completed, the partial
 * file length after each one, and whether the init segment was fetched. The file lives next to
 * the partial file and survives process death.
 *
 * Entries after the optional `plan:` line are `init:<endOffset>` or `<index>:<endOffset>`. The
 * recorded end offset lets a resumed attempt truncate a tail that was appended without being
 * recorded (a kill between the two writes) or only partly appended. Legacy entries without an
 * offset (`init`, `0`) are still read.
 */
internal class SegmentCheckpoint(private val partial: File) {

    private val file: File get() = File(partial.path + ".segments")

    fun stagingFile(index: Int): File = File(partial.parentFile ?: File("."), partial.name + ".staging." + index)

    fun hasInit(): Boolean = read().any { it == INIT_MARKER || it.startsWith("$INIT_MARKER:") }

    fun completedSegments(): Set<Int> = read()
        .filterNot { it.startsWith(PLAN_PREFIX) || it == INIT_MARKER || it.startsWith("$INIT_MARKER:") }
        .mapNotNull { line -> line.substringBefore(':').toIntOrNull() }
        .toSet()

    /** True when at least one part of the transfer was appended and recorded. */
    fun hasProgress(): Boolean = hasInit() || completedSegments().isNotEmpty()

    /**
     * Partial-file length after the last recorded part, or null when the final entry has no
     * offset (an old checkpoint). Earlier legacy lines are harmless: offsets are absolute file
     * lengths, so the last recorded one still bounds everything appended before it.
     */
    fun recordedEnd(): Long? = read()
        .filterNot { it.startsWith(PLAN_PREFIX) }
        .lastOrNull()
        ?.substringAfter(':', "")
        ?.toLongOrNull()

    /** Drops the checkpoint, e.g. when it no longer matches the partial file. */
    fun discard() {
        file.delete()
    }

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

    fun markInit(endOffset: Long) = append("$INIT_MARKER:$endOffset")

    fun markSegment(index: Int, endOffset: Long) = append("$index:$endOffset")

    private fun read(): List<String> {
        if (!file.exists()) return emptyList()
        return runCatching {
            file.readLines().map { it.trim() }.filter { it.isNotEmpty() }
        }.getOrDefault(emptyList())
    }

    private fun append(line: String) {
        file.parentFile?.mkdirs()
        // Synced so a recorded segment is durable before its bytes are considered transferred.
        java.io.FileOutputStream(file, true).use { output ->
            output.write((line + "\n").toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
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
