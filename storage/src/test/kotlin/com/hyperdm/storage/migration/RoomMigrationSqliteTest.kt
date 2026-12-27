package com.hyperdm.storage.migration

import android.app.Application
import android.content.Context
import android.database.Cursor
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.hyperdm.storage.database.HyperDatabase
import com.hyperdm.storage.torrent.TorrentJobEntity
import com.hyperdm.storage.userscript.UserscriptEntity
import com.hyperdm.storage.userscript.UserscriptMigration
import com.hyperdm.storage.userscript.UserscriptSchema
import com.hyperdm.storage.vault.VaultDao
import com.hyperdm.storage.vault.VaultEntryEntity
import com.hyperdm.storage.vault.VaultFolderEntity
import com.hyperdm.storage.vault.VaultMigration
import com.hyperdm.storage.torrent.TorrentMigrations
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Real-SQLite Room migration verification for the HyperDatabase chain `5 -> 6 -> 7 -> 8`.
 *
 * Harness: Robolectric 4.14.1 (real Android SQLite through the Android framework classes on the
 * JVM), `androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory` to create a version-5
 * database from the exact v5 DDL and to execute each [androidx.room.migration.Migration] against
 * that real SQLite file, and finally `Room.databaseBuilder(HyperDatabase::class.java)` with the
 * production migrations registered to prove Room's generated schema validator
 * (`validateMigration`) accepts the migrated schema and its generated DAOs can read/write it.
 *
 * Why not `androidx.room.testing.MigrationTestHelper`: it needs Room's exported schema JSONs as
 * test assets (`exportSchema = true` + `ksp { arg("room.schemaLocation", ...) }`), and
 * [HyperDatabase] is owned by the Warp Captain with `exportSchema = false` and no schema
 * directory in the repository. This harness needs no schema export and no change to
 * [HyperDatabase] beyond the version-8 wiring itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class RoomMigrationSqliteTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val rawDbName = "w15r.db"
    private val roomDbName = "w15m.db"

    // Test method names and database file names are deliberately short: Robolectric's legacy
    // SQLite shadow (sqlite4java native) opens the database by absolute path, and on Windows the
    // per-test Robolectric temp directory plus the test name can easily push that path past the
    // 260-character MAX_PATH limit (SQLite error 14 SQLITE_CANTOPEN).

    @Before
    fun setUp() {
        ensureDatabasesDirectory()
        context.deleteDatabase(rawDbName)
        context.deleteDatabase(roomDbName)
    }

    /**
     * Robolectric's legacy SQLite shadow (sqlite4java) does not create the `databases` directory
     * the way Android's native SQLite does, so create it explicitly before opening any file.
     */
    private fun ensureDatabasesDirectory() {
        context.getDatabasePath(rawDbName).parentFile?.mkdirs()
        context.getDatabasePath(roomDbName).parentFile?.mkdirs()
    }

    @After
    fun tearDown() {
        context.deleteDatabase(rawDbName)
        context.deleteDatabase(roomDbName)
    }

    // ---------------------------------------------------------------------------------------
    // 1. Per-step migrations against real SQLite
    // ---------------------------------------------------------------------------------------

    @Test
    fun t05_06() {
        val helper = openRawV5(rawDbName)
        try {
            val db = helper.writableDatabase
            seedV5Rows(db)

            applyMigration(db, HyperDatabase.MIGRATION_5_6, from = 5, to = 6)

            assertThat(db.version).isEqualTo(6)
            assertTableColumns(db, "torrents", TORRENT_COLUMNS)
            assertTableColumns(db, "torrent_files", TORRENT_FILE_COLUMNS)
            assertTableColumns(db, "torrent_trackers", TORRENT_TRACKER_COLUMNS)
            assertThat(db.indexInfo("torrents")).containsEntry(
                "index_torrents_jobId",
                IndexFacts("index_torrents_jobId", unique = false, columns = listOf("jobId")),
            )
            assertThat(db.indexInfo("torrents")).containsEntry(
                "index_torrents_infoHashV1",
                IndexFacts("index_torrents_infoHashV1", unique = false, columns = listOf("infoHashV1")),
            )
            assertThat(db.indexInfo("torrents")).containsEntry(
                "index_torrents_infoHashV2",
                IndexFacts("index_torrents_infoHashV2", unique = false, columns = listOf("infoHashV2")),
            )

            // No later tables leak in at step 5 -> 6.
            assertThat(db.tableExists("userscripts")).isFalse()
            assertThat(db.tableExists("userscript_permissions")).isFalse()
            assertThat(db.tableExists("userscript_logs")).isFalse()
            assertThat(db.tableExists("vault_entries")).isFalse()
            assertThat(db.tableExists("vault_folders")).isFalse()

            // v5 tables and seed rows are untouched.
            assertV5TablesAndRowsIntact(db)
            assertThat(db.count("torrents")).isEqualTo(0)
        } finally {
            helper.close()
        }
    }

    @Test
    fun t06_07() {
        val helper = openRawV5(rawDbName)
        try {
            val db = helper.writableDatabase
            seedV5Rows(db)
            applyMigration(db, HyperDatabase.MIGRATION_5_6, from = 5, to = 6)
            applyMigration(db, HyperDatabase.MIGRATION_6_7, from = 6, to = 7)

            assertThat(db.version).isEqualTo(7)
            assertTableColumns(db, "userscripts", USERSCRIPT_COLUMNS)
            assertTableColumns(db, "userscript_permissions", USERSCRIPT_PERMISSION_COLUMNS)
            assertTableColumns(db, "userscript_logs", USERSCRIPT_LOG_COLUMNS)
            assertThat(db.indexInfo("userscript_logs")).containsEntry(
                UserscriptSchema.INDEX_LOGS_SCRIPT_ID,
                IndexFacts(
                    UserscriptSchema.INDEX_LOGS_SCRIPT_ID,
                    unique = false,
                    columns = listOf("scriptId"),
                ),
            )
            // The autoincrement ring-key column must be a real AUTOINCREMENT primary key.
            val logsSql = db.singleString(
                "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'userscript_logs'",
            )
            assertThat(logsSql).isNotNull()
            assertThat(logsSql).contains("AUTOINCREMENT")
            assertThat(db.tableExists("vault_entries")).isFalse()
            assertThat(db.tableExists("vault_folders")).isFalse()

            // Everything created at v5 and v6 is untouched.
            assertV5TablesAndRowsIntact(db)
            assertTorrentTablesIntact(db)
            assertThat(db.count("userscripts")).isEqualTo(0)
        } finally {
            helper.close()
        }
    }

    @Test
    fun t07_08() {
        val helper = openRawV5(rawDbName)
        try {
            val db = helper.writableDatabase
            seedV5Rows(db)
            applyMigration(db, HyperDatabase.MIGRATION_5_6, from = 5, to = 6)
            applyMigration(db, HyperDatabase.MIGRATION_6_7, from = 6, to = 7)
            applyMigration(db, HyperDatabase.MIGRATION_7_8, from = 7, to = 8)

            assertThat(db.version).isEqualTo(8)
            assertTableColumns(db, "vault_entries", VAULT_ENTRY_COLUMNS)
            assertTableColumns(db, "vault_folders", VAULT_FOLDER_COLUMNS)
            assertThat(db.indexInfo("vault_entries")).containsEntry(
                "index_vault_entries_site",
                IndexFacts("index_vault_entries_site", unique = false, columns = listOf("site")),
            )
            assertThat(db.indexInfo("vault_entries")).containsEntry(
                "index_vault_entries_folderId",
                IndexFacts("index_vault_entries_folderId", unique = false, columns = listOf("folderId")),
            )

            // Everything created at v5, v6 and v7 is untouched.
            assertV5TablesAndRowsIntact(db)
            assertTorrentTablesIntact(db)
            assertUserscriptTablesIntact(db)
            assertThat(db.count("vault_entries")).isEqualTo(0)
            assertThat(db.count("vault_folders")).isEqualTo(0)
        } finally {
            helper.close()
        }
    }

    @Test
    fun t05_08() {
        val helper = openRawV5(rawDbName)
        try {
            val db = helper.writableDatabase
            seedV5Rows(db)

            db.beginTransaction()
            try {
                HyperDatabase.MIGRATION_5_6.migrate(db)
                HyperDatabase.MIGRATION_6_7.migrate(db)
                HyperDatabase.MIGRATION_7_8.migrate(db)
                db.version = 8
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }

            assertThat(db.version).isEqualTo(8)
            val expectedTables = V5_TABLES + listOf(
                "torrents", "torrent_files", "torrent_trackers",
                "userscripts", "userscript_permissions", "userscript_logs",
                "vault_entries", "vault_folders",
            )
            expectedTables.forEach { table ->
                assertThat(db.tableExists(table)).isTrue()
            }
            assertThat(db.tableCount()).isEqualTo(expectedTables.size)

            assertV5TablesAndRowsIntact(db)
            assertTorrentTablesIntact(db)
            assertUserscriptTablesIntact(db)
            assertTableColumns(db, "vault_entries", VAULT_ENTRY_COLUMNS)
            assertTableColumns(db, "vault_folders", VAULT_FOLDER_COLUMNS)
        } finally {
            helper.close()
        }
    }

    @Test
    fun metaVersions() {
        assertThat(HyperDatabase.MIGRATION_5_6.startVersion).isEqualTo(5)
        assertThat(HyperDatabase.MIGRATION_5_6.endVersion).isEqualTo(6)
        assertThat(HyperDatabase.MIGRATION_6_7.startVersion).isEqualTo(6)
        assertThat(HyperDatabase.MIGRATION_6_7.endVersion).isEqualTo(7)
        assertThat(HyperDatabase.MIGRATION_7_8.startVersion).isEqualTo(7)
        assertThat(HyperDatabase.MIGRATION_7_8.endVersion).isEqualTo(8)
        assertThat(TorrentMigrations.MIGRATION_5_6).isSameInstanceAs(HyperDatabase.MIGRATION_5_6)
        assertThat(UserscriptMigration.MIGRATION_6_7).isSameInstanceAs(HyperDatabase.MIGRATION_6_7)
        assertThat(VaultMigration.MIGRATION_7_8).isSameInstanceAs(HyperDatabase.MIGRATION_7_8)
    }

    // ---------------------------------------------------------------------------------------
    // 2. Full Room open at version 8 (generated schema validation + DAO access)
    // ---------------------------------------------------------------------------------------

    @Test
    fun roomOpen() {
        val helper = openRawV5(rawDbName)
        try {
            seedV5Rows(helper.writableDatabase)
        } finally {
            helper.close()
        }
        // Move the seeded file to the Room database name so Room opens the same SQLite file.
        val source = context.getDatabasePath(rawDbName)
        val target = context.getDatabasePath(roomDbName)
        target.parentFile?.mkdirs()
        source.copyTo(target, overwrite = true)
        context.deleteDatabase(rawDbName)

        val db = openRoomWithMigrations(roomDbName)
        try {
            // First writable access runs RoomOpenHelper.onUpgrade(5 -> 8): all three migrations
            // plus the generated validateMigration schema check (throws "Migration didn't
            // properly handle: ..." on any table/column/index mismatch).
            val raw = db.openHelper.writableDatabase
            assertThat(raw.version).isEqualTo(8)
            assertThat(raw.tableCount()).isEqualTo(16)
            assertV5TablesAndRowsIntact(raw)
            assertTorrentTablesIntact(raw)
            assertUserscriptTablesIntact(raw)
            assertTableColumns(raw, "vault_entries", VAULT_ENTRY_COLUMNS)
            assertTableColumns(raw, "vault_folders", VAULT_FOLDER_COLUMNS)

            runBlocking {
                // Existing v5 data is readable through the generated Room DAO.
                val job = db.downloadJobDao().get("dl-1")
                assertThat(job).isNotNull()
                assertThat(job!!.id).isEqualTo("dl-1")
                assertThat(job.url).isEqualTo("https://example.invalid/file.bin")
                assertThat(job.fileName).isEqualTo("file.bin")
                assertThat(job.forceMerge).isFalse()
                assertThat(job.conflictAction).isEqualTo("AUTO_RENAME")

                // New tables are queryable through their generated Room DAOs.
                assertThat(db.torrentDao().getJobGraphs()).isEmpty()
                assertThat(db.userscriptDao().listAll()).isEmpty()
                assertThat(db.userscriptDao().countLogs()).isEqualTo(0)
                assertThat(db.vaultDao().countEntries()).isEqualTo(0)
                assertThat(db.vaultDao().countFolders()).isEqualTo(0)

                // Generated inserts/queries work against the migrated tables.
                val folder = VaultFolderEntity(
                    id = "folder-v1",
                    name = "Work",
                    createdAtEpochMillis = 10L,
                    updatedAtEpochMillis = 11L,
                )
                db.vaultDao().upsertFolder(folder)
                val entry = VaultEntryEntity(
                    id = "entry-v1",
                    site = "example.invalid",
                    title = "Example",
                    usernameCipher = "cipher-user",
                    passwordCipher = "cipher-pass",
                    notesCipher = "cipher-notes",
                    folderId = "folder-v1",
                    createdAtEpochMillis = 12L,
                    updatedAtEpochMillis = 13L,
                    lastUsedAtEpochMillis = null,
                )
                db.vaultDao().upsertEntry(entry)
                assertThat(db.vaultDao().getEntry("entry-v1")).isEqualTo(entry)
                assertThat(db.vaultDao().getFolders()).containsExactly(folder)
                assertThat(db.vaultDao().countEntries()).isEqualTo(1)

                val script = UserscriptEntity(
                    id = "script-1",
                    name = "Example Script",
                    namespace = null,
                    version = "1.0.0",
                    description = null,
                    author = null,
                    source = "// ==UserScript==\n// ==/UserScript==\n",
                    runAt = "document-end",
                    noFrames = false,
                    enabled = true,
                    installedAtEpochMs = 20L,
                    updatedAtEpochMs = 21L,
                    lastUpdateCheckEpochMs = null,
                    approvedVersion = "1.0.0",
                    approvedAtEpochMs = 22L,
                    updateUrl = null,
                    downloadUrl = null,
                    approvedSnapshotJson = "{\"formatVersion\":1}",
                    pendingUpdateJson = null,
                )
                db.userscriptDao().upsert(script)
                assertThat(db.userscriptDao().get("script-1")).isEqualTo(script)
                assertThat(db.userscriptDao().countScripts()).isEqualTo(1)

                db.torrentDao().upsertJob(
                    TorrentJobEntity(
                        infoHashKey = "v1:0123456789abcdef0123456789abcdef01234567",
                        jobId = "torrent-job-1",
                        infoHashV1 = "0123456789abcdef0123456789abcdef01234567",
                        infoHashV2 = null,
                        displayName = "Example Torrent",
                        status = "QUEUED",
                        saveDirectory = null,
                        totalBytes = 1024L,
                        downloadedBytes = 0L,
                        uploadedBytes = 0L,
                        pieceCount = 1,
                        pieceSizeBytes = 1024L,
                        downloadRateBytesPerSec = 0L,
                        uploadRateBytesPerSec = 0L,
                        peerCount = 0,
                        seedCount = 0,
                        errorCode = null,
                        errorMessage = null,
                        errorRetryable = false,
                        addedAt = 30L,
                        updatedAt = 31L,
                        boundaryPrioritizeFirstPiece = true,
                        boundaryPrioritizeLastPiece = true,
                        boundaryPieceCount = 1,
                        boundaryPriority = "MAXIMUM",
                        autoSaveEnabled = false,
                        autoSaveFolderUri = null,
                    ),
                )
                val storedJob = db.torrentDao().getJob("v1:0123456789abcdef0123456789abcdef01234567")
                assertThat(storedJob).isNotNull()
                assertThat(storedJob!!.displayName).isEqualTo("Example Torrent")
            }
        } finally {
            db.close()
        }

        // Re-open the migrated file: Room's room_master_table identity hash check now runs on
        // open (no "Room cannot verify the data integrity" error) and the written rows persist.
        val reopened = openRoomWithMigrations(roomDbName)
        try {
            assertThat(reopened.openHelper.writableDatabase.version).isEqualTo(8)
            runBlocking {
                assertThat(reopened.vaultDao().countEntries()).isEqualTo(1)
                assertThat(reopened.userscriptDao().countScripts()).isEqualTo(1)
                assertThat(reopened.downloadJobDao().get("dl-1")).isNotNull()
            }
        } finally {
            reopened.close()
        }
    }

    @Test
    fun roomDirect() {
        // Same check as above but Room opens the seeded v5 file directly (no file copy), which is
        // the exact production path: SQLiteOpenHelper.onUpgrade -> RoomOpenHelper migration chain.
        val helper = openRawV5(rawDbName)
        try {
            seedV5Rows(helper.writableDatabase)
        } finally {
            helper.close()
        }

        val db = openRoomWithMigrations(rawDbName)
        try {
            val raw = db.openHelper.writableDatabase
            assertThat(raw.version).isEqualTo(8)
            assertThat(raw.count("download_jobs")).isEqualTo(1)
            assertThat(raw.count("bm_folders")).isEqualTo(1)
            runBlocking {
                assertThat(db.downloadJobDao().get("dl-1")?.fileName).isEqualTo("file.bin")
            }
        } finally {
            db.close()
        }
    }

    // ---------------------------------------------------------------------------------------
    // 3. Negative controls: the migrations are actually required
    // ---------------------------------------------------------------------------------------

    @Test
    fun negNoMigrations() {
        val helper = openRawV5(rawDbName)
        try {
            seedV5Rows(helper.writableDatabase)
        } finally {
            helper.close()
        }

        val db = Room.databaseBuilder(context, HyperDatabase::class.java, rawDbName)
            .allowMainThreadQueries()
            .build()
        try {
            val failure = assertThrows(IllegalStateException::class.java) {
                db.openHelper.writableDatabase
            }
            assertThat(failure.message).contains("A migration from 5 to 8 was required")
        } finally {
            db.close()
        }
    }

    @Test
    fun negGap() {
        val helper = openRawV5(rawDbName)
        try {
            seedV5Rows(helper.writableDatabase)
        } finally {
            helper.close()
        }

        // 5 -> 6 and 7 -> 8 registered, but 6 -> 7 missing: no path from 5 to 8.
        val db = Room.databaseBuilder(context, HyperDatabase::class.java, rawDbName)
            .addMigrations(HyperDatabase.MIGRATION_5_6, HyperDatabase.MIGRATION_7_8)
            .allowMainThreadQueries()
            .build()
        try {
            val failure = assertThrows(IllegalStateException::class.java) {
                db.openHelper.writableDatabase
            }
            assertThat(failure.message).contains("A migration from 5 to 8 was required")
        } finally {
            db.close()
        }
    }

    // ---------------------------------------------------------------------------------------
    // Harness
    // ---------------------------------------------------------------------------------------

    private fun openRoomWithMigrations(name: String): HyperDatabase =
        Room.databaseBuilder(context, HyperDatabase::class.java, name)
            .addMigrations(
                HyperDatabase.MIGRATION_5_6,
                HyperDatabase.MIGRATION_6_7,
                HyperDatabase.MIGRATION_7_8,
            )
            .allowMainThreadQueries()
            .build()

    /** Raw SupportSQLite helper that creates the v5 schema and never upgrades by itself. */
    private fun openRawV5(name: String): SupportSQLiteOpenHelper =
        FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(5) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            V5_TABLES_DDL.forEach { sql -> db.execSQL(sql) }
                        }

                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                            throw AssertionError("raw v5 helper must not upgrade: $oldVersion -> $newVersion")
                        }

                        override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                            throw AssertionError("raw v5 helper must not downgrade: $oldVersion -> $newVersion")
                        }
                    },
                )
                .build(),
        )

    /** Executes one production [androidx.room.migration.Migration] in a real SQLite transaction. */
    private fun applyMigration(
        db: SupportSQLiteDatabase,
        migration: androidx.room.migration.Migration,
        from: Int,
        to: Int,
    ) {
        assertThat(db.version).isEqualTo(from)
        assertThat(migration.startVersion).isEqualTo(from)
        assertThat(migration.endVersion).isEqualTo(to)
        db.beginTransaction()
        try {
            migration.migrate(db)
            db.version = to
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        assertThat(db.version).isEqualTo(to)
    }

    private fun seedV5Rows(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO `download_jobs` (`id`, `url`, `hostLabel`, `fileName`, `state`, " +
                "`totalBytes`, `downloadedBytes`, `tempPath`, `publishedUri`, `destination`, " +
                "`errorReason`, `createdAt`, `updatedAt`, `tabId`, `documentId`, `headersJson`, " +
                "`referrer`, `parts`, `downloadLimitKbps`, `uploadLimitKbps`, `useProxy`, " +
                "`retryOnFailure`, `wifiOnly`, `allowPartialMerge`, `forceMerge`, " +
                "`conflictAction`, `subtitlesEncoded`, `activeTimeMs`) " +
                "VALUES ('dl-1', 'https://example.invalid/file.bin', 'example.invalid', 'file.bin', " +
                "'COMPLETED', 100, 100, NULL, NULL, NULL, NULL, 1, 2, NULL, NULL, '{}', NULL, " +
                "NULL, NULL, NULL, NULL, NULL, NULL, NULL, 0, 'AUTO_RENAME', '', 0)",
        )
        db.execSQL(
            "INSERT INTO `bookmarks` (`id`, `tabId`, `title`, `urlLabel`, `savedAtEpochMs`, `sourceUrl`) " +
                "VALUES ('bm-1', NULL, 'Bookmark', 'example.invalid/…', 3, 'https://example.invalid/page')",
        )
        db.execSQL(
            "INSERT INTO `history_entries` (`id`, `tabId`, `urlLabel`, `title`, `visitedAtEpochMs`, `sourceUrl`) " +
                "VALUES ('hist-1', 'tab-1', 'example.invalid/…', 'History', 4, 'https://example.invalid/history')",
        )
        db.execSQL(
            "INSERT INTO `site_controls` (`site`, `protectionLevel`, `networkFilteringEnabled`, " +
                "`cosmeticRulesEnabled`, `overlayNeutralizationEnabled`, `javascript`, `cookies`, " +
                "`notifications`, `saveDataEnabled`, `webRtcBlocked`, `cameraPermission`, " +
                "`microphonePermission`, `locationPermission`, `externalAppPermission`) " +
                "VALUES ('example.invalid', 'STANDARD', 1, 1, 0, 'ALLOW', 'ALLOW', 'ASK', NULL, NULL, NULL, NULL, NULL, NULL)",
        )
        db.execSQL(
            "INSERT INTO `popup_exceptions` (`sourceSite`, `destinationOrigin`) " +
                "VALUES ('example.invalid', 'https://popup.invalid')",
        )
        db.execSQL(
            "INSERT INTO `bm_folders` (`id`, `parentId`, `name`, `position`) " +
                "VALUES ('folder-1', NULL, 'Reading', 0)",
        )
        db.execSQL(
            "INSERT INTO `bm_placements` (`bookmarkId`, `folderId`, `position`) " +
                "VALUES ('bm-1', 'folder-1', 0)",
        )
        db.execSQL(
            "INSERT INTO `saved_pages` (`id`, `title`, `fileName`, `locationUri`, `sourceUrl`, " +
                "`urlLabel`, `mimeType`, `savedAtEpochMs`, `sizeBytes`, `readerMode`) " +
                "VALUES ('page-1', 'Saved', 'page-1.mhtml', 'content://example/page-1', " +
                "'https://example.invalid/saved', 'example.invalid/…', 'multipart/related', 5, 2048, 0)",
        )
    }

    private fun assertV5TablesAndRowsIntact(db: SupportSQLiteDatabase) {
        assertThat(db.tableExists("download_jobs")).isTrue()
        assertThat(db.tableExists("bookmarks")).isTrue()
        assertThat(db.tableExists("history_entries")).isTrue()
        assertThat(db.tableExists("site_controls")).isTrue()
        assertThat(db.tableExists("popup_exceptions")).isTrue()
        assertThat(db.tableExists("bm_folders")).isTrue()
        assertThat(db.tableExists("bm_placements")).isTrue()
        assertThat(db.tableExists("saved_pages")).isTrue()
        assertThat(db.count("download_jobs")).isEqualTo(1)
        assertThat(db.singleString("SELECT url FROM download_jobs WHERE id = 'dl-1'"))
            .isEqualTo("https://example.invalid/file.bin")
        assertThat(db.singleString("SELECT fileName FROM download_jobs WHERE id = 'dl-1'"))
            .isEqualTo("file.bin")
        assertThat(db.singleString("SELECT sourceUrl FROM bookmarks WHERE id = 'bm-1'"))
            .isEqualTo("https://example.invalid/page")
        assertThat(db.singleString("SELECT title FROM history_entries WHERE id = 'hist-1'"))
            .isEqualTo("History")
        assertThat(db.singleString("SELECT javascript FROM site_controls WHERE site = 'example.invalid'"))
            .isEqualTo("ALLOW")
        assertThat(db.singleString("SELECT destinationOrigin FROM popup_exceptions LIMIT 1"))
            .isEqualTo("https://popup.invalid")
        assertThat(db.singleString("SELECT name FROM bm_folders WHERE id = 'folder-1'")).isEqualTo("Reading")
        assertThat(db.singleString("SELECT folderId FROM bm_placements WHERE bookmarkId = 'bm-1'"))
            .isEqualTo("folder-1")
        assertThat(db.singleString("SELECT fileName FROM saved_pages WHERE id = 'page-1'"))
            .isEqualTo("page-1.mhtml")
    }

    private fun assertTorrentTablesIntact(db: SupportSQLiteDatabase) {
        assertThat(db.tableExists("torrents")).isTrue()
        assertThat(db.tableExists("torrent_files")).isTrue()
        assertThat(db.tableExists("torrent_trackers")).isTrue()
        assertThat(db.count("torrents")).isEqualTo(0)
        assertThat(db.count("torrent_files")).isEqualTo(0)
        assertThat(db.count("torrent_trackers")).isEqualTo(0)
        assertTableColumns(db, "torrents", TORRENT_COLUMNS)
    }

    private fun assertUserscriptTablesIntact(db: SupportSQLiteDatabase) {
        assertThat(db.tableExists("userscripts")).isTrue()
        assertThat(db.tableExists("userscript_permissions")).isTrue()
        assertThat(db.tableExists("userscript_logs")).isTrue()
        assertThat(db.count("userscripts")).isEqualTo(0)
        assertThat(db.count("userscript_permissions")).isEqualTo(0)
        assertThat(db.count("userscript_logs")).isEqualTo(0)
        assertTableColumns(db, "userscripts", USERSCRIPT_COLUMNS)
    }

    private fun assertTableColumns(
        db: SupportSQLiteDatabase,
        table: String,
        expected: List<TableColumn>,
    ) {
        val actual = db.tableColumns(table)
        assertThat(actual.map { it.name }).isEqualTo(expected.map { it.name })
        assertThat(actual).isEqualTo(expected)
    }

    // ---------------------------------------------------------------------------------------
    // SQLite introspection helpers (real PRAGMA reads)
    // ---------------------------------------------------------------------------------------

    private data class TableColumn(
        val name: String,
        val type: String,
        val notNull: Boolean,
        val primaryKeyPosition: Int,
    )

    private data class IndexFacts(
        val name: String,
        val unique: Boolean,
        val columns: List<String>,
    )

    private fun SupportSQLiteDatabase.tableExists(table: String): Boolean =
        query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(table)).use { cursor ->
            cursor.moveToFirst()
        }

    private fun SupportSQLiteDatabase.count(table: String): Int =
        query("SELECT COUNT(*) FROM `$table`").use { cursor ->
            check(cursor.moveToFirst()) { "COUNT(*) returned no row for $table" }
            cursor.getInt(0)
        }

    private fun SupportSQLiteDatabase.tableCount(): Int =
        query(
            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' " +
                "AND name NOT LIKE 'sqlite_%' " +
                "AND name NOT IN ('room_master_table', 'android_metadata')",
        ).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getInt(0)
        }

    private fun SupportSQLiteDatabase.singleString(sql: String): String? =
        query(sql).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    private fun SupportSQLiteDatabase.tableColumns(table: String): List<TableColumn> {
        val columns = mutableListOf<TableColumn>()
        query("PRAGMA table_info(`$table`)").use { cursor ->
            val nameIndex = cursor.columnIndexOrThrow("name")
            val typeIndex = cursor.columnIndexOrThrow("type")
            val notNullIndex = cursor.columnIndexOrThrow("notnull")
            val pkIndex = cursor.columnIndexOrThrow("pk")
            while (cursor.moveToNext()) {
                columns += TableColumn(
                    name = cursor.getString(nameIndex),
                    type = cursor.getString(typeIndex),
                    notNull = cursor.getInt(notNullIndex) == 1,
                    primaryKeyPosition = cursor.getInt(pkIndex),
                )
            }
        }
        return columns
    }

    private fun SupportSQLiteDatabase.indexInfo(table: String): Map<String, IndexFacts> {
        val result = linkedMapOf<String, IndexFacts>()
        val indexNames = mutableListOf<String>()
        query("PRAGMA index_list(`$table`)").use { cursor ->
            val nameIndex = cursor.columnIndexOrThrow("name")
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIndex)
                if (!name.startsWith("sqlite_")) indexNames += name
            }
        }
        for (name in indexNames) {
            val columns = mutableListOf<String>()
            var unique = false
            query("PRAGMA index_list(`$table`)").use { cursor ->
                val nameIndex = cursor.columnIndexOrThrow("name")
                val uniqueIndex = cursor.columnIndexOrThrow("unique")
                while (cursor.moveToNext()) {
                    if (cursor.getString(nameIndex) == name) {
                        unique = cursor.getInt(uniqueIndex) == 1
                    }
                }
            }
            query("PRAGMA index_info(`$name`)").use { cursor ->
                val seqIndex = cursor.columnIndexOrThrow("seqno")
                val colIndex = cursor.columnIndexOrThrow("name")
                val ordered = mutableListOf<Pair<Int, String>>()
                while (cursor.moveToNext()) {
                    ordered += cursor.getInt(seqIndex) to cursor.getString(colIndex)
                }
                ordered.sortedBy { it.first }.forEach { columns += it.second }
            }
            result[name] = IndexFacts(name, unique, columns)
        }
        return result
    }

    private fun Cursor.columnIndexOrThrow(name: String): Int = getColumnIndexOrThrow(name)

    private companion object {

        private fun col(name: String, type: String, notNull: Boolean, pk: Int = 0) =
            TableColumn(name, type, notNull, pk)

        // ---- Expected schema of the tables created by each migration step ----

        private val TORRENT_COLUMNS = listOf(
            col("infoHashKey", "TEXT", true, 1),
            col("jobId", "TEXT", true),
            col("infoHashV1", "TEXT", false),
            col("infoHashV2", "TEXT", false),
            col("displayName", "TEXT", true),
            col("status", "TEXT", true),
            col("saveDirectory", "TEXT", false),
            col("totalBytes", "INTEGER", true),
            col("downloadedBytes", "INTEGER", true),
            col("uploadedBytes", "INTEGER", true),
            col("pieceCount", "INTEGER", true),
            col("pieceSizeBytes", "INTEGER", true),
            col("downloadRateBytesPerSec", "INTEGER", true),
            col("uploadRateBytesPerSec", "INTEGER", true),
            col("peerCount", "INTEGER", true),
            col("seedCount", "INTEGER", true),
            col("errorCode", "TEXT", false),
            col("errorMessage", "TEXT", false),
            col("errorRetryable", "INTEGER", true),
            col("addedAt", "INTEGER", true),
            col("updatedAt", "INTEGER", true),
            col("boundaryPrioritizeFirstPiece", "INTEGER", true),
            col("boundaryPrioritizeLastPiece", "INTEGER", true),
            col("boundaryPieceCount", "INTEGER", true),
            col("boundaryPriority", "TEXT", true),
            col("autoSaveEnabled", "INTEGER", true),
            col("autoSaveFolderUri", "TEXT", false),
        )

        private val TORRENT_FILE_COLUMNS = listOf(
            col("jobKey", "TEXT", true, 1),
            col("fileIndex", "INTEGER", true, 2),
            col("path", "TEXT", true),
            col("sizeBytes", "INTEGER", true),
            col("downloadedBytes", "INTEGER", true),
            col("priority", "TEXT", true),
        )

        private val TORRENT_TRACKER_COLUMNS = listOf(
            col("jobKey", "TEXT", true, 1),
            col("position", "INTEGER", true, 2),
            col("url", "TEXT", true),
            col("tier", "INTEGER", true),
            col("enabled", "INTEGER", true),
            col("source", "TEXT", true),
        )

        private val USERSCRIPT_COLUMNS = listOf(
            col("id", "TEXT", true, 1),
            col("name", "TEXT", true),
            col("namespace", "TEXT", false),
            col("version", "TEXT", false),
            col("description", "TEXT", false),
            col("author", "TEXT", false),
            col("source", "TEXT", true),
            col("runAt", "TEXT", true),
            col("noFrames", "INTEGER", true),
            col("enabled", "INTEGER", true),
            col("installedAtEpochMs", "INTEGER", true),
            col("updatedAtEpochMs", "INTEGER", true),
            col("lastUpdateCheckEpochMs", "INTEGER", false),
            col("approvedVersion", "TEXT", false),
            col("approvedAtEpochMs", "INTEGER", true),
            col("updateUrl", "TEXT", false),
            col("downloadUrl", "TEXT", false),
            col("approvedSnapshotJson", "TEXT", true),
            col("pendingUpdateJson", "TEXT", false),
        )

        private val USERSCRIPT_PERMISSION_COLUMNS = listOf(
            col("scriptId", "TEXT", true, 1),
            col("category", "TEXT", true, 2),
            col("position", "INTEGER", true, 3),
            col("value", "TEXT", true),
        )

        private val USERSCRIPT_LOG_COLUMNS = listOf(
            col("id", "INTEGER", true, 1),
            col("scriptId", "TEXT", true),
            col("timestampEpochMs", "INTEGER", true),
            col("level", "TEXT", true),
            col("message", "TEXT", true),
        )

        private val VAULT_ENTRY_COLUMNS = listOf(
            col("id", "TEXT", true, 1),
            col("site", "TEXT", true),
            col("title", "TEXT", true),
            col("usernameCipher", "TEXT", true),
            col("passwordCipher", "TEXT", true),
            col("notesCipher", "TEXT", true),
            col("folderId", "TEXT", false),
            col("createdAtEpochMillis", "INTEGER", true),
            col("updatedAtEpochMillis", "INTEGER", true),
            col("lastUsedAtEpochMillis", "INTEGER", false),
        )

        private val VAULT_FOLDER_COLUMNS = listOf(
            col("id", "TEXT", true, 1),
            col("name", "TEXT", true),
            col("createdAtEpochMillis", "INTEGER", true),
            col("updatedAtEpochMillis", "INTEGER", true),
        )

        // ---- Version-5 schema DDL ----
        // The v1-v4 tables are exactly the DDL from HyperDatabase.MIGRATION_1_2 / _2_3 / _3_4 /
        // _4_5 (the v5-unchanged tables use those exact CREATE statements from the production
        // migrations). `download_jobs` at v5 has no CREATE statement in the repository (it
        // predates MIGRATION_1_2), so its v5 column set is transcribed from DownloadJobEntity +
        // the eleven MIGRATION_3_4 ALTER TABLE statements. Room's generated validateMigration on
        // the full v8 open compares this against the compiled entity schema and fails the test if
        // any column/type/nullability/primary-key differs.

        const val CREATE_DOWNLOAD_JOBS_V5 =
            "CREATE TABLE IF NOT EXISTS `download_jobs` (" +
                "`id` TEXT NOT NULL, `url` TEXT NOT NULL, `hostLabel` TEXT NOT NULL, " +
                "`fileName` TEXT NOT NULL, `state` TEXT NOT NULL, `totalBytes` INTEGER NOT NULL, " +
                "`downloadedBytes` INTEGER NOT NULL, `tempPath` TEXT, `publishedUri` TEXT, " +
                "`destination` TEXT, `errorReason` TEXT, `createdAt` INTEGER NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, `tabId` TEXT, `documentId` TEXT, " +
                "`headersJson` TEXT NOT NULL, `referrer` TEXT, `parts` INTEGER, " +
                "`downloadLimitKbps` INTEGER, `uploadLimitKbps` INTEGER, `useProxy` INTEGER, " +
                "`retryOnFailure` INTEGER, `wifiOnly` INTEGER, `allowPartialMerge` INTEGER, " +
                "`forceMerge` INTEGER NOT NULL DEFAULT 0, " +
                "`conflictAction` TEXT NOT NULL DEFAULT 'AUTO_RENAME', " +
                "`subtitlesEncoded` TEXT NOT NULL DEFAULT '', " +
                "`activeTimeMs` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))"

        const val CREATE_BOOKMARKS_V2 =
            "CREATE TABLE IF NOT EXISTS `bookmarks` (" +
                "`id` TEXT NOT NULL, `tabId` TEXT, `title` TEXT NOT NULL, " +
                "`urlLabel` TEXT NOT NULL, `savedAtEpochMs` INTEGER NOT NULL, " +
                "`sourceUrl` TEXT NOT NULL, PRIMARY KEY(`id`))"

        const val CREATE_HISTORY_ENTRIES_V2 =
            "CREATE TABLE IF NOT EXISTS `history_entries` (" +
                "`id` TEXT NOT NULL, `tabId` TEXT NOT NULL, `urlLabel` TEXT NOT NULL, " +
                "`title` TEXT NOT NULL, `visitedAtEpochMs` INTEGER NOT NULL, " +
                "`sourceUrl` TEXT NOT NULL, PRIMARY KEY(`id`))"

        const val CREATE_SITE_CONTROLS_V4 =
            "CREATE TABLE IF NOT EXISTS `site_controls` (" +
                "`site` TEXT NOT NULL, `protectionLevel` TEXT NOT NULL, " +
                "`networkFilteringEnabled` INTEGER NOT NULL, " +
                "`cosmeticRulesEnabled` INTEGER NOT NULL, " +
                "`overlayNeutralizationEnabled` INTEGER NOT NULL, " +
                "`javascript` TEXT NOT NULL, `cookies` TEXT NOT NULL, " +
                "`notifications` TEXT NOT NULL, `saveDataEnabled` INTEGER, " +
                "`webRtcBlocked` INTEGER, `cameraPermission` TEXT, " +
                "`microphonePermission` TEXT, `locationPermission` TEXT, " +
                "`externalAppPermission` TEXT, PRIMARY KEY(`site`))"

        const val CREATE_POPUP_EXCEPTIONS_V3 =
            "CREATE TABLE IF NOT EXISTS `popup_exceptions` (" +
                "`sourceSite` TEXT NOT NULL, `destinationOrigin` TEXT NOT NULL, " +
                "PRIMARY KEY(`sourceSite`, `destinationOrigin`))"

        const val CREATE_BM_FOLDERS_V5 =
            "CREATE TABLE IF NOT EXISTS `bm_folders` (" +
                "`id` TEXT NOT NULL, `parentId` TEXT, `name` TEXT NOT NULL, " +
                "`position` INTEGER NOT NULL, PRIMARY KEY(`id`))"

        const val CREATE_BM_PLACEMENTS_V5 =
            "CREATE TABLE IF NOT EXISTS `bm_placements` (" +
                "`bookmarkId` TEXT NOT NULL, `folderId` TEXT NOT NULL, " +
                "`position` INTEGER NOT NULL, PRIMARY KEY(`bookmarkId`))"

        const val CREATE_SAVED_PAGES_V5 =
            "CREATE TABLE IF NOT EXISTS `saved_pages` (" +
                "`id` TEXT NOT NULL, `title` TEXT NOT NULL, `fileName` TEXT NOT NULL, " +
                "`locationUri` TEXT NOT NULL, `sourceUrl` TEXT NOT NULL, " +
                "`urlLabel` TEXT NOT NULL, `mimeType` TEXT NOT NULL, " +
                "`savedAtEpochMs` INTEGER NOT NULL, `sizeBytes` INTEGER NOT NULL, " +
                "`readerMode` INTEGER NOT NULL, PRIMARY KEY(`id`))"

        val V5_TABLES = listOf(
            "download_jobs", "bookmarks", "history_entries", "site_controls",
            "popup_exceptions", "bm_folders", "bm_placements", "saved_pages",
        )

        val V5_TABLES_DDL = listOf(
            CREATE_DOWNLOAD_JOBS_V5,
            CREATE_BOOKMARKS_V2,
            CREATE_HISTORY_ENTRIES_V2,
            CREATE_SITE_CONTROLS_V4,
            CREATE_POPUP_EXCEPTIONS_V3,
            CREATE_BM_FOLDERS_V5,
            CREATE_BM_PLACEMENTS_V5,
            CREATE_SAVED_PAGES_V5,
        )
    }
}
