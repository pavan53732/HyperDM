package com.hyperdm.storage.torrent

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import com.hyperdm.downloads.torrent.TorrentAutoSavePolicy
import com.hyperdm.downloads.torrent.TorrentBoundaryPriorityPolicy

/**
 * Room rows for Wave 11 torrent persistence (catalog 2.10.1–2.10.12).
 *
 * Identity is the frozen [com.hyperdm.downloads.torrent.TorrentInfoHash.canonicalKey], stored in
 * `infoHashKey`. The v1 and v2 hashes are kept in their own nullable columns so duplicate
 * detection can honor [com.hyperdm.downloads.torrent.TorrentInfoHash.overlaps]: a hybrid torrent
 * conflicts with both its v1-only and v2-only forms even though their canonical keys differ.
 *
 * Enums are stored by name (never renumbered). No magnet URI, web-seed URL, request header,
 * credential or page content is persisted here: the job snapshot model
 * ([com.hyperdm.downloads.torrent.TorrentJobState]) deliberately carries none of those. Tracker
 * URLs are persisted because a job must re-announce to its trackers; they are never logged.
 */
@Entity(
    tableName = "torrents",
    indices = [
        Index(value = ["jobId"]),
        Index(value = ["infoHashV1"]),
        Index(value = ["infoHashV2"]),
    ],
)
data class TorrentJobEntity(
    @PrimaryKey val infoHashKey: String,
    val jobId: String,
    val infoHashV1: String?,
    val infoHashV2: String?,
    val displayName: String,
    val status: String,
    val saveDirectory: String?,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val uploadedBytes: Long,
    val pieceCount: Int,
    val pieceSizeBytes: Long,
    val downloadRateBytesPerSec: Long,
    val uploadRateBytesPerSec: Long,
    val peerCount: Int,
    val seedCount: Int,
    val errorCode: String?,
    val errorMessage: String?,
    val errorRetryable: Boolean,
    val addedAt: Long,
    val updatedAt: Long,
    val boundaryPrioritizeFirstPiece: Boolean,
    val boundaryPrioritizeLastPiece: Boolean,
    val boundaryPieceCount: Int,
    val boundaryPriority: String,
    val autoSaveEnabled: Boolean,
    val autoSaveFolderUri: String?,
)

/**
 * One file inside a torrent job. `priority` carries the selection state: a file with
 * [com.hyperdm.downloads.torrent.TorrentPriority.SKIP] is unselected, so no separate redundant
 * `selected` column is stored.
 */
@Entity(tableName = "torrent_files", primaryKeys = ["jobKey", "fileIndex"])
data class TorrentFileEntity(
    val jobKey: String,
    val fileIndex: Int,
    val path: String,
    val sizeBytes: Long,
    val downloadedBytes: Long,
    val priority: String,
)

/**
 * One tracker entry for a job. `position` is the ordinal in the job's tracker list and keeps
 * the round-trip order stable; `tier` is the announce tier (priority).
 */
@Entity(tableName = "torrent_trackers", primaryKeys = ["jobKey", "position"])
data class TorrentTrackerEntity(
    val jobKey: String,
    val position: Int,
    val url: String,
    val tier: Int,
    val enabled: Boolean,
    val source: String,
)

/** A job row with its files and trackers loaded through Room relations. */
data class TorrentJobWithChildren(
    @Embedded val job: TorrentJobEntity,
    @Relation(parentColumn = "infoHashKey", entityColumn = "jobKey")
    val files: List<TorrentFileEntity>,
    @Relation(parentColumn = "infoHashKey", entityColumn = "jobKey")
    val trackers: List<TorrentTrackerEntity>,
)

/**
 * Per-job transfer options that [com.hyperdm.downloads.torrent.TorrentJobState] does not carry:
 * first/last piece priority (2.10.6) and auto-save `.torrent` (2.10.7). Persisted alongside the
 * job row in `torrents`; defaults match the frozen W11-01 models (boundary priority active on
 * first + last piece, auto-save OFF).
 */
data class TorrentJobPolicy(
    val boundaryPriority: TorrentBoundaryPriorityPolicy = TorrentBoundaryPriorityPolicy(),
    val autoSave: TorrentAutoSavePolicy = TorrentAutoSavePolicy.OFF,
) {
    companion object {
        val DEFAULT = TorrentJobPolicy()
    }
}
