package com.hyperdm.storage.torrent

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Room access for torrent jobs, files and trackers.
 *
 * Graph writes and deletes run inside [Transaction]-annotated methods so a job row never
 * exists without its file/tracker rows (or vice versa). Child rows are replaced as a whole on
 * every [replaceJobGraph]; partial per-child updates are not exposed.
 */
@Dao
abstract class TorrentDao {

    @Transaction
    @Query("SELECT * FROM torrents ORDER BY addedAt DESC, infoHashKey ASC")
    abstract fun observeJobGraphs(): Flow<List<TorrentJobWithChildren>>

    @Transaction
    @Query("SELECT * FROM torrents WHERE infoHashKey = :infoHashKey LIMIT 1")
    abstract fun observeJobGraph(infoHashKey: String): Flow<TorrentJobWithChildren?>

    @Transaction
    @Query("SELECT * FROM torrents WHERE infoHashKey = :infoHashKey LIMIT 1")
    abstract suspend fun getJobGraph(infoHashKey: String): TorrentJobWithChildren?

    @Transaction
    @Query("SELECT * FROM torrents WHERE jobId = :jobId LIMIT 1")
    abstract suspend fun getJobGraphById(jobId: String): TorrentJobWithChildren?

    @Transaction
    @Query("SELECT * FROM torrents ORDER BY addedAt DESC, infoHashKey ASC")
    abstract suspend fun getJobGraphs(): List<TorrentJobWithChildren>

    /**
     * Jobs sharing either info hash with the candidate; ordered by creation time
     * (`addedAt ASC`, then key) so duplicate detection picks the earliest job.
     */
    @Transaction
    @Query(
        "SELECT * FROM torrents WHERE " +
            "(infoHashV1 IS NOT NULL AND infoHashV1 = :v1) OR " +
            "(infoHashV2 IS NOT NULL AND infoHashV2 = :v2) " +
            "ORDER BY addedAt ASC, infoHashKey ASC",
    )
    abstract suspend fun getOverlappingJobGraphs(v1: String?, v2: String?): List<TorrentJobWithChildren>

    @Query("SELECT * FROM torrents WHERE infoHashKey = :infoHashKey LIMIT 1")
    abstract suspend fun getJob(infoHashKey: String): TorrentJobEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertJob(job: TorrentJobEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertFiles(files: List<TorrentFileEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertTrackers(trackers: List<TorrentTrackerEntity>)

    @Query("DELETE FROM torrent_files WHERE jobKey = :jobKey")
    abstract suspend fun deleteFiles(jobKey: String)

    @Query("DELETE FROM torrent_trackers WHERE jobKey = :jobKey")
    abstract suspend fun deleteTrackers(jobKey: String)

    @Query("DELETE FROM torrents WHERE infoHashKey = :infoHashKey")
    abstract suspend fun deleteJob(infoHashKey: String): Int

    /**
     * Compare-and-set status write: only updates when the stored status still equals
     * [expectedStatus], so a caller that validated a transition against a stale snapshot never
     * overwrites a newer state. Returns the number of rows changed (0 or 1).
     */
    @Query(
        "UPDATE torrents SET status = :status, errorCode = :errorCode, " +
            "errorMessage = :errorMessage, errorRetryable = :errorRetryable, " +
            "updatedAt = :updatedAt " +
            "WHERE infoHashKey = :infoHashKey AND status = :expectedStatus",
    )
    abstract suspend fun updateStatusIfCurrent(
        infoHashKey: String,
        expectedStatus: String,
        status: String,
        errorCode: String?,
        errorMessage: String?,
        errorRetryable: Boolean,
        updatedAt: Long,
    ): Int

    /** Updates only the supplied progress fields; null arguments leave the column unchanged. */
    @Query(
        "UPDATE torrents SET " +
            "downloadedBytes = COALESCE(:downloadedBytes, downloadedBytes), " +
            "uploadedBytes = COALESCE(:uploadedBytes, uploadedBytes), " +
            "totalBytes = COALESCE(:totalBytes, totalBytes), " +
            "downloadRateBytesPerSec = COALESCE(:downloadRateBytesPerSec, downloadRateBytesPerSec), " +
            "uploadRateBytesPerSec = COALESCE(:uploadRateBytesPerSec, uploadRateBytesPerSec), " +
            "peerCount = COALESCE(:peerCount, peerCount), " +
            "seedCount = COALESCE(:seedCount, seedCount), " +
            "updatedAt = :updatedAt " +
            "WHERE infoHashKey = :infoHashKey",
    )
    abstract suspend fun updateProgress(
        infoHashKey: String,
        downloadedBytes: Long?,
        uploadedBytes: Long?,
        totalBytes: Long?,
        downloadRateBytesPerSec: Long?,
        uploadRateBytesPerSec: Long?,
        peerCount: Int?,
        seedCount: Int?,
        updatedAt: Long,
    ): Int

    @Query(
        "UPDATE torrents SET " +
            "boundaryPrioritizeFirstPiece = :prioritizeFirstPiece, " +
            "boundaryPrioritizeLastPiece = :prioritizeLastPiece, " +
            "boundaryPieceCount = :boundaryPieceCount, " +
            "boundaryPriority = :priority, " +
            "autoSaveEnabled = :autoSaveEnabled, " +
            "autoSaveFolderUri = :autoSaveFolderUri, " +
            "updatedAt = :updatedAt " +
            "WHERE infoHashKey = :infoHashKey",
    )
    abstract suspend fun updatePolicy(
        infoHashKey: String,
        prioritizeFirstPiece: Boolean,
        prioritizeLastPiece: Boolean,
        boundaryPieceCount: Int,
        priority: String,
        autoSaveEnabled: Boolean,
        autoSaveFolderUri: String?,
        updatedAt: Long,
    ): Int

    /** Atomically replaces a job row and all of its file/tracker rows. */
    @Transaction
    open suspend fun replaceJobGraph(
        job: TorrentJobEntity,
        files: List<TorrentFileEntity>,
        trackers: List<TorrentTrackerEntity>,
    ) {
        upsertJob(job)
        deleteFiles(job.infoHashKey)
        if (files.isNotEmpty()) insertFiles(files)
        deleteTrackers(job.infoHashKey)
        if (trackers.isNotEmpty()) insertTrackers(trackers)
    }

    /** Atomically removes a job and its child rows; true when a job row existed. */
    @Transaction
    open suspend fun deleteJobGraph(infoHashKey: String): Boolean {
        val existed = getJob(infoHashKey) != null
        deleteFiles(infoHashKey)
        deleteTrackers(infoHashKey)
        deleteJob(infoHashKey)
        return existed
    }
}
