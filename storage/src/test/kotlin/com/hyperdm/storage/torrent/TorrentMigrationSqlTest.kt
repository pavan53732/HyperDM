package com.hyperdm.storage.torrent

import androidx.sqlite.db.SupportSQLiteDatabase
import com.google.common.truth.Truth.assertThat
import java.lang.reflect.Proxy
import org.junit.Test

/**
 * Pure-JVM checks for the Wave 11 `HyperDatabase` 5 → 6 schema delivered in [TorrentMigrations].
 *
 * What this proves: migration endpoints (5 → 6), the exact ordered SQL executed, the full
 * column list (name, affinity, NOT NULL) and primary keys of `torrents`, `torrent_files` and
 * `torrent_trackers`, the index names Room expects, and that no statement touches the
 * pre-existing version 1–5 tables (no `DROP`/`ALTER`/`DELETE`/`UPDATE`).
 *
 * What this does not prove: actual SQLite execution or data preservation on a live migration.
 * `:storage` unit tests have no Robolectric / `room-testing` dependency (`storage/build.gradle.kts`
 * test deps are only junit, truth, coroutines-test), so a real `Room` migration test belongs to
 * the integration gate once [com.hyperdm.storage.database.HyperDatabase] registers these
 * entities and the Captain adds the test dependency.
 */
class TorrentMigrationSqlTest {

    private data class ColumnSpec(val name: String, val type: String, val notNull: Boolean)

    private data class TableSpec(val columns: List<ColumnSpec>, val primaryKey: List<String>)

    private fun parseTable(sql: String): TableSpec {
        val body = sql.substringAfter("(").substringBeforeLast(")")
        val parts = splitTopLevel(body)
        val columns = mutableListOf<ColumnSpec>()
        var primaryKey = emptyList<String>()
        for (part in parts) {
            val trimmed = part.trim()
            when {
                trimmed.startsWith("PRIMARY KEY(") -> {
                    primaryKey = Regex("`([^`]+)`").findAll(trimmed).map { it.groupValues[1] }.toList()
                }
                else -> {
                    val match = Regex("^`([^`]+)` (TEXT|INTEGER)( NOT NULL)?$").matchEntire(trimmed)
                        ?: error("Unexpected column definition: $trimmed")
                    columns.add(
                        ColumnSpec(
                            name = match.groupValues[1],
                            type = match.groupValues[2],
                            notNull = match.groupValues[3].isNotBlank(),
                        ),
                    )
                }
            }
        }
        return TableSpec(columns, primaryKey)
    }

    private fun splitTopLevel(body: String): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var depth = 0
        for (ch in body) {
            when (ch) {
                '(' -> {
                    depth += 1
                    current.append(ch)
                }
                ')' -> {
                    depth -= 1
                    current.append(ch)
                }
                ',' -> if (depth == 0) {
                    parts.add(current.toString())
                    current.clear()
                } else {
                    current.append(ch)
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotBlank()) parts.add(current.toString())
        return parts
    }

    @Test
    fun `migration 5 to 6 claims the next database version`() {
        assertThat(TorrentMigrations.MIGRATION_5_6.startVersion).isEqualTo(5)
        assertThat(TorrentMigrations.MIGRATION_5_6.endVersion).isEqualTo(6)
        assertThat(TorrentMigrations.VERSION_5).isEqualTo(5)
        assertThat(TorrentMigrations.VERSION_6).isEqualTo(6)
    }

    @Test
    fun `migration executes exactly the ordered schema statements`() {
        val executed = mutableListOf<String>()
        val database = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.size == 1 && args[0] is String) {
                executed.add(args[0] as String)
                null
            } else {
                defaultValue(method.returnType)
            }
        } as SupportSQLiteDatabase

        TorrentMigrations.MIGRATION_5_6.migrate(database)

        assertThat(executed).isEqualTo(TorrentMigrations.MIGRATION_5_6_STATEMENTS)
        assertThat(executed).hasSize(6)
    }

    @Test
    fun `torrents table matches the entity schema one to one`() {
        val spec = parseTable(TorrentMigrations.CREATE_TORRENTS_TABLE)
        assertThat(spec.columns).containsExactly(
            ColumnSpec("infoHashKey", "TEXT", true),
            ColumnSpec("jobId", "TEXT", true),
            ColumnSpec("infoHashV1", "TEXT", false),
            ColumnSpec("infoHashV2", "TEXT", false),
            ColumnSpec("displayName", "TEXT", true),
            ColumnSpec("status", "TEXT", true),
            ColumnSpec("saveDirectory", "TEXT", false),
            ColumnSpec("totalBytes", "INTEGER", true),
            ColumnSpec("downloadedBytes", "INTEGER", true),
            ColumnSpec("uploadedBytes", "INTEGER", true),
            ColumnSpec("pieceCount", "INTEGER", true),
            ColumnSpec("pieceSizeBytes", "INTEGER", true),
            ColumnSpec("downloadRateBytesPerSec", "INTEGER", true),
            ColumnSpec("uploadRateBytesPerSec", "INTEGER", true),
            ColumnSpec("peerCount", "INTEGER", true),
            ColumnSpec("seedCount", "INTEGER", true),
            ColumnSpec("errorCode", "TEXT", false),
            ColumnSpec("errorMessage", "TEXT", false),
            ColumnSpec("errorRetryable", "INTEGER", true),
            ColumnSpec("addedAt", "INTEGER", true),
            ColumnSpec("updatedAt", "INTEGER", true),
            ColumnSpec("boundaryPrioritizeFirstPiece", "INTEGER", true),
            ColumnSpec("boundaryPrioritizeLastPiece", "INTEGER", true),
            ColumnSpec("boundaryPieceCount", "INTEGER", true),
            ColumnSpec("boundaryPriority", "TEXT", true),
            ColumnSpec("autoSaveEnabled", "INTEGER", true),
            ColumnSpec("autoSaveFolderUri", "TEXT", false),
        ).inOrder()
        assertThat(spec.primaryKey).containsExactly("infoHashKey")
    }

    @Test
    fun `torrent files table matches the entity schema one to one`() {
        val spec = parseTable(TorrentMigrations.CREATE_TORRENT_FILES_TABLE)
        assertThat(spec.columns).containsExactly(
            ColumnSpec("jobKey", "TEXT", true),
            ColumnSpec("fileIndex", "INTEGER", true),
            ColumnSpec("path", "TEXT", true),
            ColumnSpec("sizeBytes", "INTEGER", true),
            ColumnSpec("downloadedBytes", "INTEGER", true),
            ColumnSpec("priority", "TEXT", true),
        ).inOrder()
        assertThat(spec.primaryKey).containsExactly("jobKey", "fileIndex").inOrder()
    }

    @Test
    fun `torrent trackers table matches the entity schema one to one`() {
        val spec = parseTable(TorrentMigrations.CREATE_TORRENT_TRACKERS_TABLE)
        assertThat(spec.columns).containsExactly(
            ColumnSpec("jobKey", "TEXT", true),
            ColumnSpec("position", "INTEGER", true),
            ColumnSpec("url", "TEXT", true),
            ColumnSpec("tier", "INTEGER", true),
            ColumnSpec("enabled", "INTEGER", true),
            ColumnSpec("source", "TEXT", true),
        ).inOrder()
        assertThat(spec.primaryKey).containsExactly("jobKey", "position").inOrder()
    }

    @Test
    fun `torrents indexes match the entity index declarations`() {
        val indexPattern = Regex("^CREATE (UNIQUE )?INDEX IF NOT EXISTS `([^`]+)` ON `([^`]+)` \\(`([^`]+)`\\)$")
        val indexes = TorrentMigrations.MIGRATION_5_6_STATEMENTS
            .filter { it.startsWith("CREATE INDEX") || it.startsWith("CREATE UNIQUE INDEX") }
            .map { statement ->
                val match = indexPattern.matchEntire(statement)
                    ?: error("Unexpected index statement: $statement")
                listOf(match.groupValues[1], match.groupValues[2], match.groupValues[3], match.groupValues[4])
            }
        assertThat(indexes).containsExactly(
            listOf("", "index_torrents_jobId", "torrents", "jobId"),
            listOf("", "index_torrents_infoHashV1", "torrents", "infoHashV1"),
            listOf("", "index_torrents_infoHashV2", "torrents", "infoHashV2"),
        ).inOrder()
    }

    @Test
    fun `migration is additive and preserves all existing version 5 tables`() {
        val allSql = TorrentMigrations.MIGRATION_5_6_STATEMENTS.joinToString("\n").uppercase()
        listOf("DROP ", "ALTER ", "DELETE ", "UPDATE ", "INSERT ", "REPLACE ").forEach { verb ->
            assertThat(allSql).doesNotContain(verb)
        }
        val baselineTables = listOf(
            "download_jobs",
            "bookmarks",
            "history_entries",
            "site_controls",
            "popup_exceptions",
            "bm_folders",
            "bm_placements",
            "saved_pages",
        )
        baselineTables.forEach { table ->
            assertThat(allSql).doesNotContain(table)
        }
        val additive = TorrentMigrations.MIGRATION_5_6_STATEMENTS.all { statement ->
            statement.startsWith("CREATE TABLE IF NOT EXISTS ") ||
                statement.startsWith("CREATE INDEX IF NOT EXISTS ")
        }
        assertThat(additive).isTrue()
        assertThat(TorrentMigrations.MIGRATION_5_6_STATEMENTS
            .filter { it.startsWith("CREATE TABLE") }
            .map { statement -> statement.substringAfter("`").substringBefore("`") })
            .containsExactly("torrents", "torrent_files", "torrent_trackers")
            .inOrder()
    }

    private fun defaultValue(type: Class<*>): Any? = when (type) {
        java.lang.Boolean.TYPE -> false
        java.lang.Byte.TYPE -> 0.toByte()
        java.lang.Short.TYPE -> 0.toShort()
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        java.lang.Character.TYPE -> '\u0000'
        else -> null
    }
}
