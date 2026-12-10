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
 */
@Database(
    entities = [DownloadJobEntity::class, BookmarkEntity::class, HistoryEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class HyperDatabase : RoomDatabase() {
    abstract fun downloadJobDao(): DownloadJobDao

    abstract fun bookmarkDao(): BookmarkDao

    abstract fun historyDao(): HistoryDao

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

        fun create(context: Context): HyperDatabase =
            Room.databaseBuilder(context.applicationContext, HyperDatabase::class.java, "hyperdm.db")
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}
