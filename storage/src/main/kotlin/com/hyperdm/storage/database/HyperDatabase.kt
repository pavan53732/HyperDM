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
 */
@Database(
    entities = [
        DownloadJobEntity::class,
        BookmarkEntity::class,
        HistoryEntity::class,
        SiteControlEntity::class,
        PopupExceptionEntity::class,
    ],
    version = 4,
    exportSchema = false,
)
abstract class HyperDatabase : RoomDatabase() {
    abstract fun downloadJobDao(): DownloadJobDao

    abstract fun bookmarkDao(): BookmarkDao

    abstract fun historyDao(): HistoryDao

    abstract fun siteControlDao(): SiteControlDao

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

        fun create(context: Context): HyperDatabase =
            Room.databaseBuilder(context.applicationContext, HyperDatabase::class.java, "hyperdm.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()
    }
}
