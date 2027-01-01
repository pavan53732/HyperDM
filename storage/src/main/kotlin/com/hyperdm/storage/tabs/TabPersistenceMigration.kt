package com.hyperdm.storage.tabs

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Additive v8 -> v9 migration for the Wave 1 tab persistence tables.
 *
 * Only `CREATE TABLE/INDEX IF NOT EXISTS` statements are issued, so existing tables
 * (`download_jobs`, `bookmarks`, `history_entries`, torrents, userscripts, vault, ...) are
 * preserved and no destructive fallback is required. The SQL below matches Room's generated
 * schema for [TabRecordEntity] and [TabMediaCacheEntity] exactly.
 */
object TabPersistenceMigration {

    val MIGRATION_8_9: Migration = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `tab_records` (" +
                    "`tabId` TEXT NOT NULL, `documentId` TEXT NOT NULL, `url` TEXT NOT NULL, " +
                    "`title` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
                    "`muted` INTEGER NOT NULL, `lastAccessedAtEpochMs` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`tabId`))",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `tab_media_cache` (" +
                    "`id` TEXT NOT NULL, `tabId` TEXT NOT NULL, `url` TEXT NOT NULL, " +
                    "`title` TEXT NOT NULL, `mimeType` TEXT, `qualityLabel` TEXT, " +
                    "`referrer` TEXT, `capturedAtMs` INTEGER NOT NULL, " +
                    "`variantsJson` TEXT, `tracksJson` TEXT, `durationMs` INTEGER, " +
                    "`estimatedSizeBytes` INTEGER, `segmentCount` INTEGER, " +
                    "PRIMARY KEY(`id`))",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_tab_media_cache_tabId` " +
                    "ON `tab_media_cache` (`tabId`)",
            )
        }
    }
}
