package com.hyperdm.storage.torrent

import com.hyperdm.downloads.torrent.TorrentAutoSavePolicy
import com.hyperdm.downloads.torrent.TorrentBoundaryPriorityPolicy
import com.hyperdm.downloads.torrent.TorrentDuplicateDetection
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TorrentFileEntry
import com.hyperdm.downloads.torrent.TorrentInfoHash
import com.hyperdm.downloads.torrent.TorrentJobState
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TorrentPriority
import com.hyperdm.downloads.torrent.TorrentStateMachine
import com.hyperdm.downloads.torrent.TrackerConfig
import com.hyperdm.downloads.torrent.TrackerSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Result of a conditional write ([TorrentJobRepository.updateStatus] and friends). */
sealed interface TorrentJobUpdateResult {
    /** The write was applied. */
    data object Applied : TorrentJobUpdateResult

    /** No job exists for the requested info hash. */
    data object NotFound : TorrentJobUpdateResult

    /** The write was refused; [error] is user-safe and never carries a raw URI or credential. */
    data class Rejected(val error: TorrentError) : TorrentJobUpdateResult
}

/** Partial progress update; null fields keep the stored value. All supplied values are non-negative. */
data class TorrentProgressUpdate(
    val downloadedBytes: Long? = null,
    val uploadedBytes: Long? = null,
    val totalBytes: Long? = null,
    val downloadRateBytesPerSec: Long? = null,
    val uploadRateBytesPerSec: Long? = null,
    val peerCount: Int? = null,
    val seedCount: Int? = null,
) {
    init {
        require(downloadedBytes == null || downloadedBytes >= 0L) { "Downloaded bytes must not be negative" }
        require(uploadedBytes == null || uploadedBytes >= 0L) { "Uploaded bytes must not be negative" }
        require(totalBytes == null || totalBytes >= 0L) { "Total bytes must not be negative" }
        require(downloadRateBytesPerSec == null || downloadRateBytesPerSec >= 0L) {
            "Download rate must not be negative"
        }
        require(uploadRateBytesPerSec == null || uploadRateBytesPerSec >= 0L) {
            "Upload rate must not be negative"
        }
        require(peerCount == null || peerCount >= 0) { "Peer count must not be negative" }
        require(seedCount == null || seedCount >= 0) { "Seed count must not be negative" }
    }
}

/**
 * Persistence contract for torrent jobs.
 *
 * Reads, [upsert] and [delete] suspend through the underlying Room DAO and propagate database
 * failures as exceptions (cancellation is never swallowed). Conditional writes return a
 * [TorrentJobUpdateResult] instead of throwing for missing jobs or refused transitions.
 *
 * `infoHash` is matched by canonical key for exact lookups; [findOverlapping] and
 * [findDuplicate] apply [TorrentInfoHash.overlaps] so hybrid torrents conflict with both their
 * v1-only and v2-only forms (2.10.2). No method logs or returns raw magnet URIs.
 */
interface TorrentJobRepository {

    /**
     * Transactionally writes [state] (job row + all file rows + all tracker rows), replacing
     * any previous rows for the same canonical key. When [policy] is null the stored policy is
     * kept (or [TorrentJobPolicy.DEFAULT] for a new job).
     */
    suspend fun upsert(state: TorrentJobState, policy: TorrentJobPolicy? = null)

    suspend fun getByInfoHash(infoHash: TorrentInfoHash): TorrentJobState?

    suspend fun getById(jobId: String): TorrentJobState?

    suspend fun getAll(): List<TorrentJobState>

    fun observeAll(): Flow<List<TorrentJobState>>

    fun observeByInfoHash(infoHash: TorrentInfoHash): Flow<TorrentJobState?>

    /** Jobs sharing any v1/v2 info hash with [infoHash], oldest first (`addedAt ASC`). */
    suspend fun findOverlapping(infoHash: TorrentInfoHash): List<TorrentJobState>

    /**
     * First existing job overlapping [infoHash] by [TorrentInfoHash.overlaps], or null when no
     * duplicate exists. Removed jobs are absent and therefore never duplicates.
     */
    suspend fun findDuplicate(infoHash: TorrentInfoHash): TorrentJobState?

    /** Deletes the job and its file/tracker rows; true when a job row existed. */
    suspend fun delete(infoHash: TorrentInfoHash): Boolean

    /**
     * Applies [status] after validating [TorrentStateMachine] and the error invariants
     * (`FAILED` requires [error]; other statuses forbid it). Same-state refreshes are allowed.
     * [updatedAt] defaults to the repository clock.
     */
    suspend fun updateStatus(
        infoHash: TorrentInfoHash,
        status: TorrentJobStatus,
        error: TorrentError? = null,
        updatedAt: Long? = null,
    ): TorrentJobUpdateResult

    /** Updates progress/rate/peer fields in one statement; null fields are left unchanged. */
    suspend fun updateProgress(
        infoHash: TorrentInfoHash,
        update: TorrentProgressUpdate,
        updatedAt: Long? = null,
    ): TorrentJobUpdateResult

    suspend fun getPolicy(infoHash: TorrentInfoHash): TorrentJobPolicy?

    /** Replaces the persisted first/last-piece and auto-save policy for an existing job. */
    suspend fun updatePolicy(
        infoHash: TorrentInfoHash,
        policy: TorrentJobPolicy,
        updatedAt: Long? = null,
    ): TorrentJobUpdateResult
}

/**
 * Room-backed [TorrentJobRepository] over [TorrentDao].
 *
 * Mapping is defensive on read: rows written by an older or externally modified database that
 * violate [TorrentJobState] invariants are normalized (clamped negatives, cleared inconsistent
 * error payloads, skipped unsafe file paths or unsupported tracker URLs) or skipped entirely
 * when no usable info hash exists, so a corrupt row can never crash the job list.
 */
class RoomTorrentJobRepository(
    private val dao: TorrentDao,
    private val clock: () -> Long = System::currentTimeMillis,
) : TorrentJobRepository {

    override suspend fun upsert(state: TorrentJobState, policy: TorrentJobPolicy?) {
        val key = state.infoHash.canonicalKey
        val resolvedPolicy = policy ?: dao.getJob(key)?.toPolicy() ?: TorrentJobPolicy.DEFAULT
        val job = state.toEntity(resolvedPolicy)
        val files = state.files
            .sortedBy { entry -> entry.index }
            .map { entry -> entry.toEntity(key) }
        val trackers = state.trackers.mapIndexed { position, tracker ->
            tracker.toEntity(key, position)
        }
        dao.replaceJobGraph(job, files, trackers)
    }

    override suspend fun getByInfoHash(infoHash: TorrentInfoHash): TorrentJobState? =
        dao.getJobGraph(infoHash.canonicalKey)?.toDomain()

    override suspend fun getById(jobId: String): TorrentJobState? =
        dao.getJobGraphById(jobId)?.toDomain()

    override suspend fun getAll(): List<TorrentJobState> =
        dao.getJobGraphs().mapNotNull { graph -> graph.toDomain() }

    override fun observeAll(): Flow<List<TorrentJobState>> =
        dao.observeJobGraphs().map { graphs -> graphs.mapNotNull { graph -> graph.toDomain() } }

    override fun observeByInfoHash(infoHash: TorrentInfoHash): Flow<TorrentJobState?> =
        dao.observeJobGraph(infoHash.canonicalKey).map { graph -> graph?.toDomain() }

    override suspend fun findOverlapping(infoHash: TorrentInfoHash): List<TorrentJobState> =
        overlappingStates(infoHash)

    override suspend fun findDuplicate(infoHash: TorrentInfoHash): TorrentJobState? =
        TorrentDuplicateDetection.findDuplicate(infoHash, overlappingStates(infoHash))

    override suspend fun delete(infoHash: TorrentInfoHash): Boolean =
        dao.deleteJobGraph(infoHash.canonicalKey)

    override suspend fun updateStatus(
        infoHash: TorrentInfoHash,
        status: TorrentJobStatus,
        error: TorrentError?,
        updatedAt: Long?,
    ): TorrentJobUpdateResult {
        if (status == TorrentJobStatus.FAILED && error == null) {
            return TorrentJobUpdateResult.Rejected(
                TorrentError(TorrentErrorCode.INVALID_STATE, "A failed job must carry a TorrentError."),
            )
        }
        if (status != TorrentJobStatus.FAILED && error != null) {
            return TorrentJobUpdateResult.Rejected(
                TorrentError(TorrentErrorCode.INVALID_STATE, "Only a failed job may carry an error."),
            )
        }
        val key = infoHash.canonicalKey
        val job = dao.getJob(key) ?: return TorrentJobUpdateResult.NotFound
        val current = parseStatus(job.status)
        if (status != current && !TorrentStateMachine.canTransition(current, status)) {
            return TorrentJobUpdateResult.Rejected(
                TorrentError(
                    TorrentErrorCode.INVALID_STATE,
                    "A torrent cannot move from ${current.name} to ${status.name}.",
                ),
            )
        }
        val updatedRows = dao.updateStatusIfCurrent(
            infoHashKey = key,
            expectedStatus = job.status,
            status = status.name,
            errorCode = error?.code?.name,
            errorMessage = error?.message,
            errorRetryable = error?.retryable ?: false,
            updatedAt = updatedAt ?: clock(),
        )
        if (updatedRows > 0) return TorrentJobUpdateResult.Applied
        // The row disappeared or its status changed between the read and the compare-and-set.
        return if (dao.getJob(key) == null) {
            TorrentJobUpdateResult.NotFound
        } else {
            TorrentJobUpdateResult.Rejected(
                TorrentError(
                    TorrentErrorCode.INVALID_STATE,
                    "The torrent changed while it was being updated.",
                    retryable = true,
                ),
            )
        }
    }

    override suspend fun updateProgress(
        infoHash: TorrentInfoHash,
        update: TorrentProgressUpdate,
        updatedAt: Long?,
    ): TorrentJobUpdateResult {
        val updatedRows = dao.updateProgress(
            infoHashKey = infoHash.canonicalKey,
            downloadedBytes = update.downloadedBytes,
            uploadedBytes = update.uploadedBytes,
            totalBytes = update.totalBytes,
            downloadRateBytesPerSec = update.downloadRateBytesPerSec,
            uploadRateBytesPerSec = update.uploadRateBytesPerSec,
            peerCount = update.peerCount,
            seedCount = update.seedCount,
            updatedAt = updatedAt ?: clock(),
        )
        return if (updatedRows > 0) TorrentJobUpdateResult.Applied else TorrentJobUpdateResult.NotFound
    }

    override suspend fun getPolicy(infoHash: TorrentInfoHash): TorrentJobPolicy? =
        dao.getJob(infoHash.canonicalKey)?.toPolicy()

    override suspend fun updatePolicy(
        infoHash: TorrentInfoHash,
        policy: TorrentJobPolicy,
        updatedAt: Long?,
    ): TorrentJobUpdateResult {
        val updatedRows = dao.updatePolicy(
            infoHashKey = infoHash.canonicalKey,
            prioritizeFirstPiece = policy.boundaryPriority.prioritizeFirstPiece,
            prioritizeLastPiece = policy.boundaryPriority.prioritizeLastPiece,
            boundaryPieceCount = policy.boundaryPriority.boundaryPieceCount,
            priority = policy.boundaryPriority.priority.name,
            autoSaveEnabled = policy.autoSave.enabled,
            autoSaveFolderUri = policy.autoSave.folderUri,
            updatedAt = updatedAt ?: clock(),
        )
        return if (updatedRows > 0) TorrentJobUpdateResult.Applied else TorrentJobUpdateResult.NotFound
    }

    private suspend fun overlappingStates(infoHash: TorrentInfoHash): List<TorrentJobState> =
        dao.getOverlappingJobGraphs(infoHash.v1, infoHash.v2)
            .mapNotNull { graph -> graph.toDomain() }

    private fun TorrentJobState.toEntity(policy: TorrentJobPolicy): TorrentJobEntity {
        val failedError = error.takeIf { status == TorrentJobStatus.FAILED }
        val boundary = policy.boundaryPriority
        val autoSave = policy.autoSave
        return TorrentJobEntity(
            infoHashKey = infoHash.canonicalKey,
            jobId = id,
            infoHashV1 = infoHash.v1,
            infoHashV2 = infoHash.v2,
            displayName = displayName,
            status = status.name,
            saveDirectory = saveDirectory,
            totalBytes = totalBytes,
            downloadedBytes = downloadedBytes,
            uploadedBytes = uploadedBytes,
            pieceCount = pieceCount,
            pieceSizeBytes = pieceSizeBytes,
            downloadRateBytesPerSec = downloadRateBytesPerSec,
            uploadRateBytesPerSec = uploadRateBytesPerSec,
            peerCount = peerCount,
            seedCount = seedCount,
            errorCode = failedError?.code?.name,
            errorMessage = failedError?.message,
            errorRetryable = failedError?.retryable ?: false,
            addedAt = addedAt,
            updatedAt = updatedAt,
            boundaryPrioritizeFirstPiece = boundary.prioritizeFirstPiece,
            boundaryPrioritizeLastPiece = boundary.prioritizeLastPiece,
            boundaryPieceCount = boundary.boundaryPieceCount,
            boundaryPriority = boundary.priority.name,
            autoSaveEnabled = autoSave.enabled,
            autoSaveFolderUri = autoSave.folderUri,
        )
    }

    private fun TorrentFileEntry.toEntity(jobKey: String): TorrentFileEntity = TorrentFileEntity(
        jobKey = jobKey,
        fileIndex = index,
        path = path,
        sizeBytes = sizeBytes,
        downloadedBytes = downloadedBytes,
        priority = priority.name,
    )

    private fun TrackerConfig.toEntity(jobKey: String, position: Int): TorrentTrackerEntity =
        TorrentTrackerEntity(
            jobKey = jobKey,
            position = position,
            url = url,
            tier = tier,
            enabled = enabled,
            source = source.name,
        )

    private fun TorrentJobWithChildren.toDomain(): TorrentJobState? = runCatching {
        val v1 = job.infoHashV1
        val v2 = job.infoHashV2
        val infoHash = TorrentInfoHash.of(v1, v2) ?: return null
        val status = parseStatus(job.status)
        val pieces = job.pieceCount.coerceAtLeast(0)
        val pieceSize = job.pieceSizeBytes.coerceAtLeast(0L)
        val usablePieceCount = if (pieces > 0 && pieceSize <= 0L) 0 else pieces
        val error = if (status == TorrentJobStatus.FAILED) {
            val code = job.errorCode
                ?.let { stored -> runCatching { TorrentErrorCode.valueOf(stored) }.getOrNull() }
                ?: TorrentErrorCode.STORAGE_ERROR
            val message = job.errorMessage?.takeIf { it.isNotBlank() } ?: "Torrent failed."
            TorrentError(code = code, message = message, retryable = job.errorRetryable)
        } else {
            null
        }
        TorrentJobState(
            id = job.jobId.takeIf { it.isNotBlank() } ?: job.infoHashKey,
            infoHash = infoHash,
            displayName = job.displayName.takeIf { it.isNotBlank() } ?: "Untitled torrent",
            status = status,
            saveDirectory = job.saveDirectory?.takeIf { it.isNotBlank() },
            totalBytes = job.totalBytes.coerceAtLeast(0L),
            downloadedBytes = job.downloadedBytes.coerceAtLeast(0L),
            uploadedBytes = job.uploadedBytes.coerceAtLeast(0L),
            pieceCount = usablePieceCount,
            pieceSizeBytes = pieceSize,
            files = files
                .sortedBy { row -> row.fileIndex }
                .mapNotNull { row -> row.toDomain() }
                .distinctBy { entry -> entry.index },
            trackers = trackers
                .sortedBy { row -> row.position }
                .mapNotNull { row -> row.toDomain() },
            downloadRateBytesPerSec = job.downloadRateBytesPerSec.coerceAtLeast(0L),
            uploadRateBytesPerSec = job.uploadRateBytesPerSec.coerceAtLeast(0L),
            peerCount = job.peerCount.coerceAtLeast(0),
            seedCount = job.seedCount.coerceAtLeast(0),
            error = error,
            addedAt = job.addedAt,
            updatedAt = job.updatedAt,
        )
    }.getOrNull()

    private fun TorrentFileEntity.toDomain(): TorrentFileEntry? = runCatching {
        TorrentFileEntry(
            index = fileIndex,
            path = path,
            sizeBytes = sizeBytes.coerceAtLeast(0L),
            downloadedBytes = downloadedBytes.coerceAtLeast(0L),
            priority = runCatching { TorrentPriority.valueOf(priority) }
                .getOrDefault(TorrentPriority.NORMAL),
        )
    }.getOrNull()

    private fun TorrentTrackerEntity.toDomain(): TrackerConfig? {
        if (tier < 0) return null
        return TrackerConfig.parse(
            raw = url,
            tier = tier,
            enabled = enabled,
            source = runCatching { TrackerSource.valueOf(source) }
                .getOrDefault(TrackerSource.TORRENT),
        )
    }

    private fun TorrentJobEntity.toPolicy(): TorrentJobPolicy {
        val boundaryPriority = runCatching {
            TorrentBoundaryPriorityPolicy(
                prioritizeFirstPiece = boundaryPrioritizeFirstPiece,
                prioritizeLastPiece = boundaryPrioritizeLastPiece,
                boundaryPieceCount = boundaryPieceCount.coerceAtLeast(1),
                priority = TorrentPriority.valueOf(boundaryPriority)
                    .takeUnless { it == TorrentPriority.SKIP } ?: TorrentPriority.MAXIMUM,
            )
        }.getOrDefault(TorrentBoundaryPriorityPolicy())
        val autoSave = if (autoSaveEnabled && !autoSaveFolderUri.isNullOrBlank()) {
            TorrentAutoSavePolicy(enabled = true, folderUri = autoSaveFolderUri)
        } else {
            TorrentAutoSavePolicy.OFF
        }
        return TorrentJobPolicy(boundaryPriority = boundaryPriority, autoSave = autoSave)
    }

    private fun parseStatus(stored: String): TorrentJobStatus =
        runCatching { TorrentJobStatus.valueOf(stored) }.getOrDefault(TorrentJobStatus.QUEUED)
}
