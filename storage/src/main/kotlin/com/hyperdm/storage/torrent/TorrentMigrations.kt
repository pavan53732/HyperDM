package com.hyperdm.storage.torrent

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Wave 11 torrent persistence schema (HyperDatabase version 5 → 6).
 *
 * The SQL below is the exact schema Room expects for [TorrentJobEntity], [TorrentFileEntity]
 * and [TorrentTrackerEntity] (table/column names, affinities, NOT NULL, primary keys and index
 * names). [MIGRATION_5_6] only creates new tables and indexes; it never drops or rewrites the
 * version 1–5 tables (`download_jobs`, `bookmarks`, `history_entries`, `site_controls`,
 * `popup_exceptions`, `bm_folders`, `bm_placements`, `saved_pages`), so existing user data is
 * preserved. It contains no `fallbackToDestructiveMigration`.
 *
 * Registration belongs to [com.hyperdm.storage.database.HyperDatabase] (single-writer: Warp
 * Captain): bump `version` to 6, add the three entity classes to `@Database(entities = ...)`,
 * add `abstract fun torrentDao(): TorrentDao`, and register [MIGRATION_5_6] together with the
 * existing `1→2`..`4→5` migrations.
 */
object TorrentMigrations {

    const val VERSION_5 = 5
    const val VERSION_6 = 6

    const val CREATE_TORRENTS_TABLE =
        "CREATE TABLE IF NOT EXISTS `torrents` (" +
            "`infoHashKey` TEXT NOT NULL, " +
            "`jobId` TEXT NOT NULL, " +
            "`infoHashV1` TEXT, " +
            "`infoHashV2` TEXT, " +
            "`displayName` TEXT NOT NULL, " +
            "`status` TEXT NOT NULL, " +
            "`saveDirectory` TEXT, " +
            "`totalBytes` INTEGER NOT NULL, " +
            "`downloadedBytes` INTEGER NOT NULL, " +
            "`uploadedBytes` INTEGER NOT NULL, " +
            "`pieceCount` INTEGER NOT NULL, " +
            "`pieceSizeBytes` INTEGER NOT NULL, " +
            "`downloadRateBytesPerSec` INTEGER NOT NULL, " +
            "`uploadRateBytesPerSec` INTEGER NOT NULL, " +
            "`peerCount` INTEGER NOT NULL, " +
            "`seedCount` INTEGER NOT NULL, " +
            "`errorCode` TEXT, " +
            "`errorMessage` TEXT, " +
            "`errorRetryable` INTEGER NOT NULL, " +
            "`addedAt` INTEGER NOT NULL, " +
            "`updatedAt` INTEGER NOT NULL, " +
            "`boundaryPrioritizeFirstPiece` INTEGER NOT NULL, " +
            "`boundaryPrioritizeLastPiece` INTEGER NOT NULL, " +
            "`boundaryPieceCount` INTEGER NOT NULL, " +
            "`boundaryPriority` TEXT NOT NULL, " +
            "`autoSaveEnabled` INTEGER NOT NULL, " +
            "`autoSaveFolderUri` TEXT, " +
            "PRIMARY KEY(`infoHashKey`))"

    const val CREATE_TORRENT_FILES_TABLE =
        "CREATE TABLE IF NOT EXISTS `torrent_files` (" +
            "`jobKey` TEXT NOT NULL, " +
            "`fileIndex` INTEGER NOT NULL, " +
            "`path` TEXT NOT NULL, " +
            "`sizeBytes` INTEGER NOT NULL, " +
            "`downloadedBytes` INTEGER NOT NULL, " +
            "`priority` TEXT NOT NULL, " +
            "PRIMARY KEY(`jobKey`, `fileIndex`))"

    const val CREATE_TORRENT_TRACKERS_TABLE =
        "CREATE TABLE IF NOT EXISTS `torrent_trackers` (" +
            "`jobKey` TEXT NOT NULL, " +
            "`position` INTEGER NOT NULL, " +
            "`url` TEXT NOT NULL, " +
            "`tier` INTEGER NOT NULL, " +
            "`enabled` INTEGER NOT NULL, " +
            "`source` TEXT NOT NULL, " +
            "PRIMARY KEY(`jobKey`, `position`))"

    const val CREATE_TORRENTS_JOB_ID_INDEX =
        "CREATE INDEX IF NOT EXISTS `index_torrents_jobId` ON `torrents` (`jobId`)"

    const val CREATE_TORRENTS_INFO_HASH_V1_INDEX =
        "CREATE INDEX IF NOT EXISTS `index_torrents_infoHashV1` ON `torrents` (`infoHashV1`)"

    const val CREATE_TORRENTS_INFO_HASH_V2_INDEX =
        "CREATE INDEX IF NOT EXISTS `index_torrents_infoHashV2` ON `torrents` (`infoHashV2`)"

    /** Ordered statements executed by [MIGRATION_5_6]. */
    val MIGRATION_5_6_STATEMENTS: List<String> = listOf(
        CREATE_TORRENTS_TABLE,
        CREATE_TORRENT_FILES_TABLE,
        CREATE_TORRENT_TRACKERS_TABLE,
        CREATE_TORRENTS_JOB_ID_INDEX,
        CREATE_TORRENTS_INFO_HASH_V1_INDEX,
        CREATE_TORRENTS_INFO_HASH_V2_INDEX,
    )

    /**
     * Adds the torrent job/file/tracker tables. Existing tables and rows from versions 1–5 are
     * untouched.
     */
    val MIGRATION_5_6: Migration = object : Migration(VERSION_5, VERSION_6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            MIGRATION_5_6_STATEMENTS.forEach { statement -> db.execSQL(statement) }
        }
    }
}
