package com.hyperdm.downloads

import com.hyperdm.downloads.transfer.FailureClass
import com.hyperdm.downloads.transfer.HttpSegmentFetcher
import com.hyperdm.downloads.transfer.RetryPolicy
import com.hyperdm.downloads.transfer.RetryScheduler
import com.hyperdm.downloads.transfer.SegmentCheckpoint
import com.hyperdm.downloads.transfer.SegmentFetcher
import com.hyperdm.downloads.transfer.SegmentRequest
import com.hyperdm.downloads.transfer.SegmentedExecutor
import com.hyperdm.downloads.transfer.SegmentedTransferPlan
import com.hyperdm.downloads.transfer.TransferExecutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Marker appended to a manifest quality URL carrying the chosen 0-based variant index. */
const val MANIFEST_VARIANT_MARKER = "#r"

/**
 * Per-run overrides for one enqueued job (scheduler retry and download-limit options, 2.19.3).
 * Null fields keep the saved transfer preferences.
 */
data class JobRunOptions(
    val retryOnFailure: Boolean? = null,
    /** Maximum simultaneous transfers while this job is in the queue; null or 0 = app default. */
    val maxConcurrent: Int? = null,
)

/** Outcome of a manifest-backed (HLS/DASH) assembly, kept free of `:media` types. */
sealed interface ManifestTransferOutcome {
    /** The assembled playable file is at [outputFile]. */
    data class Completed(val outputFile: String) : ManifestTransferOutcome

    /** A redacted, user-safe reason; never carries a URL, query string or credential. */
    data class Failed(val reason: String) : ManifestTransferOutcome
}

/**
 * Owns transfer runners independently of the browser screen.
 *
 * State machine (Assignment 14):
 * - **Download now** enqueues a job; **Save for later** creates a persisted HELD job through
 *   [saveForLater] that never starts a transfer until [promoteHeld] is called.
 * - Transient failures transition to RETRY_PENDING and retry with bounded backoff
 *   ([RetryPolicy]); permanent failures and action-required outcomes stop retrying and surface
 *   FAILED / ACTION_REQUIRED.
 * - Recovery reconciles interrupted jobs after restart, completing a FINALIZING job when its
 *   publication committed or re-attempting publication when the file is complete but no staged
 *   URI exists.
 */
class DownloadQueue(
    private val repo: DownloadJobRepository,
    private val publisher: OutputPublisher,
    private val transfer: DirectTransfer,
    private val prefs: TransferPreferencesProvider,
    private val tempDir: File,
    private val scope: CoroutineScope,
    private val retryPolicy: RetryPolicy = RetryPolicy(),
    /** Builds the ranged fetcher for one job; overridable for tests. */
    private val segmentFetcherFactory: (DownloadJob) -> SegmentFetcher = { job ->
        HttpSegmentFetcher(transfer.httpClient, job)
    },
    /** Builds the executor for a ranged plan; overridable for tests. */
    private val segmentedExecutorFactory: (SegmentFetcher) -> TransferExecutor = { fetcher ->
        SegmentedExecutor(fetcher, retryPolicy)
    },
    /**
     * Remuxes a completed segmented transfer into a final container (e.g. MP4 via
     * MediaExtractor + MediaMuxer). [DownloadJob] and [SegmentedTransferPlan] are
     * :downloads types; the hook body lives in :app so :downloads stays free of :media.
     * [onProgress] reports (doneBytes, totalBytes). Returns the final file path or null.
     */
    private val remuxHook: (suspend (DownloadJob, SegmentedTransferPlan, String, suspend (Long, Long) -> Unit) -> String?)? = null,
    /**
     * Assembles a manifest-backed (HLS/DASH) download into a playable file at `target`.
     * Returns null when the job is not a manifest job, so the queue falls back to the normal
     * direct/segmented transfer. The hook body lives in `:app` so `:downloads` stays free of
     * `:media`; no raw URL or credential is ever included in [ManifestTransferOutcome.Failed].
     */
    private val manifestTransferHook: (suspend (DownloadJob, String, suspend (Long, Long) -> Unit) -> ManifestTransferOutcome?)? = null,
    /** Network state for the Wi-Fi-only preference; the default always allows transfers. */
    private val networkStatus: NetworkStatus = NetworkStatus { true },
    /**
     * Runs after a job reaches COMPLETED (post-completion automation: move, rename, remove link).
     * Failures are swallowed so a finished download always stays completed in the list.
     */
    private val onCompleted: (suspend (DownloadJob) -> Unit)? = null,
) {
    private val _activeCount = MutableStateFlow(0)
    val activeCount: StateFlow<Int> = _activeCount.asStateFlow()

    private val controls = Mutex()
    private val perJobOptions = mutableMapOf<String, JobRunOptions>()
    private val slots = ConcurrencyGate { effectiveConcurrency() }
    private val running = mutableMapOf<String, Job>()
    private val retryScheduler = RetryScheduler(retryPolicy)

    /** Retry attempts consumed during the current active attempt cycle (not persisted). */
    private val attempts = mutableMapOf<String, Int>()
    private var recovered = false

    suspend fun recover() = controls.withLock { recoverLocked() }

    /**
     * Re-reads scheduling preferences after the settings screen changed them: wakes jobs that
     * were parked for Wi-Fi-only and lets the concurrency gate apply a new limit.
     */
    suspend fun reloadPreferences() = controls.withLock {
        slots.signal()
        startWaitingLocked()
    }

    /** Called when connectivity changes, so Wi-Fi-only jobs start once an unmetered network is up. */
    suspend fun onNetworkChanged() = controls.withLock { startWaitingLocked() }

    /**
     * Starts jobs parked by the Wi-Fi-only preference. They are persisted as HELD with
     * [WAITING_FOR_WIFI] as their reason, so they survive process death and never count as
     * active transfers while they wait.
     */
    private suspend fun startWaitingLocked() {
        if (prefs.current().wifiOnly && !networkStatus.isUnmetered()) return
        repo.getAll()
            .filter { it.state == DownloadState.HELD && it.errorReason == WAITING_FOR_WIFI }
            .forEach { startLocked(it) }
    }

    /**
     * Enqueues a job for the next eligible slot. HELD jobs are persisted but never started;
     * use [promoteHeld] to start them explicitly. [options] carries per-job scheduler retry
     * and concurrency overrides for this run only.
     */
    suspend fun enqueue(job: DownloadJob, options: JobRunOptions = JobRunOptions()) = controls.withLock {
        if (options != JobRunOptions()) {
            perJobOptions[job.id] = options
            slots.signal()
        }
        recoverLocked()
        if (repo.get(job.id) == null) {
            if (job.state == DownloadState.HELD) repo.upsert(job)
            else startLocked(job)
        }
    }

    /** Concurrency limit for the queue: the saved value, capped by any per-job override. */
    private fun effectiveConcurrency(): Int {
        val saved = prefs.current().maxConcurrent.coerceAtLeast(1)
        val overrideLimit = perJobOptions.values
            .mapNotNull { it.maxConcurrent }
            .filter { it > 0 }
            .minOrNull()
        return if (overrideLimit != null) minOf(saved, overrideLimit) else saved
    }

    /** Retry choice for [jobId]: the per-job scheduler override, else the saved preference. */
    private fun retryEnabledFor(jobId: String): Boolean =
        perJobOptions[jobId]?.retryOnFailure ?: prefs.current().retryOnFailure

    /**
     * Public held-job entry point (Assignment 11's **Save for later** action). Persists the
     * job in HELD state without starting any transfer. Returns the job id.
     */
    suspend fun saveForLater(job: DownloadJob): String = controls.withLock {
        recoverLocked()
        val held = job.transition(DownloadState.HELD).copy(
            errorReason = null,
            publishedUri = null,
            tempPath = null,
            downloadedBytes = 0L,
        )
        repo.upsert(held)
        held.id
    }

    /**
     * Starts a HELD job. When [sourceUsable] is false (expired source or lost request context),
     * the job moves to ACTION_REQUIRED and nothing starts.
     */
    suspend fun promoteHeld(id: String, sourceUsable: Boolean = true): Boolean = controls.withLock {
        recoverLocked()
        val job = repo.get(id) ?: return@withLock false
        if (job.state != DownloadState.HELD) return@withLock false
        if (!sourceUsable) {
            repo.upsert(
                job.transition(DownloadState.ACTION_REQUIRED).copy(
                    errorReason = "The source expired or its session was lost. Reopen the page.",
                ),
            )
            return@withLock true
        }
        startLocked(job)
        true
    }

    /** Moves an active (non-terminal) job to ACTION_REQUIRED, e.g. when the session is lost. */
    suspend fun markActionRequired(id: String, reason: String): Boolean = controls.withLock {
        val job = repo.get(id) ?: return@withLock false
        if (job.state == DownloadState.COMPLETED || job.state == DownloadState.CANCELLED) {
            return@withLock false
        }
        stopLocked(id)
        val latest = repo.get(id) ?: return@withLock false
        if (latest.state == DownloadState.COMPLETED || latest.state == DownloadState.CANCELLED) {
            return@withLock false
        }
        repo.upsert(latest.transition(DownloadState.ACTION_REQUIRED).copy(errorReason = reason))
        true
    }

    suspend fun pause(id: String) = controls.withLock {
        val job = repo.get(id) ?: return@withLock
        if (job.state !in pauseableStates) return@withLock
        stopLocked(id)
        val latest = repo.get(id) ?: return@withLock
        if (latest.state in interruptedStates && latest.state != DownloadState.FINALIZING) {
            repo.upsert(latest.transition(DownloadState.PAUSED).copy(downloadedBytes = partial(id).length()))
        }
    }

    /**
     * Pauses every running job without blocking the caller. Used when the foreground service
     * must stop immediately (the API 35+ dataSync timeout) but the transfers should still
     * checkpoint; the work runs on the queue's own scope.
     */
    fun pauseActiveAsync() {
        scope.launch {
            val ids = controls.withLock { running.keys.toList() }
            ids.forEach { pause(it) }
        }
    }

    suspend fun cancel(id: String) = controls.withLock {
        stopLocked(id)
        val job = repo.get(id) ?: return@withLock
        if (job.state != DownloadState.COMPLETED && job.state != DownloadState.FINALIZING) {
            removePartial(id)
            repo.remove(id)
        }
    }

    suspend fun retry(id: String): Boolean = controls.withLock {
        recoverLocked()
        val job = repo.get(id) ?: return@withLock false
        if (job.state !in restartableStates || running[id]?.isActive == true) return@withLock false
        startLocked(job)
        true
    }

    private suspend fun recoverLocked() {
        if (recovered) return
        for (job in repo.getAll()) {
            if (job.state !in interruptedStates) continue
            if (job.state == DownloadState.FINALIZING) {
                val uri = job.publishedUri
                when {
                    uri != null -> {
                        if (publisher.recover(uri, job.totalBytes)) {
                            repo.upsert(job.transition(DownloadState.COMPLETED))
                            removePartial(job.id)
                        } else {
                            repo.upsert(
                                job.transition(DownloadState.FAILED).copy(
                                    errorReason = "Publication was interrupted and could not be recovered. Retry to re-publish.",
                                    publishedUri = null,
                                ),
                            )
                        }
                    }
                    job.totalBytes > 0 && job.downloadedBytes >= job.totalBytes &&
                        partial(job.id).length() >= job.totalBytes -> {
                        // The transfer finished but final publication never reached staging:
                        // complete it now rather than discarding the work.
                        publishFinalizing(job, partial(job.id))
                    }
                    else -> {
                        repo.upsert(
                            job.transition(DownloadState.PAUSED).copy(
                                downloadedBytes = partial(job.id).length(),
                                publishedUri = null,
                            ),
                        )
                    }
                }
            } else {
                repo.upsert(
                    job.transition(DownloadState.PAUSED).copy(
                        downloadedBytes = partial(job.id).length(),
                        publishedUri = null,
                    ),
                )
            }
        }
        recovered = true
    }

    private suspend fun startLocked(job: DownloadJob) {
        attempts.remove(job.id)
        val queued = job.transition(DownloadState.QUEUED).copy(
            downloadedBytes = partial(job.id).length(),
            errorReason = null,
        )
        if (prefs.current().wifiOnly && !networkStatus.isUnmetered()) {
            // HELD, not QUEUED: it holds no slot, is not counted as active, and the reason lets
            // a later network change find it again after a restart.
            repo.upsert(
                queued.transition(DownloadState.HELD)
                    .copy(downloadedBytes = partial(job.id).length(), errorReason = WAITING_FOR_WIFI),
            )
            return
        }
        repo.upsert(queued)
        val runner = scope.launch(start = CoroutineStart.LAZY) {
            try {
                slots.withPermit { execute(queued) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                val latest = repo.get(job.id) ?: return@launch
                if (latest.state != DownloadState.FINALIZING) {
                    repo.upsert(latest.transition(DownloadState.FAILED).copy(errorReason = "Transfer failed. Retry the download."))
                }
            } finally {
                attempts.remove(job.id)
            }
        }
        running[job.id] = runner
        _activeCount.value = running.size
        runner.invokeOnCompletion {
            scope.launch {
                controls.withLock {
                    if (running[job.id] === runner) forgetLocked(job.id)
                }
            }
        }
        runner.start()
    }

    private suspend fun stopLocked(id: String) {
        running[id]?.cancelAndJoin()
        forgetLocked(id)
    }

    private fun forgetLocked(id: String) {
        running.remove(id)
        val cleared = perJobOptions.remove(id)?.maxConcurrent != null
        _activeCount.value = running.size
        if (cleared) slots.signal()
    }

    private suspend fun execute(job: DownloadJob) {
        val file = partial(job.id)
        var current = job.transition(DownloadState.RUNNING).copy(downloadedBytes = file.length())
        repo.upsert(current)
        if (manifestTransferHook != null) {
            var lastProgress = 0L
            val outcome = manifestTransferHook(current, file.absolutePath) { bytes, total ->
                val now = System.nanoTime()
                if (lastProgress == 0L || now - lastProgress >= 250_000_000L) {
                    lastProgress = now
                    current = current.copy(
                        downloadedBytes = bytes,
                        totalBytes = total,
                        updatedAt = System.currentTimeMillis(),
                    )
                    repo.upsert(current)
                }
            }
            when (outcome) {
                is ManifestTransferOutcome.Completed -> {
                    currentCoroutineContext().ensureActive()
                    val finalFile = File(outcome.outputFile)
                    finalize(current, finalFile, finalFile.length())
                }
                is ManifestTransferOutcome.Failed -> fail(current, file, DownloadState.FAILED, outcome.reason)
                null -> Unit // Not a manifest job; continue with the normal transfer below.
            }
            if (outcome != null) return
        }
        while (true) {
            var lastProgress = 0L
            val (result, plan) = runTransfer(current, file) { bytes, total ->
                val now = System.nanoTime()
                if (lastProgress == 0L || now - lastProgress >= 250_000_000L) {
                    lastProgress = now
                    current = current.copy(downloadedBytes = bytes, totalBytes = total, updatedAt = System.currentTimeMillis())
                    repo.upsert(current)
                }
            }
            when (result) {
                is TransferResult.Completed -> {
                    currentCoroutineContext().ensureActive()
                    if (plan != null && remuxHook != null) {
                        val remuxed = remuxHook(current, plan, file.absolutePath) { done, total ->
                            val now2 = System.nanoTime()
                            if (lastProgress == 0L || now2 - lastProgress >= 250_000_000L) {
                                lastProgress = now2
                                current = current.copy(downloadedBytes = done, totalBytes = total, updatedAt = System.currentTimeMillis())
                                repo.upsert(current)
                            }
                        }
                        val finalFile = remuxed?.let { File(it) } ?: file
                        finalize(current, finalFile, finalFile.length())
                        return
                    }
                    finalize(current, file, result.totalBytes)
                    return
                }
                is TransferResult.ActionRequired -> {
                    fail(current, file, DownloadState.ACTION_REQUIRED, result.reason)
                    return
                }
                is TransferResult.Failed -> {
                    val done = attempts[job.id] ?: 0
                    if (result.retryable &&
                        retryEnabledFor(job.id) &&
                        retryScheduler.shouldRetry(done, FailureClass.TRANSIENT)
                    ) {
                        attempts[job.id] = done + 1
                        repo.upsert(current.transition(DownloadState.RETRY_PENDING).copy(errorReason = result.reason))
                        val backoff = retryScheduler.delayMs(done + 1)
                        val waitMs = result.retryAfterMs?.let { minOf(it, MAX_RETRY_AFTER_MS) } ?: backoff
                        delay(waitMs)
                        val latest = repo.get(job.id) ?: return
                        if (latest.state != DownloadState.RETRY_PENDING) return // paused/cancelled meanwhile
                        current = latest.transition(DownloadState.QUEUED).copy(
                            errorReason = null,
                            downloadedBytes = file.length(),
                        )
                        repo.upsert(current)
                        current = current.transition(DownloadState.RUNNING)
                        repo.upsert(current)
                    } else {
                        fail(current, file, DownloadState.FAILED, result.reason)
                        return
                    }
                }
            }
        }
    }

    /**
     * Picks the transfer shape for one attempt:
     * - the single-stream [DirectTransfer] by default, when the segments preference is `1`, when
     *   the total size is unknown, or when the partial file was written by the single-stream path
     *   (its validator-based resume must not be mixed with appended range segments);
     * - a byte-range [SegmentedTransferPlan] executed by [SegmentedExecutor] otherwise.
     *
     * Range capability is proven by the first response rather than assumed: a server that
     * ignores the `Range` header (HTTP 200) or rejects it (HTTP 416) makes this attempt fall back
     * to the single stream after the partial file and segmented checkpoint are discarded.
     */
    private suspend fun runTransfer(
        job: DownloadJob,
        file: File,
        onProgress: suspend (downloaded: Long, total: Long) -> Unit,
    ): Pair<TransferResult, SegmentedTransferPlan?> {
        val segments = prefs.current().segments.coerceAtLeast(1)
        val checkpoint = SegmentCheckpoint(file)
        val plan = if (segments > 1 && job.totalBytes > 0) segmentedPlan(job, segments) else null
        if (plan == null || plan.requests.isEmpty() || (file.length() > 0 && !checkpoint.hasProgress())) {
            return transfer.run(job, file, onProgress) to null
        }

        // Segment indices only describe the same bytes for the same plan; a changed preference
        // or reported size would make a resumed checkpoint append at the wrong offset.
        val signature = "${job.totalBytes}/${plan.requests.size}"
        val recorded = checkpoint.planSignature()
        // A stale plan line must go even without progress: markPlan would otherwise keep it and
        // the next resume would see progress under the wrong signature and discard good bytes.
        if (recorded != null && recorded != signature) {
            removePartialFiles(file)
        }
        checkpoint.markPlan(signature)

        val executor = segmentedExecutorFactory(segmentFetcherFactory(job))
        val result = executor.execute(plan, job, file, onProgress)
        if (shouldFallBack(result, checkpoint)) {
            removePartialFiles(file)
            return transfer.run(job, file, onProgress) to null
        }
        return result to plan
    }

    private fun shouldFallBack(result: TransferResult, checkpoint: SegmentCheckpoint): Boolean {
        val failed = result as? TransferResult.Failed ?: return false
        if (failed.rangeUnsupported || failed.rangeNotSatisfiable) return true
        // Nothing was appended by this attempt: prefer the verified single stream over failing.
        return !checkpoint.hasProgress()
    }

    private fun segmentedPlan(job: DownloadJob, segments: Int): SegmentedTransferPlan {
        val total = job.totalBytes
        val count = minOf(segments.toLong(), total).toInt().coerceAtLeast(1)
        val chunk = (total + count - 1) / count
        val requests = ArrayList<SegmentRequest>(count)
        var start = 0L
        while (start < total) {
            val end = minOf(start + chunk, total) - 1
            requests += SegmentRequest(job.url, byteRangeOffset = start, byteRangeLength = end - start + 1)
            start = end + 1
        }
        return SegmentedTransferPlan(requests = requests, estimatedBytes = total)
    }

    private suspend fun finalize(job: DownloadJob, file: File, size: Long) {
        val finalizing = job.transition(DownloadState.FINALIZING).copy(downloadedBytes = size, totalBytes = size)
        repo.upsert(finalizing)
        publishFinalizing(finalizing, file)
    }

    private suspend fun publishFinalizing(finalizing: DownloadJob, file: File) = withContext(NonCancellable) {
        var fin = finalizing
        val uri = try {
            publisher.publish(file, fin) { stagedUri ->
                fin = fin.copy(publishedUri = stagedUri)
                repo.upsert(fin)
            }
        } catch (_: DestinationUnavailableException) {
            // The user must pick a new destination; the partial file is kept for a re-publish.
            repo.upsert(
                fin.transition(DownloadState.ACTION_REQUIRED).copy(
                    errorReason = "The download folder is no longer accessible. " +
                        "Choose a new destination and retry.",
                    publishedUri = null,
                ),
            )
            return@withContext
        } catch (_: Exception) {
            repo.upsert(
                fin.transition(DownloadState.FAILED).copy(
                    errorReason = "Could not save the file. Check storage and retry.",
                    publishedUri = null,
                ),
            )
            return@withContext
        }
        val completed = fin.transition(DownloadState.COMPLETED).copy(publishedUri = uri, tempPath = null)
        repo.upsert(completed)
        removePartial(fin.id)
        if (onCompleted != null) {
            try {
                onCompleted.invoke(completed)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Automation is best effort; the file stays published and completed.
            }
        }
    }

    private suspend fun fail(job: DownloadJob, file: File, state: DownloadState, reason: String) {
        repo.upsert(job.transition(state).copy(downloadedBytes = file.length(), errorReason = reason))
    }

    private fun DownloadJob.transition(state: DownloadState) = copy(state = state, updatedAt = System.currentTimeMillis())

    private fun partial(id: String) = File(tempDir, "$id.part")

    private fun removePartial(id: String) = removePartialFiles(partial(id))

    /** Discards the partial file and every sidecar (validator, segment checkpoint, staging). */
    private fun removePartialFiles(file: File) {
        file.delete()
        DirectTransfer.validatorFile(file).delete()
        File(file.path + ".segments").delete()
        SegmentCheckpoint.stagingFiles(file).forEach { it.delete() }
    }

    private companion object {
        const val MAX_RETRY_AFTER_MS = 5 * 60 * 1000L

        /** Shown on a job parked by the Wi-Fi-only preference. */
        const val WAITING_FOR_WIFI = "Waiting for Wi-Fi."

        val interruptedStates = setOf(
            DownloadState.QUEUED,
            DownloadState.RUNNING,
            DownloadState.RETRY_PENDING,
            DownloadState.FINALIZING,
        )
        val pauseableStates = setOf(
            DownloadState.QUEUED,
            DownloadState.RUNNING,
            DownloadState.RETRY_PENDING,
        )
        val restartableStates = setOf(
            DownloadState.PAUSED,
            DownloadState.HELD,
            DownloadState.FAILED,
            DownloadState.RETRY_PENDING,
            // The UI offers Retry for ACTION_REQUIRED; after a new destination is chosen the
            // kept partial is re-published from here.
            DownloadState.ACTION_REQUIRED,
        )
    }
}
