package com.hyperdm.app.sdk

import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * In-memory [DownloadJobRepository] mirroring `RoomDownloadJobRepository`: upsert replaces the row
 * with the same id, [observeAll] replays the current table to every collector. [failure] makes
 * every suspend call throw so the gateway's failure mapping can be exercised.
 */
internal class FakeSdkJobRepository : DownloadJobRepository {

    private val jobs = MutableStateFlow<List<DownloadJob>>(emptyList())
    var failure: Exception? = null

    override suspend fun upsert(job: DownloadJob) {
        failure?.let { throw it }
        upsertInternal(job)
    }

    override suspend fun get(id: String): DownloadJob? {
        failure?.let { throw it }
        return current(id)
    }

    override suspend fun getAll(): List<DownloadJob> {
        failure?.let { throw it }
        return jobs.value
    }

    override fun observeAll(): Flow<List<DownloadJob>> = jobs

    override suspend fun remove(id: String) {
        failure?.let { throw it }
        removeInternal(id)
    }

    /** Engine-side write that bypasses [failure], like the real queue writing the Room table. */
    fun upsertInternal(job: DownloadJob) {
        jobs.value = jobs.value.filterNot { it.id == job.id } + job
    }

    fun removeInternal(id: String) {
        jobs.value = jobs.value.filterNot { it.id == id }
    }

    fun seed(vararg seeded: DownloadJob) {
        seeded.forEach(::upsertInternal)
    }

    fun current(id: String): DownloadJob? = jobs.value.firstOrNull { it.id == id }

    fun snapshot(): List<DownloadJob> = jobs.value

    /** Simulates a progress/state write by the engine's transfer runner. */
    fun advance(
        id: String,
        state: DownloadState,
        downloadedBytes: Long = 0L,
        totalBytes: Long = 0L,
        stamp: Long = (current(id)?.updatedAt ?: 0L) + 1L,
    ) {
        val job = current(id) ?: return
        upsertInternal(
            job.copy(
                state = state,
                downloadedBytes = downloadedBytes,
                totalBytes = totalBytes,
                updatedAt = stamp,
            ),
        )
    }
}

/**
 * Fake [SdkDownloadQueuePort] reproducing the transitions of the real `DownloadQueue` against a
 * [FakeSdkJobRepository]: enqueue is a no-op for a known id, pause only acts on
 * QUEUED/RUNNING/RETRY_PENDING, retry only restarts PAUSED, promoteHeld only starts HELD, and
 * cancel removes a non-COMPLETED row (deleting its partial file).
 */
internal class FakeSdkQueuePort(private val repository: FakeSdkJobRepository) : SdkDownloadQueuePort {

    val enqueued = mutableListOf<DownloadJob>()
    val pauseCalls = mutableListOf<String>()
    val resumePausedCalls = mutableListOf<String>()
    val startHeldCalls = mutableListOf<String>()
    val cancelCalls = mutableListOf<String>()

    /** Simulates the Wi-Fi-only preference parking a wifiOnly job as HELD. */
    var parkWifiOnlyJobs: Boolean = false

    /** When false, resumePaused/startHeld report the engine refused the restart. */
    var acceptRestart: Boolean = true

    /** When true, enqueue records the call but persists nothing (engine dropped the job). */
    var dropEnqueue: Boolean = false

    /** When true, cancel finds the job COMPLETED and leaves the row untouched. */
    var completeOnCancel: Boolean = false

    var enqueueFailure: Exception? = null

    override suspend fun enqueue(job: DownloadJob) {
        enqueued.add(job)
        enqueueFailure?.let { throw it }
        if (dropEnqueue) return
        // DownloadQueue.enqueue: `if (repo.get(job.id) == null) startLocked(prepared)`.
        if (repository.current(job.id) != null) return
        val state = if (parkWifiOnlyJobs && job.options.wifiOnly == true) {
            DownloadState.HELD
        } else {
            DownloadState.QUEUED
        }
        repository.upsertInternal(job.copy(state = state, updatedAt = job.updatedAt + 1L))
    }

    override suspend fun pause(id: String) {
        pauseCalls.add(id)
        val job = repository.current(id) ?: return
        if (job.state !in PAUSEABLE) return
        repository.upsertInternal(job.copy(state = DownloadState.PAUSED, updatedAt = job.updatedAt + 1L))
    }

    override suspend fun resumePaused(id: String): Boolean {
        resumePausedCalls.add(id)
        val job = repository.current(id) ?: return false
        if (job.state != DownloadState.PAUSED || !acceptRestart) return false
        repository.upsertInternal(job.copy(state = DownloadState.QUEUED, updatedAt = job.updatedAt + 1L))
        return true
    }

    override suspend fun startHeld(id: String): Boolean {
        startHeldCalls.add(id)
        val job = repository.current(id) ?: return false
        if (job.state != DownloadState.HELD || !acceptRestart) return false
        repository.upsertInternal(job.copy(state = DownloadState.QUEUED, updatedAt = job.updatedAt + 1L))
        return true
    }

    override suspend fun cancel(id: String) {
        cancelCalls.add(id)
        val job = repository.current(id) ?: return
        if (completeOnCancel) {
            repository.upsertInternal(job.copy(state = DownloadState.COMPLETED))
            return
        }
        if (job.state != DownloadState.COMPLETED) repository.removeInternal(id)
    }

    private companion object {
        val PAUSEABLE = setOf(
            DownloadState.QUEUED,
            DownloadState.RUNNING,
            DownloadState.RETRY_PENDING,
        )
    }
}

internal const val TEST_RESULT_AUTHORITY = "com.hyperdm.app.fileprovider"

internal fun engineSdkGateway(
    repository: FakeSdkJobRepository,
    queue: FakeSdkQueuePort,
    authority: String = TEST_RESULT_AUTHORITY,
    now: Long = 1_000L,
    id: String = "fixed",
): EngineSdkDownloadGateway = EngineSdkDownloadGateway(
    repository = repository,
    queue = queue,
    resultContentAuthority = authority,
    nowMillis = { now },
    newId = { id },
)

internal fun engineJob(
    id: String,
    state: DownloadState = DownloadState.QUEUED,
    url: String = "https://cdn.example/media/$id.mp4?token=secret-signature",
    fileName: String = "$id.mp4",
    downloadedBytes: Long = 0L,
    totalBytes: Long = 0L,
    tempPath: String? = null,
    publishedUri: String? = null,
    createdAt: Long = 100L,
    updatedAt: Long = 200L,
): DownloadJob = DownloadJob(
    id = id,
    url = url,
    hostLabel = "cdn.example/…",
    fileName = fileName,
    state = state,
    totalBytes = totalBytes,
    downloadedBytes = downloadedBytes,
    tempPath = tempPath,
    publishedUri = publishedUri,
    destination = null,
    errorReason = null,
    createdAt = createdAt,
    updatedAt = updatedAt,
)
