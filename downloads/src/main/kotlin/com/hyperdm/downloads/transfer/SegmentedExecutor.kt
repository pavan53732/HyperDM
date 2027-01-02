package com.hyperdm.downloads.transfer

import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.TransferResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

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
 *
 * Segments are fetched concurrently, at most [maxConcurrency] at a time. Appends stay in index
 * order, so the partial file and its checkpoint are laid out exactly as a sequential run would
 * leave them; byte-range plans write each part at its own offset instead.
 */
class SegmentedExecutor(
    private val fetcher: SegmentFetcher,
    private val retryPolicy: RetryPolicy = RetryPolicy(),
    private val scheduler: RetryScheduler = RetryScheduler(retryPolicy),
    private val maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY,
    /**
     * Optional process-wide budget shared by every executor. A permit is held only while a
     * segment is actually being fetched, so the number of simultaneous network reads stays
     * bounded even when several jobs each run their own worker pool.
     */
    private val globalSemaphore: Semaphore? = null,
) : TransferExecutor {

    override suspend fun execute(
        plan: TransferPlan,
        job: DownloadJob,
        file: File,
        onProgress: suspend (downloaded: Long, total: Long) -> Unit,
    ): TransferResult {
        val checkpoint = SegmentCheckpoint(file)
        return try {
            executeInternal(plan, job, file, checkpoint, onProgress)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            // Disk-full, permission and other I/O faults must surface as a result, not escape.
            TransferResult.Failed(failure.message ?: "transfer I/O error", retryable = false)
        } finally {
            // Checkpoint writes are batched; make the recorded segments durable before returning.
            runCatching { checkpoint.flush() }
        }
    }

    private suspend fun executeInternal(
        plan: TransferPlan,
        job: DownloadJob,
        file: File,
        checkpoint: SegmentCheckpoint,
        onProgress: suspend (downloaded: Long, total: Long) -> Unit,
    ): TransferResult {
        val segmented = plan as? SegmentedTransferPlan ?: return TransferResult.Failed("Unsupported transfer plan")
        val signature = planSignature(segmented)
        withContext(Dispatchers.IO) {
            // A checkpoint from a different plan would point its indices at other bytes.
            val recorded = checkpoint.planSignature()
            if (recorded != null && recorded != signature) checkpoint.discard()
            reconcile(checkpoint, file)
            checkpoint.markPlan(signature)
        }
        val estimate = segmented.estimatedTotalBytes ?: -1L
        val progress = ProgressThrottle(onProgress)
        // A byte-range partial file is sparse: its length reaches the full size as soon as the
        // highest part lands, so the committed bytes are the only honest starting point.
        val byteRange = segmented.initSegment == null &&
            segmented.requests.all { it.byteRangeOffset != null && it.byteRangeLength != null }
        val initialDownloaded = if (byteRange) {
            checkpoint.completedSegments()
                .sumOf { segmented.requests.getOrNull(it)?.byteRangeLength ?: 0L }
        } else {
            file.length()
        }
        progress.report(initialDownloaded, estimate, force = true)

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
                val end = withContext(Dispatchers.IO) {
                    val appended = appendStaging(file, checkpoint.stagingFile(INIT_INDEX))
                    checkpoint.markInit(appended)
                    appended
                }
                progress.report(end, estimate, force = true)
            }
        }

        val completed = checkpoint.completedSegments()
        val pending = segmented.requests.indices.filter { it !in completed }
        return when (val phase = transferSegments(segmented, pending, completed, checkpoint, file, estimate, progress)) {
            is SegmentPhase.Failed -> phase.attempt.toResult(
                "segment ${phase.index + 1} of ${segmented.requests.size}",
            )

            is SegmentPhase.Done -> {
                progress.report(phase.downloaded, estimate, force = true)
                if (phase.downloaded > 0) TransferResult.Completed(phase.downloaded)
                else TransferResult.Failed("The server delivered an empty file")
            }
        }
    }

    private sealed interface SegmentPhase {
        data class Done(val downloaded: Long) : SegmentPhase
        data class Failed(val index: Int, val attempt: SegmentAttempt) : SegmentPhase
    }

    /** Thrown by a worker so the scope cancels its siblings; never escapes [execute]. */
    private class SegmentFailure(val index: Int, val attempt: SegmentAttempt) : Exception()

    /**
     * Fetches [pending] segments, at most [maxConcurrency] at a time.
     *
     * The first pending segment runs alone: a source that cannot serve anything fails before any
     * worker is spawned, and a resumed transfer validates the plan before fanning out. The rest
     * are fetched concurrently into their own staging files. Appends stay in index order (each
     * worker waits for its predecessor's commit) so the partial file and its checkpoint keep the
     * layout a sequential run would produce; byte-range plans have no ordering requirement, so
     * their parts are written straight to their offsets instead.
     */
    private suspend fun transferSegments(
        segmented: SegmentedTransferPlan,
        pending: List<Int>,
        completed: Set<Int>,
        checkpoint: SegmentCheckpoint,
        file: File,
        estimate: Long,
        progress: ProgressThrottle,
    ): SegmentPhase {
        val byteRange = segmented.initSegment == null &&
            segmented.requests.all { it.byteRangeOffset != null && it.byteRangeLength != null }
        if (byteRange) {
            val baseline = completed.sumOf { segmented.requests.getOrNull(it)?.byteRangeLength ?: 0L }
            val committer = ByteRangeCommitter(file, checkpoint, baseline)
            return transferByteRangeSegments(segmented, pending, committer, checkpoint, estimate, progress)
        }
        val committer: SegmentCommitter = AppendCommitter(file, checkpoint)
        if (pending.isEmpty()) return SegmentPhase.Done(committer.downloaded())

        val first = pending.first()
        val firstAttempt = fetchWithRetries(segmented.requests[first], checkpoint.stagingFile(first))
        if (!firstAttempt.success) return SegmentPhase.Failed(first, firstAttempt)
        try {
            committer.commit(first, segmented.requests[first], checkpoint.stagingFile(first))
        } catch (failure: SegmentFailure) {
            return SegmentPhase.Failed(failure.index, failure.attempt)
        }
        progress.report(committer.downloaded(), estimate)

        val rest = pending.drop(1)
        if (rest.isEmpty()) return SegmentPhase.Done(committer.downloaded())

        // Each worker commits only after its predecessor, so the file stays in index order.
        val gates = pending.associateWith { CompletableDeferred<Unit>() }
        gates.getValue(first).complete(Unit)
        val predecessor = pending.zipWithNext().associate { (a, b) -> b to a }
        val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))

        val failure = try {
            coroutineScope {
                rest.forEach { index ->
                    async {
                        val attempt = withFetchPermit(semaphore) {
                            fetchWithRetries(
                                segmented.requests[index],
                                checkpoint.stagingFile(index),
                            )
                        }
                        if (!attempt.success) throw SegmentFailure(index, attempt)
                        if (!byteRange && index != first) {
                            gates.getValue(predecessor.getValue(index)).await()
                        }
                        committer.commit(index, segmented.requests[index], checkpoint.stagingFile(index))
                        gates.getValue(index).complete(Unit)
                        progress.report(committer.downloaded(), estimate)
                    }
                }
            }
            null
        } catch (failure: SegmentFailure) {
            failure
        }

        return if (failure == null) SegmentPhase.Done(committer.downloaded())
        else SegmentPhase.Failed(failure.index, failure.attempt)
    }

    /**
     * One unit of byte-range work: a whole pending segment ([partCount] == 1) or one of several
     * sub-ranges of it. [parentIndex] is the index recorded in the checkpoint; it is marked
     * complete only once every part of it has been written.
     */
    private data class ByteRangeWork(
        val parentIndex: Int,
        val offset: Long,
        val length: Long,
        val partIndex: Int,
        val partCount: Int,
    ) {
        val isSplit: Boolean get() = partCount > 1
    }

    /**
     * Fetches byte-range parts, splitting oversized ones so the worker pool stays busy.
     *
     * The first work item runs alone, so a source that cannot serve ranges fails before any
     * worker is spawned. Parts are written straight to their own offsets, so they may complete
     * in any order; a parent segment is recorded in the checkpoint only once all of its parts
     * are on disk, which keeps resume behaviour identical to an unsplit run.
     */
    private suspend fun transferByteRangeSegments(
        segmented: SegmentedTransferPlan,
        pending: List<Int>,
        committer: ByteRangeCommitter,
        checkpoint: SegmentCheckpoint,
        estimate: Long,
        progress: ProgressThrottle,
    ): SegmentPhase {
        if (pending.isEmpty()) return SegmentPhase.Done(committer.downloaded())
        val work = planByteRangeWork(segmented, pending, maxConcurrency)
        // Declare the part count per parent before any commit can complete a parent.
        work.groupBy { it.parentIndex }.forEach { (index, parts) ->
            committer.expectParts(index, parts.size, segmented.requests[index])
        }

        val first = work.first()
        val firstStaging = stagingFor(checkpoint, first)
        val firstAttempt = fetchWithRetries(requestFor(segmented, first), firstStaging)
        if (!firstAttempt.success) return SegmentPhase.Failed(first.parentIndex, firstAttempt)
        try {
            committer.commitPart(first, firstStaging)
        } catch (failure: SegmentFailure) {
            return SegmentPhase.Failed(failure.index, failure.attempt)
        }
        progress.report(committer.downloaded(), estimate)

        val rest = work.drop(1)
        if (rest.isEmpty()) return SegmentPhase.Done(committer.downloaded())

        val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))
        val failure = try {
            coroutineScope {
                rest.forEach { item ->
                    async {
                        val staging = stagingFor(checkpoint, item)
                        val attempt = withFetchPermit(semaphore) {
                            fetchWithRetries(requestFor(segmented, item), staging)
                        }
                        if (!attempt.success) throw SegmentFailure(item.parentIndex, attempt)
                        committer.commitPart(item, staging)
                        progress.report(committer.downloaded(), estimate)
                    }
                }
            }
            null
        } catch (failure: SegmentFailure) {
            failure
        }

        return if (failure == null) SegmentPhase.Done(committer.downloaded())
        else SegmentPhase.Failed(failure.index, failure.attempt)
    }

    /** The request for one work item: the parent's URI with the sub-range's offset and length. */
    private fun requestFor(plan: SegmentedTransferPlan, work: ByteRangeWork): SegmentRequest {
        val parent = plan.requests[work.parentIndex]
        return if (!work.isSplit) parent
        else SegmentRequest(parent.uri, work.offset, work.length)
    }

    /** Staging file for [work]; split parts get their own file next to the parent's. */
    private fun stagingFor(checkpoint: SegmentCheckpoint, work: ByteRangeWork): File {
        val base = checkpoint.stagingFile(work.parentIndex)
        if (!work.isSplit) return base
        return File(base.parentFile ?: File("."), base.name + ".p" + work.partIndex)
    }

    /**
     * Splits oversized pending byte-range requests into sub-ranges so a few large parts still
     * saturate [maxConcurrency] workers.
     *
     * Splitting only kicks in when there is spare parallelism ([pending] is smaller than
     * [maxConcurrency]) or when a part is at least [MIN_TAIL_SPLIT_BYTES] long. Parts never go
     * below [MIN_TAIL_SPLIT_BYTES], and the total number of work items is capped at
     * [maxConcurrency] * 2 so the extra tasks stay bounded.
     */
    private fun planByteRangeWork(
        segmented: SegmentedTransferPlan,
        pending: List<Int>,
        maxConcurrency: Int,
    ): List<ByteRangeWork> {
        val whole = pending.map { index ->
            val request = segmented.requests[index]
            ByteRangeWork(
                parentIndex = index,
                offset = request.byteRangeOffset ?: 0L,
                length = request.byteRangeLength ?: 0L,
                partIndex = 0,
                partCount = 1,
            )
        }
        val concurrency = maxConcurrency.coerceAtLeast(1)
        if (concurrency <= 1) return whole
        val oversized = whole.any { it.length >= MIN_TAIL_SPLIT_BYTES }
        if (pending.size >= concurrency && !oversized) return whole

        val budget = (concurrency * 2).coerceAtLeast(pending.size)
        var spare = budget - pending.size
        val parts = pending.associateWith { 1 }.toMutableMap()
        // Give the extra parts to the largest requests first: they are the ones that would
        // otherwise leave a worker idle for the longest.
        val candidates = whole
            .filter { it.length >= MIN_TAIL_SPLIT_BYTES }
            .sortedByDescending { it.length }
        for (candidate in candidates) {
            if (spare <= 0) break
            val maxParts = (candidate.length / MIN_TAIL_SPLIT_BYTES).toInt().coerceAtLeast(1)
            val extra = minOf(maxParts - 1, spare)
            if (extra <= 0) continue
            parts[candidate.parentIndex] = 1 + extra
            spare -= extra
        }
        if (parts.values.all { it == 1 }) return whole

        return whole.flatMap { item ->
            val count = parts.getValue(item.parentIndex)
            if (count <= 1) listOf(item) else splitWork(item, count)
        }
    }

    /** Splits [work] into [count] near-equal sub-ranges, each at least [MIN_TAIL_SPLIT_BYTES]. */
    private fun splitWork(work: ByteRangeWork, count: Int): List<ByteRangeWork> {
        val base = work.length / count
        val result = ArrayList<ByteRangeWork>(count)
        var offset = work.offset
        for (part in 0 until count) {
            val length = if (part == count - 1) work.offset + work.length - offset else base
            result += work.copy(offset = offset, length = length, partIndex = part, partCount = count)
            offset += length
        }
        return result
    }

    private interface SegmentCommitter {
        /** Writes the fetched [staging] file for [index] into the partial file and records it. */
        suspend fun commit(index: Int, request: SegmentRequest, staging: File)

        /** Bytes of the partial file that are known to be transferred. */
        fun downloaded(): Long
    }

    /** Appends segments in index order; the partial file is the concatenation of the parts. */
    private inner class AppendCommitter(
        private val file: File,
        private val checkpoint: SegmentCheckpoint,
    ) : SegmentCommitter {
        private val lock = Any()
        private var downloaded = file.length()

        override suspend fun commit(index: Int, request: SegmentRequest, staging: File) {
            // Appending and fsync are blocking; keep them off the caller's dispatcher.
            withContext(Dispatchers.IO) {
                synchronized(lock) {
                    val end = appendStaging(file, staging)
                    checkpoint.markSegment(index, end)
                    downloaded = end
                }
            }
        }

        override fun downloaded(): Long = synchronized(lock) { downloaded }
    }

    /** Writes each part at its own byte range, so parts may complete in any order. */
    private inner class ByteRangeCommitter(
        private val file: File,
        private val checkpoint: SegmentCheckpoint,
        baseline: Long,
    ) : SegmentCommitter {
        private val lock = Any()
        private var downloaded = baseline

        /** Parts still outstanding per parent segment; the parent is recorded when it hits 0. */
        private val remainingParts = HashMap<Int, Int>()

        /** End offset of each split parent, recorded once all of its parts are on disk. */
        private val parentEnd = HashMap<Int, Long>()

        /** Declares how many parts [index] was split into, so it is recorded only when all land. */
        fun expectParts(index: Int, count: Int, request: SegmentRequest) {
            synchronized(lock) {
                remainingParts[index] = count
                parentEnd[index] = (request.byteRangeOffset ?: 0L) + (request.byteRangeLength ?: 0L)
            }
        }

        override suspend fun commit(index: Int, request: SegmentRequest, staging: File) {
            val offset = request.byteRangeOffset ?: 0L
            // A part shorter than its range would leave a hole in the sparse file that the
            // checkpoint would then record as transferred. Treat it as a transient failure.
            val expected = request.byteRangeLength
            val bytes = staging.length()
            if (expected != null && bytes != expected) {
                staging.delete()
                throw SegmentFailure(
                    index,
                    SegmentAttempt(
                        success = false,
                        failureClass = FailureClass.TRANSIENT,
                        message = "short segment read: $bytes of $expected bytes",
                    ),
                )
            }
            write(index, offset, bytes, staging)
        }

        /** Writes one sub-range of [work]'s parent; the parent is recorded after its last part. */
        suspend fun commitPart(work: ByteRangeWork, staging: File) {
            val bytes = staging.length()
            if (bytes != work.length) {
                staging.delete()
                throw SegmentFailure(
                    work.parentIndex,
                    SegmentAttempt(
                        success = false,
                        failureClass = FailureClass.TRANSIENT,
                        message = "short segment read: $bytes of ${work.length} bytes",
                    ),
                )
            }
            write(work.parentIndex, work.offset, bytes, staging)
        }

        private suspend fun write(index: Int, offset: Long, bytes: Long, staging: File) {
            // Seeking, copying and fsync are blocking; keep them off the caller's dispatcher.
            withContext(Dispatchers.IO) {
                synchronized(lock) {
                    RandomAccessFile(file, "rw").use { target ->
                        target.seek(offset)
                        staging.inputStream().use { input ->
                            val buffer = ByteArray(COPY_BUFFER_BYTES)
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                target.write(buffer, 0, read)
                            }
                        }
                        // The bytes must be durable before the checkpoint records them.
                        target.fd.sync()
                    }
                    downloaded += bytes
                    // A split parent is recorded only once its last part is on disk, so a
                    // resumed transfer re-fetches the whole segment rather than a partial one.
                    val left = (remainingParts[index] ?: 1) - 1
                    if (left <= 0) {
                        remainingParts.remove(index)
                        checkpoint.markSegment(index, parentEnd.remove(index) ?: (offset + bytes))
                    } else {
                        remainingParts[index] = left
                    }
                }
            }
            staging.delete()
        }

        override fun downloaded(): Long = synchronized(lock) { downloaded }
    }

    /**
     * Rate-limits progress callbacks to one per [minIntervalMs] or [minBytes], whichever comes
     * first. Forced reports (start, completion) always go through.
     */
    private class ProgressThrottle(
        private val onProgress: suspend (downloaded: Long, total: Long) -> Unit,
        private val minIntervalMs: Long = PROGRESS_MIN_INTERVAL_MS,
        private val minBytes: Long = PROGRESS_MIN_BYTES,
    ) {
        private val lock = Any()
        private var lastReportedAt = 0L
        private var lastReportedBytes = -1L

        suspend fun report(downloaded: Long, total: Long, force: Boolean = false) {
            val shouldEmit = synchronized(lock) {
                val now = System.nanoTime() / 1_000_000L
                val due = force ||
                    lastReportedBytes < 0 ||
                    downloaded - lastReportedBytes >= minBytes ||
                    now - lastReportedAt >= minIntervalMs
                if (due) {
                    lastReportedAt = now
                    lastReportedBytes = downloaded
                }
                due
            }
            if (shouldEmit) onProgress(downloaded, total)
        }
    }

    /**
     * Deterministic identity of [plan]'s shape: the init segment, the number of parts, the
     * estimated total and the first/last part URIs. A checkpoint recorded for a different plan
     * must not be trusted, since its segment indices would point at other bytes.
     */
    private fun planSignature(plan: SegmentedTransferPlan): String = listOf(
        plan.initSegment?.uri?.toString().orEmpty(),
        plan.requests.size.toString(),
        plan.estimatedTotalBytes?.toString().orEmpty(),
        plan.requests.firstOrNull()?.uri?.toString().orEmpty(),
        plan.requests.lastOrNull()?.uri?.toString().orEmpty(),
    ).joinToString("|")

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

    /**
     * Runs [block] under the local worker permit and, when configured, the shared global budget.
     *
     * Only the fetch itself is wrapped: ordering gates and commits must never be held while
     * waiting for a global permit, or a job could block its own siblings from progressing.
     */
    private suspend fun <T> withFetchPermit(local: Semaphore, block: suspend () -> T): T {
        val global = globalSemaphore
        return if (global == null) {
            local.withPermit { block() }
        } else {
            global.withPermit { local.withPermit { block() } }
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

    companion object {
        private const val INIT_INDEX = -1
        const val DEFAULT_MAX_CONCURRENCY = 4
        const val MAX_CONCURRENCY_CAP = 8
        private const val COPY_BUFFER_BYTES = 64 * 1024

        /** Smallest sub-range a byte-range part is split into when work is split dynamically. */
        const val MIN_TAIL_SPLIT_BYTES = 2L * 1024L * 1024L
        private const val PROGRESS_MIN_INTERVAL_MS = 150L
        private const val PROGRESS_MIN_BYTES = 256L * 1024L

        /** Computes executor concurrency as `min(requestedSegments, MAX_CONCURRENCY_CAP)`, at least 1. */
        fun concurrencyFor(requestedSegments: Int): Int =
            requestedSegments.coerceIn(1, MAX_CONCURRENCY_CAP)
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

    private val lock = Any()

    /** Parsed lines, read from disk once; [append] and [discard] keep the cache in sync. */
    private var lines: MutableList<String>? = null

    /** Indices derived from [lines], updated incrementally so no re-parse is needed. */
    private var completed: MutableSet<Int>? = null

    /** Appends written since the last fsync, and when that fsync happened. */
    private var unsyncedAppends = 0
    private var lastSyncAtMs = 0L

    fun stagingFile(index: Int): File = File(partial.parentFile ?: File("."), partial.name + ".staging." + index)

    fun hasInit(): Boolean = read().any { it == INIT_MARKER || it.startsWith("$INIT_MARKER:") }

    fun completedSegments(): Set<Int> = synchronized(lock) {
        completed ?: readLocked()
            .filterNot { it.startsWith(PLAN_PREFIX) || it == INIT_MARKER || it.startsWith("$INIT_MARKER:") }
            .mapNotNull { line -> line.substringBefore(':').toIntOrNull() }
            .toMutableSet()
            .also { completed = it }
    }

    /** True when at least one part of the transfer was appended and recorded. */
    fun hasProgress(): Boolean = hasInit() || completedSegments().isNotEmpty()

    /**
     * Highest partial-file offset any recorded part reached, or null when no entry carries an
     * offset (an old checkpoint). Offsets are absolute file lengths, so the highest one bounds
     * everything recorded before it. Taking the maximum rather than the last line matters for
     * byte-range plans, whose parts may be recorded out of order.
     */
    fun recordedEnd(): Long? = read()
        .filterNot { it.startsWith(PLAN_PREFIX) }
        .mapNotNull { it.substringAfter(':', "").toLongOrNull() }
        .maxOrNull()

    /** Drops the checkpoint, e.g. when it no longer matches the partial file. */
    fun discard() {
        synchronized(lock) {
            file.delete()
            lines = mutableListOf()
            completed = mutableSetOf()
            unsyncedAppends = 0
            lastSyncAtMs = 0L
        }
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

    /**
     * Forces the pending checkpoint lines to disk. Called when a transfer finishes or fails so
     * the recorded segments are durable before the caller sees the outcome.
     */
    fun flush() {
        synchronized(lock) {
            if (unsyncedAppends == 0) return
            syncLocked()
        }
    }

    private fun read(): List<String> = synchronized(lock) { readLocked() }

    private fun readLocked(): MutableList<String> {
        lines?.let { return it }
        val loaded = if (!file.exists()) {
            mutableListOf()
        } else {
            runCatching {
                file.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
            }.getOrDefault(mutableListOf())
        }
        lines = loaded
        return loaded
    }

    private fun append(line: String) {
        synchronized(lock) {
            file.parentFile?.mkdirs()
            java.io.FileOutputStream(file, true).use { output ->
                output.write((line + "\n").toByteArray(Charsets.UTF_8))
                // fsync is batched: a lost tail only costs a re-fetch, because a resumed
                // transfer truncates the partial file back to the last recorded offset.
                unsyncedAppends++
                if (unsyncedAppends >= SYNC_EVERY_APPENDS || nowMs() - lastSyncAtMs >= SYNC_INTERVAL_MS) {
                    output.fd.sync()
                    unsyncedAppends = 0
                    lastSyncAtMs = nowMs()
                }
            }
            readLocked().add(line)
            // Keep the derived set in sync without re-parsing the whole file.
            completed?.let { current ->
                line.substringBefore(':').toIntOrNull()?.let { current.add(it) }
            }
        }
    }

    /** fsync is per-inode, so a fresh handle flushes everything written so far. */
    private fun syncLocked() {
        if (file.exists()) {
            runCatching { java.io.FileOutputStream(file, true).use { it.fd.sync() } }
        }
        unsyncedAppends = 0
        lastSyncAtMs = nowMs()
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000L

    companion object {
        private const val INIT_MARKER = "init"
        private const val PLAN_PREFIX = "plan:"

        /** Checkpoint fsync cadence: every N appends or every N ms, whichever comes first. */
        private const val SYNC_EVERY_APPENDS = 8
        private const val SYNC_INTERVAL_MS = 1_000L

        /** Staging files written next to [partial] by an interrupted segmented attempt. */
        fun stagingFiles(partial: File): List<File> {
            val dir = partial.parentFile ?: File(".")
            val prefix = partial.name + ".staging."
            return dir.listFiles { file -> file.name.startsWith(prefix) }?.toList().orEmpty()
        }
    }
}
