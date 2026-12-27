package com.hyperdm.storage.torrent

import com.hyperdm.downloads.torrent.TorrentAutoSavePolicy
import com.hyperdm.downloads.torrent.TorrentBoundaryPriorityPolicy
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TorrentFileEntry
import com.hyperdm.downloads.torrent.TorrentInfoHash
import com.hyperdm.downloads.torrent.TorrentJobState
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TorrentPriority
import com.hyperdm.downloads.torrent.TrackerConfig
import com.hyperdm.downloads.torrent.TrackerSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

internal val V1_A = "a".repeat(40)
internal val V1_B = "b".repeat(40)
internal val V2_C = "c".repeat(64)
internal val V2_D = "d".repeat(64)

internal fun sampleFiles(): List<TorrentFileEntry> = listOf(
    TorrentFileEntry(
        index = 0,
        path = "readme.txt",
        sizeBytes = 100L,
        downloadedBytes = 100L,
        priority = TorrentPriority.SKIP,
    ),
    TorrentFileEntry(
        index = 1,
        path = "folder/cover.jpg",
        sizeBytes = 50L,
        downloadedBytes = 0L,
        priority = TorrentPriority.LOW,
    ),
    TorrentFileEntry(
        index = 2,
        path = "folder/video.mkv",
        sizeBytes = 2_000L,
        downloadedBytes = 500L,
        priority = TorrentPriority.HIGH,
    ),
)

internal fun sampleTrackers(): List<TrackerConfig> = listOf(
    TrackerConfig(
        url = "udp://tracker.example:80/announce",
        tier = 0,
        enabled = true,
        source = TrackerSource.TORRENT,
    ),
    TrackerConfig(
        url = "https://backup.example/announce",
        tier = 1,
        enabled = false,
        source = TrackerSource.USER,
    ),
    TrackerConfig(
        url = "https://defaults.example/announce",
        tier = 0,
        enabled = true,
        source = TrackerSource.DEFAULT_LIST,
    ),
)

internal fun sampleState(
    infoHash: TorrentInfoHash = TorrentInfoHash(v1 = V1_A),
    id: String = "torrent-1",
    displayName: String = "Sample torrent",
    status: TorrentJobStatus = TorrentJobStatus.DOWNLOADING,
    error: TorrentError? = null,
    addedAt: Long = 100L,
    updatedAt: Long = 200L,
): TorrentJobState = TorrentJobState(
    id = id,
    infoHash = infoHash,
    displayName = displayName,
    status = status,
    saveDirectory = "content://com.android.externalstorage.documents/tree/primary%3ADownload",
    totalBytes = 2_150L,
    downloadedBytes = 600L,
    uploadedBytes = 25L,
    pieceCount = 8,
    pieceSizeBytes = 512L,
    files = sampleFiles(),
    trackers = sampleTrackers(),
    downloadRateBytesPerSec = 1_024L,
    uploadRateBytesPerSec = 64L,
    peerCount = 12,
    seedCount = 4,
    error = error,
    addedAt = addedAt,
    updatedAt = updatedAt,
)

internal val samplePolicy = TorrentJobPolicy(
    boundaryPriority = TorrentBoundaryPriorityPolicy(
        prioritizeFirstPiece = false,
        prioritizeLastPiece = true,
        boundaryPieceCount = 3,
        priority = TorrentPriority.HIGH,
    ),
    autoSave = TorrentAutoSavePolicy(
        enabled = true,
        folderUri = "content://com.android.externalstorage.documents/tree/primary%3ATorrents",
    ),
)

/**
 * In-memory [TorrentDao] following the module's existing pure-JVM repository-test pattern
 * (`RoomDownloadJobRepositoryTest` uses a fake DAO because `:storage` unit tests have no
 * Robolectric/Room runtime test dependencies). Query semantics mirror the SQL in [TorrentDao].
 */
internal class FakeTorrentDao : TorrentDao() {

    val jobs = linkedMapOf<String, TorrentJobEntity>()
    val filesByJob = mutableMapOf<String, MutableList<TorrentFileEntity>>()
    val trackersByJob = mutableMapOf<String, MutableList<TorrentTrackerEntity>>()

    private val revisions = MutableStateFlow(0L)

    /** Test hook invoked inside [updateStatusIfCurrent] before the compare-and-set check. */
    var beforeConditionalStatusUpdate: (() -> Unit)? = null

    private fun bump() {
        revisions.value += 1
    }

    private fun graph(key: String): TorrentJobWithChildren? {
        val job = jobs[key] ?: return null
        return TorrentJobWithChildren(
            job = job,
            files = filesByJob[key]?.toList() ?: emptyList(),
            trackers = trackersByJob[key]?.toList() ?: emptyList(),
        )
    }

    private fun sortedNewestFirst(): List<TorrentJobWithChildren> = jobs.values
        .mapNotNull { job -> graph(job.infoHashKey) }
        .sortedWith(compareByDescending<TorrentJobWithChildren> { it.job.addedAt }.thenBy { it.job.infoHashKey })

    override fun observeJobGraphs(): Flow<List<TorrentJobWithChildren>> =
        revisions.map { sortedNewestFirst() }

    override fun observeJobGraph(infoHashKey: String): Flow<TorrentJobWithChildren?> =
        revisions.map { graph(infoHashKey) }

    override suspend fun getJobGraph(infoHashKey: String): TorrentJobWithChildren? = graph(infoHashKey)

    override suspend fun getJobGraphById(jobId: String): TorrentJobWithChildren? =
        jobs.values.firstOrNull { job -> job.jobId == jobId }?.let { job -> graph(job.infoHashKey) }

    override suspend fun getJobGraphs(): List<TorrentJobWithChildren> = sortedNewestFirst()

    override suspend fun getOverlappingJobGraphs(v1: String?, v2: String?): List<TorrentJobWithChildren> =
        jobs.values
            .filter { job ->
                (job.infoHashV1 != null && job.infoHashV1 == v1) ||
                    (job.infoHashV2 != null && job.infoHashV2 == v2)
            }
            .sortedWith(compareBy<TorrentJobEntity> { it.addedAt }.thenBy { it.infoHashKey })
            .mapNotNull { job -> graph(job.infoHashKey) }

    override suspend fun getJob(infoHashKey: String): TorrentJobEntity? = jobs[infoHashKey]

    override suspend fun upsertJob(job: TorrentJobEntity) {
        jobs[job.infoHashKey] = job
        bump()
    }

    override suspend fun insertFiles(files: List<TorrentFileEntity>) {
        for (file in files) {
            val rows = filesByJob.getOrPut(file.jobKey) { mutableListOf() }
            rows.removeAll { existing -> existing.fileIndex == file.fileIndex }
            rows.add(file)
        }
        bump()
    }

    override suspend fun insertTrackers(trackers: List<TorrentTrackerEntity>) {
        for (tracker in trackers) {
            val rows = trackersByJob.getOrPut(tracker.jobKey) { mutableListOf() }
            rows.removeAll { existing -> existing.position == tracker.position }
            rows.add(tracker)
        }
        bump()
    }

    override suspend fun deleteFiles(jobKey: String) {
        filesByJob.remove(jobKey)
        bump()
    }

    override suspend fun deleteTrackers(jobKey: String) {
        trackersByJob.remove(jobKey)
        bump()
    }

    override suspend fun deleteJob(infoHashKey: String): Int {
        val removed = jobs.remove(infoHashKey) != null
        bump()
        return if (removed) 1 else 0
    }

    override suspend fun updateStatusIfCurrent(
        infoHashKey: String,
        expectedStatus: String,
        status: String,
        errorCode: String?,
        errorMessage: String?,
        errorRetryable: Boolean,
        updatedAt: Long,
    ): Int {
        beforeConditionalStatusUpdate?.invoke()
        val job = jobs[infoHashKey] ?: return 0
        if (job.status != expectedStatus) return 0
        jobs[infoHashKey] = job.copy(
            status = status,
            errorCode = errorCode,
            errorMessage = errorMessage,
            errorRetryable = errorRetryable,
            updatedAt = updatedAt,
        )
        bump()
        return 1
    }

    override suspend fun updateProgress(
        infoHashKey: String,
        downloadedBytes: Long?,
        uploadedBytes: Long?,
        totalBytes: Long?,
        downloadRateBytesPerSec: Long?,
        uploadRateBytesPerSec: Long?,
        peerCount: Int?,
        seedCount: Int?,
        updatedAt: Long,
    ): Int {
        val job = jobs[infoHashKey] ?: return 0
        jobs[infoHashKey] = job.copy(
            downloadedBytes = downloadedBytes ?: job.downloadedBytes,
            uploadedBytes = uploadedBytes ?: job.uploadedBytes,
            totalBytes = totalBytes ?: job.totalBytes,
            downloadRateBytesPerSec = downloadRateBytesPerSec ?: job.downloadRateBytesPerSec,
            uploadRateBytesPerSec = uploadRateBytesPerSec ?: job.uploadRateBytesPerSec,
            peerCount = peerCount ?: job.peerCount,
            seedCount = seedCount ?: job.seedCount,
            updatedAt = updatedAt,
        )
        bump()
        return 1
    }

    override suspend fun updatePolicy(
        infoHashKey: String,
        prioritizeFirstPiece: Boolean,
        prioritizeLastPiece: Boolean,
        boundaryPieceCount: Int,
        priority: String,
        autoSaveEnabled: Boolean,
        autoSaveFolderUri: String?,
        updatedAt: Long,
    ): Int {
        val job = jobs[infoHashKey] ?: return 0
        jobs[infoHashKey] = job.copy(
            boundaryPrioritizeFirstPiece = prioritizeFirstPiece,
            boundaryPrioritizeLastPiece = prioritizeLastPiece,
            boundaryPieceCount = boundaryPieceCount,
            boundaryPriority = priority,
            autoSaveEnabled = autoSaveEnabled,
            autoSaveFolderUri = autoSaveFolderUri,
            updatedAt = updatedAt,
        )
        bump()
        return 1
    }
}

internal fun failedState(
    infoHash: TorrentInfoHash = TorrentInfoHash(v1 = V1_A),
    error: TorrentError = TorrentError(
        code = TorrentErrorCode.ENGINE_UNAVAILABLE,
        message = "No torrent engine is available.",
        retryable = true,
    ),
): TorrentJobState = sampleState(infoHash = infoHash, status = TorrentJobStatus.FAILED, error = error)
