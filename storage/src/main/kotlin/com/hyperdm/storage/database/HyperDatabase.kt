package com.hyperdm.storage.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * App database.
 *
 * Version history:
 * - 1: `download_jobs`
 * - 2: adds `bookmarks` and `history_entries`; `download_jobs` rows are preserved by
 *   [MIGRATION_1_2] (no destructive fallback is configured).
 * - 3: adds `site_controls` and `popup_exceptions`; earlier tables are preserved by
 *   [MIGRATION_2_3].
 * - 4: per-job transfer overrides and extended site-control columns; see [MIGRATION_3_4].
 * - 5: adds `bm_folders`, `bm_placements` and `saved_pages`; earlier tables are preserved by
 *   [MIGRATION_4_5].
 * - 6: adds `torrents`, `torrent_files`, `torrent_trackers`; earlier tables are preserved by
 *   `TorrentMigrations.MIGRATION_5_6` (additive `CREATE TABLE/INDEX` only, no destructive
 *   fallback).
 * - 7: adds `userscripts`, `userscript_permissions`, `userscript_logs`; earlier tables are
 *   preserved by `UserscriptMigration.MIGRATION_6_7` (additive `CREATE TABLE/INDEX IF NOT EXISTS`).
 * - 8: adds the encrypted vault tables `vault_entries` and `vault_folders`; earlier tables are
 *   preserved by `VaultMigration.MIGRATION_7_8` (additive `CREATE TABLE/INDEX IF NOT EXISTS` only).
 * - 9: adds the Wave 1 tab persistence tables `tab_records` and `tab_media_cache`; earlier
 *   tables are preserved by [MIGRATION_8_9] (additive `CREATE TABLE/INDEX IF NOT EXISTS` only,
 *   no destructive fallback).
 * - 10: adds ordering indices on `bookmarks.savedAtEpochMs` and
 *   `history_entries.visitedAtEpochMs`; earlier tables are preserved by [MIGRATION_9_10]
 *   (additive `CREATE INDEX IF NOT EXISTS` only, no destructive fallback).
 */
@Database(
    entities = [
        DownloadJobEntity::class,
        BookmarkEntity::class,
        HistoryEntity::class,
        SiteControlEntity::class,
        PopupExceptionEntity::class,
        com.hyperdm.storage.database.wave8.BookmarkFolderEntity::class,
        com.hyperdm.storage.database.wave8.BookmarkPlacementEntity::class,
        com.hyperdm.storage.database.wave8.SavedPageEntity::class,
        com.hyperdm.storage.torrent.TorrentJobEntity::class,
        com.hyperdm.storage.torrent.TorrentFileEntity::class,
        com.hyperdm.storage.torrent.TorrentTrackerEntity::class,
        com.hyperdm.storage.userscript.UserscriptEntity::class,
        com.hyperdm.storage.userscript.UserscriptPermissionEntity::class,
        com.hyperdm.storage.userscript.UserscriptLogEntity::class,
        com.hyperdm.storage.vault.VaultEntryEntity::class,
        com.hyperdm.storage.vault.VaultFolderEntity::class,
        com.hyperdm.storage.tabs.TabRecordEntity::class,
        com.hyperdm.storage.tabs.TabMediaCacheEntity::class,
    ],
    version = 10,
    exportSchema = true,
)
abstract class HyperDatabase : RoomDatabase() {
    abstract fun downloadJobDao(): DownloadJobDao

    abstract fun bookmarkDao(): BookmarkDao

    abstract fun historyDao(): HistoryDao

    abstract fun siteControlDao(): SiteControlDao

    abstract fun wave8BookmarkDao(): com.hyperdm.storage.database.wave8.Wave8BookmarkDao

    abstract fun savedPageDao(): com.hyperdm.storage.database.wave8.SavedPageDao

    abstract fun torrentDao(): com.hyperdm.storage.torrent.TorrentDao

    abstract fun userscriptDao(): com.hyperdm.storage.userscript.UserscriptDao

    abstract fun vaultDao(): com.hyperdm.storage.vault.VaultDao

    abstract fun tabPersistenceDao(): com.hyperdm.storage.tabs.TabPersistenceDao

    companion object {

        /** Adds the bookmark and browsing-history tables without touching `download_jobs`. */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `bookmarks` (" +
                        "`id` TEXT NOT NULL, `tabId` TEXT, `title` TEXT NOT NULL, " +
                        "`urlLabel` TEXT NOT NULL, `savedAtEpochMs` INTEGER NOT NULL, " +
                        "`sourceUrl` TEXT NOT NULL, PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `history_entries` (" +
                        "`id` TEXT NOT NULL, `tabId` TEXT NOT NULL, `urlLabel` TEXT NOT NULL, " +
                        "`title` TEXT NOT NULL, `visitedAtEpochMs` INTEGER NOT NULL, " +
                        "`sourceUrl` TEXT NOT NULL, PRIMARY KEY(`id`))",
                )
            }
        }

        /** Adds the durable site-control and popup-exception tables. */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `site_controls` (" +
                        "`site` TEXT NOT NULL, `protectionLevel` TEXT NOT NULL, " +
                        "`networkFilteringEnabled` INTEGER NOT NULL, " +
                        "`cosmeticRulesEnabled` INTEGER NOT NULL, " +
                        "`overlayNeutralizationEnabled` INTEGER NOT NULL, " +
                        "`javascript` TEXT NOT NULL, `cookies` TEXT NOT NULL, " +
                        "`notifications` TEXT NOT NULL, PRIMARY KEY(`site`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `popup_exceptions` (" +
                        "`sourceSite` TEXT NOT NULL, `destinationOrigin` TEXT NOT NULL, " +
                        "PRIMARY KEY(`sourceSite`, `destinationOrigin`))",
                )
            }
        }

        /** Per-job transfer overrides, privacy policy columns, subtitle sidecar choices, and active-time accounting. */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN parts INTEGER")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN downloadLimitKbps INTEGER")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN uploadLimitKbps INTEGER")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN useProxy INTEGER")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN retryOnFailure INTEGER")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN wifiOnly INTEGER")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN allowPartialMerge INTEGER")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN forceMerge INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN conflictAction TEXT NOT NULL DEFAULT 'AUTO_RENAME'")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN subtitlesEncoded TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN activeTimeMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `site_controls` ADD COLUMN `saveDataEnabled` INTEGER")
                db.execSQL("ALTER TABLE `site_controls` ADD COLUMN `webRtcBlocked` INTEGER")
                listOf("cameraPermission", "microphonePermission", "locationPermission", "externalAppPermission")
                    .forEach { column ->
                        db.execSQL("ALTER TABLE `site_controls` ADD COLUMN `$column` TEXT")
                    }
            }
        }

        /** Adds bookmark folders/placements and the offline saved-pages index. */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `bm_folders` (" +
                        "`id` TEXT NOT NULL, `parentId` TEXT, `name` TEXT NOT NULL, " +
                        "`position` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `bm_placements` (" +
                        "`bookmarkId` TEXT NOT NULL, `folderId` TEXT NOT NULL, " +
                        "`position` INTEGER NOT NULL, PRIMARY KEY(`bookmarkId`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `saved_pages` (" +
                        "`id` TEXT NOT NULL, `title` TEXT NOT NULL, `fileName` TEXT NOT NULL, " +
                        "`locationUri` TEXT NOT NULL, `sourceUrl` TEXT NOT NULL, " +
                        "`urlLabel` TEXT NOT NULL, `mimeType` TEXT NOT NULL, " +
                        "`savedAtEpochMs` INTEGER NOT NULL, `sizeBytes` INTEGER NOT NULL, " +
                        "`readerMode` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                )
            }
        }

        /** Adds the Wave 11 torrent jobs/files/trackers tables (additive only). */
        val MIGRATION_5_6: Migration = com.hyperdm.storage.torrent.TorrentMigrations.MIGRATION_5_6

        /** Adds the Wave 14 userscript tables/logs (additive only). */
        val MIGRATION_6_7: Migration = com.hyperdm.storage.userscript.UserscriptMigration.MIGRATION_6_7

        /** Adds the Wave 13 encrypted password-vault tables (additive only, v7 -> v8). */
        val MIGRATION_7_8: Migration = com.hyperdm.storage.vault.VaultMigration.MIGRATION_7_8

        /** Adds the Wave 1 tab persistence tables (additive only, v8 -> v9). */
        val MIGRATION_8_9: Migration = com.hyperdm.storage.tabs.TabPersistenceMigration.MIGRATION_8_9

        /** Adds the bookmark/history ordering indices (additive only, v9 -> v10). */
        val MIGRATION_9_10: Migration = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_history_entries_visitedAtEpochMs` " +
                        "ON `history_entries` (`visitedAtEpochMs`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_bookmarks_savedAtEpochMs` " +
                        "ON `bookmarks` (`savedAtEpochMs`)",
                )
            }
        }

        fun create(context: Context): HyperDatabase =
            Room.databaseBuilder(context.applicationContext, HyperDatabase::class.java, "hyperdm.db")
                .addMigrations(
                    MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6,
                    MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10,
                )
                .build()
    }
}
