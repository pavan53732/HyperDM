package com.hyperdm.storage.vault

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Wave 13 vault persistence schema (HyperDatabase version 7 → 8).
 *
 * Version chain: `2→3` etc. up to W11-05's `5→6`, then W14-04 userscripts `6→7`
 * (`com.hyperdm.storage.userscript.UserscriptMigration`, integrated first), then this vault
 * migration `7→8`. This object deliberately exports no `MIGRATION_6_7` symbol (that name belongs
 * to the userscript migration).
 *
 * The SQL below is the exact schema Room expects for [VaultEntryEntity] and [VaultFolderEntity]
 * (table/column names, affinities, NOT NULL, primary keys and index names).
 * [MIGRATION_7_8] only creates the two new tables and their indexes; it never drops or rewrites
 * any earlier table (`download_jobs`, `bookmarks`, `history_entries`, `site_controls`,
 * `popup_exceptions`, `bm_folders`, `bm_placements`, `saved_pages`, `torrents`, `torrent_files`,
 * `torrent_trackers`, and the version 7 userscript tables), so existing user data is preserved.
 * No destructive fallback.
 *
 * Registration belongs to [com.hyperdm.storage.database.HyperDatabase] (single-writer: Warp
 * Captain): bump `version` to 8, add the two entity classes to `@Database(entities = ...)`,
 * add `abstract fun vaultDao(): VaultDao`, and register [MIGRATION_7_8] together with the
 * existing migrations.
 */
object VaultMigration {

    const val FROM_VERSION = 7
    const val TO_VERSION = 8

    const val CREATE_VAULT_ENTRIES_TABLE =
        "CREATE TABLE IF NOT EXISTS `vault_entries` (" +
            "`id` TEXT NOT NULL, " +
            "`site` TEXT NOT NULL, " +
            "`title` TEXT NOT NULL, " +
            "`usernameCipher` TEXT NOT NULL, " +
            "`passwordCipher` TEXT NOT NULL, " +
            "`notesCipher` TEXT NOT NULL, " +
            "`folderId` TEXT, " +
            "`createdAtEpochMillis` INTEGER NOT NULL, " +
            "`updatedAtEpochMillis` INTEGER NOT NULL, " +
            "`lastUsedAtEpochMillis` INTEGER, " +
            "PRIMARY KEY(`id`))"

    const val CREATE_VAULT_FOLDERS_TABLE =
        "CREATE TABLE IF NOT EXISTS `vault_folders` (" +
            "`id` TEXT NOT NULL, " +
            "`name` TEXT NOT NULL, " +
            "`createdAtEpochMillis` INTEGER NOT NULL, " +
            "`updatedAtEpochMillis` INTEGER NOT NULL, " +
            "PRIMARY KEY(`id`))"

    const val CREATE_VAULT_ENTRIES_SITE_INDEX =
        "CREATE INDEX IF NOT EXISTS `index_vault_entries_site` ON `vault_entries` (`site`)"

    const val CREATE_VAULT_ENTRIES_FOLDER_ID_INDEX =
        "CREATE INDEX IF NOT EXISTS `index_vault_entries_folderId` ON `vault_entries` (`folderId`)"

    /** Ordered statements executed by [MIGRATION_7_8]. */
    val MIGRATION_7_8_STATEMENTS: List<String> = listOf(
        CREATE_VAULT_ENTRIES_TABLE,
        CREATE_VAULT_FOLDERS_TABLE,
        CREATE_VAULT_ENTRIES_SITE_INDEX,
        CREATE_VAULT_ENTRIES_FOLDER_ID_INDEX,
    )

    /**
     * Adds the encrypted vault entries and vault folders tables. Existing tables and rows from
     * versions 1–7 are untouched.
     */
    val MIGRATION_7_8: Migration = object : Migration(FROM_VERSION, TO_VERSION) {
        override fun migrate(db: SupportSQLiteDatabase) {
            MIGRATION_7_8_STATEMENTS.forEach { statement -> db.execSQL(statement) }
        }
    }
}
