package com.hyperdm.app.features.torrent

import com.hyperdm.downloads.torrent.TorrentAddRequest
import com.hyperdm.downloads.torrent.TorrentAddResult
import com.hyperdm.downloads.torrent.TorrentEngine
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TorrentFileEntry
import com.hyperdm.downloads.torrent.TorrentInfoHash
import com.hyperdm.downloads.torrent.TorrentJobState
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TorrentOperationResult
import com.hyperdm.downloads.torrent.TorrentPriority
import com.hyperdm.downloads.torrent.TorrentRemovalMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf

/** Deterministic info hash for test jobs (40 lowercase hex characters). */
fun testInfoHash(seed: String): TorrentInfoHash {
    val hex = seed.hashCode().toLong().and(0xFFFFFFFFL).toString(16).padStart(8, '0')
    return TorrentInfoHash(v1 = hex.repeat(5))
}

/** Valid TorrentJobState builder with sensible defaults. */
fun testJob(
    id: String,
    name: String = "Torrent $id",
    status: TorrentJobStatus = TorrentJobStatus.DOWNLOADING,
    saveDirectory: String? = null,
    totalBytes: Long = 1_000L,
    downloadedBytes: Long = 250L,
    addedAt: Long = 1_000L,
    files: List<TorrentFileEntry> = emptyList(),
    peerCount: Int = 0,
    seedCount: Int = 0,
    downloadRateBytesPerSec: Long = 0L,
    error: TorrentError? = null,
): TorrentJobState = TorrentJobState(
    id = id,
    infoHash = testInfoHash(id),
    displayName = name,
    status = status,
    saveDirectory = saveDirectory,
    totalBytes = totalBytes,
    downloadedBytes = downloadedBytes,
    pieceCount = 1,
    pieceSizeBytes = 1_000L,
    files = files,
    downloadRateBytesPerSec = downloadRateBytesPerSec,
    peerCount = peerCount,
    seedCount = seedCount,
    error = if (status == TorrentJobStatus.FAILED) {
        error ?: TorrentError(TorrentErrorCode.NETWORK_UNAVAILABLE, "Network down.")
    } else {
        null
    },
    addedAt = addedAt,
    updatedAt = addedAt,
)

fun testError(code: TorrentErrorCode): TorrentError = TorrentError(code, "test failure")

/**
 * In-memory [TorrentEngine] fake for ViewModel tests. Records every call and returns the
 * configured results; the job stream is a [MutableStateFlow] unless a test swaps
 * [observeJobsFlow] (for example a shared flow that has not emitted yet).
 */
class FakeTorrentEngine : TorrentEngine {
    val jobsFlow = MutableStateFlow<List<TorrentJobState>>(emptyList())
    var observeJobsFlow: Flow<List<TorrentJobState>> = jobsFlow

    var addMagnetResult: TorrentAddResult? = null
    var addTorrentFileResult: TorrentAddResult? = null
    var addInfoHashResult: TorrentAddResult? = null
    var pauseResult: TorrentOperationResult? = null
    var resumeResult: TorrentOperationResult? = null
    var removeResult: TorrentOperationResult? = null
    var recheckResult: TorrentOperationResult? = null
    var prioritiesResult: TorrentOperationResult? = null

    val addMagnetCalls = mutableListOf<Pair<String, TorrentAddRequest>>()
    val addTorrentFileCalls = mutableListOf<Pair<ByteArray, TorrentAddRequest>>()
    val addInfoHashCalls = mutableListOf<Pair<TorrentInfoHash, TorrentAddRequest>>()
    val pauseCalls = mutableListOf<String>()
    val resumeCalls = mutableListOf<String>()
    val removeCalls = mutableListOf<Pair<String, TorrentRemovalMode>>()
    val recheckCalls = mutableListOf<String>()
    val priorityCalls = mutableListOf<Pair<String, Map<Int, TorrentPriority>>>()

    val totalAddCalls: Int
        get() = addMagnetCalls.size + addTorrentFileCalls.size + addInfoHashCalls.size

    override suspend fun addMagnet(magnetUri: String, request: TorrentAddRequest): TorrentAddResult {
        addMagnetCalls += magnetUri to request
        return addMagnetResult ?: TorrentAddResult.Added(
            testJob("magnet-${addMagnetCalls.size}", status = TorrentJobStatus.FETCHING_METADATA),
        )
    }

    override suspend fun addTorrentFile(
        torrentBytes: ByteArray,
        request: TorrentAddRequest,
    ): TorrentAddResult {
        addTorrentFileCalls += torrentBytes to request
        return addTorrentFileResult ?: TorrentAddResult.Added(
            testJob("file-${addTorrentFileCalls.size}", status = TorrentJobStatus.QUEUED),
        )
    }

    override suspend fun addInfoHash(
        infoHash: TorrentInfoHash,
        request: TorrentAddRequest,
    ): TorrentAddResult {
        addInfoHashCalls += infoHash to request
        return addInfoHashResult ?: TorrentAddResult.Added(
            testJob("hash-${addInfoHashCalls.size}", status = TorrentJobStatus.FETCHING_METADATA),
        )
    }

    override suspend fun pause(jobId: String): TorrentOperationResult {
        pauseCalls += jobId
        return pauseResult ?: TorrentOperationResult.Success(jobId)
    }

    override suspend fun resume(jobId: String): TorrentOperationResult {
        resumeCalls += jobId
        return resumeResult ?: TorrentOperationResult.Success(jobId)
    }

    override suspend fun remove(jobId: String, mode: TorrentRemovalMode): TorrentOperationResult {
        removeCalls += jobId to mode
        return removeResult ?: TorrentOperationResult.Success(jobId)
    }

    override suspend fun forceRecheck(jobId: String): TorrentOperationResult {
        recheckCalls += jobId
        return recheckResult ?: TorrentOperationResult.Success(jobId)
    }

    override suspend fun setFilePriorities(
        jobId: String,
        priorities: Map<Int, TorrentPriority>,
    ): TorrentOperationResult {
        priorityCalls += jobId to priorities
        return prioritiesResult ?: TorrentOperationResult.Success(jobId)
    }

    override fun observeJob(jobId: String): Flow<TorrentJobState> =
        flowOfNotNull(jobsFlow.value.firstOrNull { it.id == jobId })

    override fun observeJobs(): Flow<List<TorrentJobState>> = observeJobsFlow

    private fun flowOfNotNull(job: TorrentJobState?): Flow<TorrentJobState> =
        if (job == null) flowOf() else flowOf(job)
}
