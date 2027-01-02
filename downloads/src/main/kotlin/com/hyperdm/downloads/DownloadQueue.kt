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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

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
    data class Completed(
        val outputFile: String,
        val companionFiles: List<CompletedCompanion> = emptyList(),
        val hasGaps: Boolean = false,
        val fileExtension: String = "mp4",
    ) : ManifestTransferOutcome

    /** A redacted, user-safe reason; never carries a URL, query string or credential. */
    data class Failed(
        val reason: String,
        val retryable: Boolean = false,
        val actionRequired: Boolean = false,
    ) : ManifestTransferOutcome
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
data class CompletedCompanion(val path: String, val fileName: String)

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
        HttpSegmentFetcher(transfer.httpClient, job, prefs)
    },
    /** Builds the executor for a ranged plan; null uses [SegmentedExecutor] sized by user segments. */
    private val segmentedExecutorFactory: ((SegmentFetcher) -> TransferExecutor)? = null,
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
    private val diagnostics: DownloadDiagnostics = InMemoryDownloadDiagnostics(),
    /** Minimum segment size in bytes; keeps small files from being split into tiny ranges. */
    private val minSegmentBytes: Long = MIN_SEGMENT_BYTES,
) {
    private val _activeCount = MutableStateFlow(0)
    val activeCount: StateFlow<Int> = _activeCount.asStateFlow()

    private val controls = Mutex()
    private val perJobOptions = ConcurrentHashMap<String, JobRunOptions>()
    private val slots = ConcurrencyGate { effectiveConcurrency().coerceIn(TransferPreferencesModel.MIN_CONCURRENT, TransferPreferencesModel.MAX_CONCURRENT) }

    /**
     * Process-wide cap on simultaneous segment fetches. Each job's executor has its own worker
     * pool, so without a shared budget N jobs × M segments could open far more connections than
     * the shared HTTP client's pool can serve.
     */
    private val globalSegmentSemaphore = Semaphore(GLOBAL_MAX_SEGMENTS)
    private val running = mutableMapOf<String, Job>()
    private val retryScheduler = RetryScheduler(retryPolicy)

    /**
     * Bytes reported by the running transfer, keyed by job id. A byte-range transfer writes each
     * part at its own offset, so the partial file reaches its full length as soon as the highest
     * part lands even while earlier parts are still missing; only this counter is accurate.
     */
    private val liveProgressBytes = ConcurrentHashMap<String, Long>()

    /** Retry attempts consumed during the current active attempt cycle (not persisted). */
    private val attempts = mutableMapOf<String, Int>()
    private val runStartedAt = mutableMapOf<String, Long>()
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
            val prepared = resolveConflicts(job)
            if (prepared.state == DownloadState.HELD) repo.upsert(prepared)
            else startLocked(prepared)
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
        clearJobOptionsLocked(held.id)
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
            clearJobOptionsLocked(job.id)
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
        clearJobOptionsLocked(id)
        true
    }

    suspend fun startAll() = controls.withLock {
        recoverLocked()
        repo.getAll().filter { it.state in startAllStates && running[it.id]?.isActive != true }
            .forEach { startLocked(it) }
    }

    suspend fun pauseAll() = controls.withLock {
        val ids = repo.getAll().map { it.id }
        ids.forEach { id -> running[id]?.cancelAndJoin() }
        ids.forEach { id ->
            if (running.containsKey(id)) forgetLocked(id)
            val latest = repo.get(id) ?: return@forEach
            if (latest.state in pauseableStates && latest.state != DownloadState.FINALIZING) {
                repo.upsert(
                    latest.transition(DownloadState.PAUSED).copy(
                        downloadedBytes = transferBytes(latest),
                        errorReason = null,
                    ),
                )
                clearJobOptionsLocked(id)
            }
        }
    }

    suspend fun stopAll() = controls.withLock {
        val active = repo.getAll().filter {
            it.state in interruptedStates || it.state == DownloadState.PAUSED || running[it.id]?.isActive == true
        }
        active.map { it.id }.forEach { running[it]?.cancelAndJoin() }
        running.clear()
        _activeCount.value = 0
        active.forEach { original ->
            val latest = repo.get(original.id) ?: return@forEach
            clearJobOptionsLocked(original.id)
            // Publication is non-cancellable; do not delete it or an already committed file.
            if (latest.state == DownloadState.FINALIZING || latest.state == DownloadState.COMPLETED) return@forEach
            if (latest.state in interruptedStates || latest.state == DownloadState.PAUSED) {
                removePartial(original.id)
                repo.remove(original.id)
                diagnostics.record("queue", "stopped job")
            }
        }
    }

    /** Explicit deletion also removes a completed publication when [deleteFile] is true. */
    suspend fun delete(id: String, deleteFile: Boolean) = controls.withLock {
        stopLocked(id)
        val job = repo.get(id) ?: return@withLock
        if (deleteFile) job.publishedUri?.let { publisher.delete(it) }
        removePartial(id)
        repo.remove(id)
        clearJobOptionsLocked(id)
    }

    suspend fun pause(id: String) = controls.withLock {
        val job = repo.get(id) ?: return@withLock
        if (job.state !in pauseableStates) return@withLock
        stopLocked(id)
        val latest = repo.get(id) ?: return@withLock
        if (latest.state in interruptedStates && latest.state != DownloadState.FINALIZING) {
            repo.upsert(latest.transition(DownloadState.PAUSED).copy(downloadedBytes = transferBytes(latest)))
        }
        clearJobOptionsLocked(id)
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
        if (job.state != DownloadState.COMPLETED) {
            removePartial(id)
            repo.remove(id)
        }
        clearJobOptionsLocked(id)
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
                                downloadedBytes = transferBytes(job),
                                publishedUri = null,
                            ),
                        )
                    }
                }
            } else {
                repo.upsert(
                    job.transition(DownloadState.PAUSED).copy(
                        downloadedBytes = transferBytes(job),
                        publishedUri = null,
                    ),
                )
            }
        }
        recovered = true
    }

    private suspend fun startLocked(job: DownloadJob) {
        try {
            publisher.validate(job, job.totalBytes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // One unusable job must not abort startAll()/startWaitingLocked() for the rest.
            attempts.remove(job.id)
            clearJobOptionsLocked(job.id)
            repo.upsert(
                job.transition(DownloadState.FAILED).copy(
                    errorReason = e.message ?: "The download could not be started.",
                ),
            )
            diagnostics.record("queue", "job rejected before start")
            return
        }
        attempts.remove(job.id)
        val queued = job.transition(DownloadState.QUEUED).copy(
            downloadedBytes = transferBytes(job),
            errorReason = null,
        )
        if (prefs.effective(job).wifiOnly && !networkStatus.isUnmetered()) {
            // HELD, not QUEUED: it holds no slot, is not counted as active, and the reason lets
            // a later network change find it again after a restart.
            repo.upsert(
                queued.transition(DownloadState.HELD)
                    .copy(downloadedBytes = transferBytes(job), errorReason = WAITING_FOR_WIFI),
            )
            clearJobOptionsLocked(job.id)
            return
        }
        repo.upsert(queued)
        runStartedAt[job.id] = System.currentTimeMillis()
        diagnostics.record("queue", "job started")
        val runner = scope.launch(start = CoroutineStart.LAZY) {
            try {
                slots.withPermit { execute(queued) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // An Error (OOM, StackOverflow, …) must never leave the job stuck in RUNNING.
                val latest = repo.get(job.id)
                if (latest != null && latest.state != DownloadState.FINALIZING) {
                    val reason = if (e is OversizeFileException) e.message
                    else "Transfer failed. Retry the download."
                    repo.upsert(latest.transition(DownloadState.FAILED).copy(errorReason = reason))
                }
                // Deferred: stopLocked() holds the controls lock while it joins this coroutine,
                // so taking it here would deadlock.
                val self = currentCoroutineContext()[Job]
                scope.launch {
                    controls.withLock { if (running[job.id] === self) forgetLocked(job.id) }
                }
            } finally {
                attempts.remove(job.id)
                val startedAt = runStartedAt.remove(job.id)
                val latest = repo.get(job.id)
                if (startedAt != null && latest != null) {
                    val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
                    repo.upsert(latest.copy(activeTimeMs = latest.activeTimeMs + elapsed))
                }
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
        _activeCount.value = running.size
        clearJobOptionsLocked(id)
    }

    /**
     * Drops the per-run overrides for [id] and re-opens the gate when they capped concurrency.
     * Safe to call from any thread: [perJobOptions] is concurrent and the gate is signalled
     * outside the controls lock.
     */
    private fun clearJobOptionsLocked(id: String) {
        val cleared = perJobOptions.remove(id)?.maxConcurrent != null
        if (cleared) slots.signal()
    }

    private suspend fun execute(job: DownloadJob) {
        val file = partial(job.id)
        var current = job.transition(DownloadState.RUNNING).copy(downloadedBytes = transferBytes(job))
        repo.upsert(current)
        if (manifestTransferHook != null) {
            val originalFileName = current.fileName
            var manifestDone = false
            while (!manifestDone) {
                var lastProgress = 0L
                var lastDbSync = 0L
                var validatedSize = current.totalBytes
                publisher.validate(current, validatedSize)
                val outcome = manifestTransferHook(current, file.absolutePath) { bytes, total ->
                    val now = System.nanoTime()
                    if (total != validatedSize && total > 0L) {
                        validatedSize = total
                        publisher.validate(current, total)
                    }
                    if (lastProgress == 0L || now - lastProgress >= 250_000_000L || bytes >= total) {
                        lastProgress = now
                        liveProgressBytes[job.id] = bytes
                        current = current.copy(downloadedBytes = bytes, totalBytes = total, updatedAt = System.currentTimeMillis())
                        if (lastDbSync == 0L || now - lastDbSync >= PROGRESS_DB_INTERVAL_NS ||
                            (total > 0L && bytes >= total)
                        ) {
                            lastDbSync = now
                            repo.upsert(current)
                        }
                    }
                }
                when (outcome) {
                    is ManifestTransferOutcome.Completed -> {
                        currentCoroutineContext().ensureActive()
                        val finalFile = File(outcome.outputFile)
                        val withGaps = if (outcome.hasGaps) current.copy(
                            errorReason = "Saved with gaps because some media parts were unavailable.",
                        ) else current
                        val oldExtension = current.fileName.substringAfterLast('.', "").lowercase()
                        val needsExtension = oldExtension in setOf("m3u8", "mpd") || outcome.fileExtension == "ts"
                        val completed = if (needsExtension) withGaps.copy(
                            fileName = DownloadFilename.splitNameExtension(current.fileName).first + "." + outcome.fileExtension,
                        ) else withGaps
                        finalize(completed, finalFile, finalFile.length(), outcome.companionFiles)
                        return
                    }
                    is ManifestTransferOutcome.Failed -> {
                        if (outcome.actionRequired) {
                            fail(current, file, DownloadState.ACTION_REQUIRED, outcome.reason)
                            return
                        }
                        val done = attempts[job.id] ?: 0
                        if (outcome.retryable && retryEnabledFor(job.id) &&
                            retryScheduler.shouldRetry(done, FailureClass.TRANSIENT)
                        ) {
                            attempts[job.id] = done + 1
                            diagnostics.record("retry", "transient retry ${done + 1}")
                            repo.upsert(current.transition(DownloadState.RETRY_PENDING).copy(errorReason = outcome.reason))
                            delay(retryScheduler.delayMs(done + 1))
                            val latest = repo.get(job.id) ?: return
                            if (latest.state != DownloadState.RETRY_PENDING) return
                            current = latest.copy(fileName = originalFileName).transition(DownloadState.RUNNING).copy(errorReason = null)
                            repo.upsert(current)
                        } else {
                            fail(current, file, DownloadState.FAILED, outcome.reason)
                            return
                        }
                    }
                    null -> manifestDone = true
                }
            }
        }
        var checkedDirectSize = current.totalBytes
        while (true) {
            var lastProgress = 0L
            var lastDbSync = 0L
            val (result, plan) = runTransfer(current, file) { bytes, total ->
                if (total > 0L && total != checkedDirectSize) {
                    checkedDirectSize = total
                    publisher.validate(current, total)
                }
                val now = System.nanoTime()
                if (lastProgress == 0L || now - lastProgress >= 250_000_000L) {
                    lastProgress = now
                    liveProgressBytes[job.id] = bytes
                    current = current.copy(downloadedBytes = bytes, totalBytes = total, updatedAt = System.currentTimeMillis())
                    if (lastDbSync == 0L || now - lastDbSync >= PROGRESS_DB_INTERVAL_NS ||
                        (total > 0L && bytes >= total)
                    ) {
                        lastDbSync = now
                        repo.upsert(current)
                    }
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
                                liveProgressBytes[job.id] = done
                                current = current.copy(downloadedBytes = done, totalBytes = total, updatedAt = System.currentTimeMillis())
                                if (lastDbSync == 0L || now2 - lastDbSync >= PROGRESS_DB_INTERVAL_NS ||
                                    (total > 0L && done >= total)
                                ) {
                                    lastDbSync = now2
                                    repo.upsert(current)
                                }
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
                        diagnostics.record("retry", "transient retry ${done + 1}")
                        repo.upsert(current.transition(DownloadState.RETRY_PENDING).copy(errorReason = result.reason))
                        val backoff = retryScheduler.delayMs(done + 1)
                        val waitMs = result.retryAfterMs?.let { minOf(it, MAX_RETRY_AFTER_MS) } ?: backoff
                        delay(waitMs)
                        val latest = repo.get(job.id) ?: return
                        if (latest.state != DownloadState.RETRY_PENDING) return // paused/cancelled meanwhile
                        current = latest.transition(DownloadState.QUEUED).copy(
                            errorReason = null,
                            downloadedBytes = transferBytes(latest),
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
        val segments = prefs.effective(job).segments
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

        val fetcher = segmentFetcherFactory(job)
        val executor = segmentedExecutorFactory?.invoke(fetcher)
            ?: SegmentedExecutor(
                fetcher = fetcher,
                retryPolicy = retryPolicy,
                // Size the worker pool by the plan actually built: a small file may yield
                // fewer segments than the preference, and idle workers would just add overhead.
                maxConcurrency = SegmentedExecutor.concurrencyFor(plan.requests.size),
                globalSemaphore = globalSegmentSemaphore,
            )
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
        // Never split below MIN_SEGMENT_BYTES: many tiny ranges cost more in request overhead
        // than they gain in parallelism.
        val maxBySize = (total / minSegmentBytes.coerceAtLeast(1L)).coerceAtLeast(1L)
        val count = minOf(segments.toLong(), total, maxBySize).toInt().coerceAtLeast(1)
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

    private suspend fun finalize(
        job: DownloadJob,
        file: File,
        size: Long,
        companions: List<CompletedCompanion> = emptyList(),
    ) {
        publisher.validate(job, size)
        val finalizing = job.transition(DownloadState.FINALIZING).copy(downloadedBytes = size, totalBytes = size)
        repo.upsert(finalizing)
        publishFinalizing(finalizing, file, companions)
    }

    private suspend fun publishFinalizing(
        finalizing: DownloadJob,
        file: File,
        companions: List<CompletedCompanion> = emptyList(),
    ) = withContext(NonCancellable) {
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
        } catch (e: OversizeFileException) {
            repo.upsert(
                fin.transition(DownloadState.FAILED).copy(errorReason = e.message, publishedUri = null),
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
        var companionWarning: String? = null
        companions.forEach { companion ->
            val source = File(companion.path)
            try {
                publisher.publish(
                    source,
                    fin.copy(
                        fileName = companion.fileName,
                        totalBytes = source.length(),
                        options = fin.options.copy(conflictAction = DuplicateConflictAction.AUTO_RENAME),
                    ),
                ) { }
                source.delete()
            } catch (_: Exception) {
                companionWarning = "Media saved; one or more subtitles could not be saved."
            }
        }
        val completed = fin.transition(DownloadState.COMPLETED).copy(
            publishedUri = uri,
            tempPath = null,
            errorReason = companionWarning ?: fin.errorReason,
        )
        repo.upsert(completed)
        diagnostics.record("queue", "job completed")
        clearJobOptionsLocked(fin.id)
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
        diagnostics.record("queue", "job failed (${state.name}): $reason")
        repo.upsert(job.transition(state).copy(downloadedBytes = transferBytes(job), errorReason = reason))
        clearJobOptionsLocked(job.id)
    }

    private fun DownloadJob.transition(state: DownloadState) = copy(state = state, updatedAt = System.currentTimeMillis())

    private suspend fun resolveConflicts(job: DownloadJob): DownloadJob {
        val conflicts = publisher.findConflicts(job)
        if (conflicts.isEmpty()) return job
        if (job.options.conflictAction == DuplicateConflictAction.ASK) {
            throw DuplicateFileException(conflicts.first())
        }
        if (job.options.conflictAction == DuplicateConflictAction.OVERWRITE) return job
        val taken = conflicts.mapTo(mutableSetOf()) { it.fileName }
        repeat(10_000) {
            val candidate = job.copy(fileName = DownloadFilename.autoRename(job.fileName, taken))
            val next = publisher.findConflicts(candidate)
            if (next.isEmpty()) return candidate
            next.mapTo(taken) { it.fileName }
        }
        throw java.io.IOException("Could not choose a unique file name")
    }

    private fun partial(id: String) = File(tempDir, "$id.part")

    private fun transferBytes(job: DownloadJob): Long {
        // A byte-range transfer writes each part at its own offset, so the partial file reaches
        // its full length as soon as the highest part lands, even while earlier parts are still
        // missing. The live counter reported by the running transfer is the only accurate value.
        liveProgressBytes[job.id]?.let { return it }
        // After a restart or a retry nothing is live: the checkpoint is the only record of which
        // parts actually landed, so its completed segments are the honest byte count.
        segmentedCompletedBytes(job)?.let { return it }
        return maxOf(
            partial(job.id).length(),
            File(tempDir, "${job.id}.parts").walkBottomUp().filter { it.isFile }.sumOf { it.length() },
        )
    }

    /**
     * Bytes committed by a byte-range segmented transfer, read from its checkpoint, or null when
     * the job is not segmented or the checkpoint belongs to a different plan.
     *
     * The partial file of a byte-range transfer is sparse: its length jumps to the full size as
     * soon as the highest part lands, so it overstates progress while earlier parts are missing.
     * Summing the lengths of the segments the checkpoint records is the only accurate value.
     */
    private fun segmentedCompletedBytes(job: DownloadJob): Long? {
        val segments = prefs.effective(job).segments
        if (segments <= 1 || job.totalBytes <= 0) return null
        val plan = segmentedPlan(job, segments)
        val checkpoint = SegmentCheckpoint(partial(job.id))
        // Indices only describe the same bytes for the same plan; a checkpoint written for
        // another plan (or by a manifest transfer) must not be read as byte-range progress.
        if (checkpoint.planSignature() != "${job.totalBytes}/${plan.requests.size}") return null
        val completed = checkpoint.completedSegments()
        if (completed.isEmpty()) return null
        return completed.sumOf { plan.requests.getOrNull(it)?.byteRangeLength ?: 0L }
    }

    private fun removePartial(id: String) {
        liveProgressBytes.remove(id)
        removePartialFiles(partial(id))
        File(tempDir, "$id.parts").deleteRecursively()
        File(tempDir, "$id.pub").deleteRecursively()
        tempDir.listFiles()?.forEach { candidate ->
            if (candidate.name.startsWith(".muxer-stage-$id-") ||
                candidate.name.startsWith(".muxer-part-$id-") ||
                candidate.name.startsWith(".fetch-$id-")
            ) {
                candidate.deleteRecursively()
            }
        }
    }

    /** Discards the partial file and every sidecar (validator, segment checkpoint, staging). */
    private fun removePartialFiles(file: File) {
        file.delete()
        File(file.parentFile, file.nameWithoutExtension + ".ts").delete()
        DirectTransfer.validatorFile(file).delete()
        File(file.path + ".segments").delete()
        SegmentCheckpoint.stagingFiles(file).forEach { it.delete() }
    }

    private companion object {
        const val MAX_RETRY_AFTER_MS = 5 * 60 * 1000L

        /** Maximum simultaneous segment fetches across every running job. */
        const val GLOBAL_MAX_SEGMENTS = 16

        /** Minimum spacing between progress writes to the job store (1.2 s). */
        const val PROGRESS_DB_INTERVAL_NS = 1_200_000_000L

        /** Smallest useful byte-range segment; keeps small files from being over-segmented. */
        const val MIN_SEGMENT_BYTES = 512L * 1024L

        /** Shown on a job parked by the Wi-Fi-only preference. */
        const val WAITING_FOR_WIFI = "Waiting for Wi-Fi."

        val interruptedStates = setOf(
            DownloadState.QUEUED,
            DownloadState.RUNNING,
            DownloadState.RETRY_PENDING,
            DownloadState.FINALIZING,
        )
        val startAllStates = setOf(
            DownloadState.PAUSED,
            DownloadState.HELD,
            DownloadState.FAILED,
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
