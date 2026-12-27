package com.hyperdm.storage.userscript

/**
 * In-memory [UserscriptDao] for pure-JVM store tests.
 *
 * It mirrors the SQL semantics the real Room DAO expresses: `REPLACE` upsert keyed by primary
 * key, `DELETE … WHERE scriptId = :id`, `ORDER BY id DESC LIMIT :limit` and the
 * `LIMIT :limit OFFSET :keep` trimming queries. The inherited `@Transaction` composite methods
 * (`replaceScript`, `deleteScriptWithData`, `clearAllWithData`, `insertLogAndTrim`) run their
 * production bodies against these overrides; on device Room additionally wraps them in a
 * SQLite transaction, which the JVM test cannot exercise (no Android runtime in `:storage`
 * unit tests).
 */
class FakeUserscriptDao : UserscriptDao() {

    val scripts: LinkedHashMap<String, UserscriptEntity> = LinkedHashMap()
    val permissionRows: MutableList<UserscriptPermissionEntity> = ArrayList()
    val logRows: MutableList<UserscriptLogEntity> = ArrayList()

    var replaceScriptCalls: Int = 0
    var deleteCallsWithEmptyIdList: Int = 0

    private var nextLogId: Long = 1L

    override suspend fun upsert(script: UserscriptEntity) {
        scripts[script.id] = script
    }

    override suspend fun get(id: String): UserscriptEntity? = scripts[id]

    override suspend fun exists(id: String): Boolean = scripts.containsKey(id)

    override suspend fun listAll(): List<UserscriptEntity> =
        scripts.values.sortedWith(
            compareBy<UserscriptEntity> { it.name.lowercase() }.thenBy { it.id },
        )

    override suspend fun delete(id: String): Int = if (scripts.remove(id) != null) 1 else 0

    override suspend fun clearScripts() {
        scripts.clear()
    }

    override suspend fun countScripts(): Int = scripts.size

    override suspend fun setEnabled(id: String, enabled: Boolean): Int {
        val current = scripts[id] ?: return 0
        scripts[id] = current.copy(enabled = enabled)
        return 1
    }

    override suspend fun setLastUpdateCheck(id: String, checkedAtEpochMs: Long): Int {
        val current = scripts[id] ?: return 0
        scripts[id] = current.copy(lastUpdateCheckEpochMs = checkedAtEpochMs)
        return 1
    }

    override suspend fun insertPermissions(rows: List<UserscriptPermissionEntity>) {
        val incoming = rows.map { Triple(it.scriptId, it.category, it.position) }.toSet()
        permissionRows.removeAll { Triple(it.scriptId, it.category, it.position) in incoming }
        permissionRows.addAll(rows)
    }

    override suspend fun deletePermissions(scriptId: String) {
        permissionRows.removeAll { it.scriptId == scriptId }
    }

    override suspend fun permissionsFor(scriptId: String): List<UserscriptPermissionEntity> =
        permissionRows.filter { it.scriptId == scriptId }
            .sortedWith(compareBy<UserscriptPermissionEntity> { it.category }.thenBy { it.position })

    override suspend fun clearPermissions() {
        permissionRows.clear()
    }

    override suspend fun countPermissions(): Int = permissionRows.size

    override suspend fun insertLog(log: UserscriptLogEntity): Long {
        val id = if (log.id != 0L) log.id else nextLogId++
        logRows.add(log.copy(id = id))
        return id
    }

    override suspend fun logsFor(scriptId: String, limit: Int): List<UserscriptLogEntity> =
        logRows.filter { it.scriptId == scriptId }
            .sortedByDescending { it.id }
            .take(limit)

    override suspend fun logIdsBeyondForScript(scriptId: String, keep: Int, limit: Int): List<Long> =
        logRows.filter { it.scriptId == scriptId }
            .sortedByDescending { it.id }
            .drop(keep)
            .take(limit)
            .map { it.id }

    override suspend fun logIdsBeyondGlobal(keep: Int, limit: Int): List<Long> =
        logRows.sortedByDescending { it.id }
            .drop(keep)
            .take(limit)
            .map { it.id }

    override suspend fun deleteLogsByIds(ids: List<Long>) {
        if (ids.isEmpty()) {
            deleteCallsWithEmptyIdList++
            return
        }
        val idSet = ids.toSet()
        logRows.removeAll { it.id in idSet }
    }

    override suspend fun clearLogsFor(scriptId: String) {
        logRows.removeAll { it.scriptId == scriptId }
    }

    override suspend fun clearLogs() {
        logRows.clear()
    }

    override suspend fun countLogs(): Int = logRows.size

    override suspend fun countLogsFor(scriptId: String): Int = logRows.count { it.scriptId == scriptId }

    override suspend fun replaceScript(script: UserscriptEntity, permissions: List<UserscriptPermissionEntity>) {
        replaceScriptCalls++
        super.replaceScript(script, permissions)
    }
}
