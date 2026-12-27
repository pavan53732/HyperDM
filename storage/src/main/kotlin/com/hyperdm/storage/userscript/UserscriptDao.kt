package com.hyperdm.storage.userscript

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

/**
 * Room DAO for the Wave 14 userscript tables (`userscripts`, `userscript_permissions`,
 * `userscript_logs`).
 *
 * It is an abstract class (rather than an interface) so the composite operations that must be
 * atomic on device — replace a script with its permission projection, delete a script with its
 * permissions and logs, clear everything, and insert a log while trimming the ring — are
 * `@Transaction` methods validated by Room.
 */
@Dao
abstract class UserscriptDao {

    // ---- scripts ----

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(script: UserscriptEntity)

    @Query("SELECT * FROM userscripts WHERE id = :id")
    abstract suspend fun get(id: String): UserscriptEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM userscripts WHERE id = :id)")
    abstract suspend fun exists(id: String): Boolean

    @Query("SELECT * FROM userscripts ORDER BY name COLLATE NOCASE ASC, id ASC")
    abstract suspend fun listAll(): List<UserscriptEntity>

    @Query("DELETE FROM userscripts WHERE id = :id")
    abstract suspend fun delete(id: String): Int

    @Query("DELETE FROM userscripts")
    abstract suspend fun clearScripts()

    @Query("SELECT COUNT(*) FROM userscripts")
    abstract suspend fun countScripts(): Int

    @Query("UPDATE userscripts SET enabled = :enabled WHERE id = :id")
    abstract suspend fun setEnabled(id: String, enabled: Boolean): Int

    @Query("UPDATE userscripts SET lastUpdateCheckEpochMs = :checkedAtEpochMs WHERE id = :id")
    abstract suspend fun setLastUpdateCheck(id: String, checkedAtEpochMs: Long): Int

    // ---- permission projection ----

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertPermissions(rows: List<UserscriptPermissionEntity>)

    @Query("DELETE FROM userscript_permissions WHERE scriptId = :scriptId")
    abstract suspend fun deletePermissions(scriptId: String)

    @Query("SELECT * FROM userscript_permissions WHERE scriptId = :scriptId ORDER BY category ASC, position ASC")
    abstract suspend fun permissionsFor(scriptId: String): List<UserscriptPermissionEntity>

    @Query("DELETE FROM userscript_permissions")
    abstract suspend fun clearPermissions()

    @Query("SELECT COUNT(*) FROM userscript_permissions")
    abstract suspend fun countPermissions(): Int

    // ---- logs ----

    @Insert
    abstract suspend fun insertLog(log: UserscriptLogEntity): Long

    @Query("SELECT * FROM userscript_logs WHERE scriptId = :scriptId ORDER BY id DESC LIMIT :limit")
    abstract suspend fun logsFor(scriptId: String, limit: Int): List<UserscriptLogEntity>

    /** Ids older than the newest [keep] rows of [scriptId], newest first, bounded by [limit]. */
    @Query(
        "SELECT id FROM userscript_logs WHERE scriptId = :scriptId " +
            "ORDER BY id DESC LIMIT :limit OFFSET :keep",
    )
    abstract suspend fun logIdsBeyondForScript(scriptId: String, keep: Int, limit: Int): List<Long>

    /** Ids older than the newest [keep] rows across all scripts, newest first, bounded by [limit]. */
    @Query("SELECT id FROM userscript_logs ORDER BY id DESC LIMIT :limit OFFSET :keep")
    abstract suspend fun logIdsBeyondGlobal(keep: Int, limit: Int): List<Long>

    @Query("DELETE FROM userscript_logs WHERE id IN (:ids)")
    abstract suspend fun deleteLogsByIds(ids: List<Long>)

    @Query("DELETE FROM userscript_logs WHERE scriptId = :scriptId")
    abstract suspend fun clearLogsFor(scriptId: String)

    @Query("DELETE FROM userscript_logs")
    abstract suspend fun clearLogs()

    @Query("SELECT COUNT(*) FROM userscript_logs")
    abstract suspend fun countLogs(): Int

    @Query("SELECT COUNT(*) FROM userscript_logs WHERE scriptId = :scriptId")
    abstract suspend fun countLogsFor(scriptId: String): Int

    // ---- atomic composite operations ----

    /** Upserts the script row and rewrites its normalised permission projection in one transaction. */
    @Transaction
    open suspend fun replaceScript(script: UserscriptEntity, permissions: List<UserscriptPermissionEntity>) {
        upsert(script)
        deletePermissions(script.id)
        if (permissions.isNotEmpty()) {
            permissions.forEach { row -> require(row.scriptId == script.id) { "permission row for wrong script" } }
            insertPermissions(permissions)
        }
    }

    /** Deletes a script together with its permission rows and logs. Returns the deleted row count. */
    @Transaction
    open suspend fun deleteScriptWithData(id: String): Int {
        deletePermissions(id)
        clearLogsFor(id)
        return delete(id)
    }

    /** Clear-with-browsing-data: removes all scripts, permission rows and logs atomically. */
    @Transaction
    open suspend fun clearAllWithData() {
        clearLogs()
        clearPermissions()
        clearScripts()
    }

    /**
     * Inserts [log] and trims the ring: keeps at most [maxPerScript] rows for the log's script
     * and at most [maxTotal] rows overall (newest kept). Negative caps disable that trim.
     */
    @Transaction
    open suspend fun insertLogAndTrim(log: UserscriptLogEntity, maxPerScript: Int, maxTotal: Int): Long {
        val id = insertLog(log)
        if (maxPerScript >= 0) {
            val overflow = logIdsBeyondForScript(log.scriptId, maxPerScript, Int.MAX_VALUE)
            if (overflow.isNotEmpty()) overflow.chunked(500).forEach { deleteLogsByIds(it) }
        }
        if (maxTotal >= 0) {
            val overflow = logIdsBeyondGlobal(maxTotal, Int.MAX_VALUE)
            if (overflow.isNotEmpty()) overflow.chunked(500).forEach { deleteLogsByIds(it) }
        }
        return id
    }
}
