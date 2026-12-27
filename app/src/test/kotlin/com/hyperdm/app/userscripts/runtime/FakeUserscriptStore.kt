package com.hyperdm.app.userscripts.runtime

import com.hyperdm.storage.userscript.UserscriptApprovalOutcome
import com.hyperdm.storage.userscript.UserscriptInstallRequest
import com.hyperdm.storage.userscript.UserscriptInstallResult
import com.hyperdm.storage.userscript.UserscriptLogAppendRequest
import com.hyperdm.storage.userscript.UserscriptLogAppendResult
import com.hyperdm.storage.userscript.UserscriptLogEntry
import com.hyperdm.storage.userscript.UserscriptMutationResult
import com.hyperdm.storage.userscript.UserscriptPermissionEntity
import com.hyperdm.storage.userscript.UserscriptRecord
import com.hyperdm.storage.userscript.UserscriptStore
import com.hyperdm.storage.userscript.UserscriptUpdateOutcome

/**
 * Minimal in-memory [UserscriptStore] for the W14-13 app-side updater tests. Only the methods the
 * W14-04 [com.hyperdm.storage.userscript.UserscriptUpdateRunner] calls are implemented; the rest
 * throw so an accidental extra dependency fails loudly.
 *
 * Store semantics themselves are W14-04's tested domain (RoomUserscriptStore) and are not
 * re-implemented here: this fake records the runner's calls and returns a scripted apply outcome.
 */
class FakeUserscriptStore(scripts: List<UserscriptRecord> = emptyList()) : UserscriptStore {

    private val records = LinkedHashMap<String, UserscriptRecord>().also { map ->
        scripts.forEach { map[it.id] = it }
    }

    /** Every `recordUpdateCheck(id, at)` call in order. */
    val updateChecks = ArrayList<Pair<String, Long>>()

    /** Every `applyUpdate` call in order. */
    val applyUpdateCalls = ArrayList<ApplyUpdateCall>()

    /** Scripted `applyUpdate` result; defaults to [UserscriptUpdateOutcome.NotFound]. */
    var applyOutcome: (String, String, Long) -> UserscriptUpdateOutcome = { _, _, _ ->
        UserscriptUpdateOutcome.NotFound
    }

    data class ApplyUpdateCall(val id: String, val source: String, val atEpochMs: Long)

    override suspend fun list(): List<UserscriptRecord> = records.values.toList()

    override suspend fun get(id: String): UserscriptRecord? = records[id]

    override suspend fun count(): Int = records.size

    override suspend fun recordUpdateCheck(id: String, checkedAtEpochMs: Long): Boolean {
        if (id !in records) return false
        updateChecks += id to checkedAtEpochMs
        records[id] = records.getValue(id).copy(lastUpdateCheckEpochMs = checkedAtEpochMs)
        return true
    }

    override suspend fun applyUpdate(
        id: String,
        downloadedSource: String,
        atEpochMs: Long,
    ): UserscriptUpdateOutcome {
        applyUpdateCalls += ApplyUpdateCall(id, downloadedSource, atEpochMs)
        val outcome = applyOutcome(id, downloadedSource, atEpochMs)
        if (outcome !is UserscriptUpdateOutcome.NotFound) {
            updateChecks += id to atEpochMs
        }
        return outcome
    }

    override suspend fun install(request: UserscriptInstallRequest): UserscriptInstallResult = notUsed()

    override suspend fun setEnabled(id: String, enabled: Boolean): UserscriptMutationResult = notUsed()

    override suspend fun remove(id: String): Boolean = notUsed()

    override suspend fun clearAllWithData() = notUsed<Unit>()

    override suspend fun permissionsFor(id: String): List<UserscriptPermissionEntity> = notUsed()

    override suspend fun approvePendingUpdate(id: String, atEpochMs: Long): UserscriptApprovalOutcome =
        notUsed()

    override suspend fun discardPendingUpdate(id: String): UserscriptMutationResult = notUsed()

    override suspend fun appendLog(request: UserscriptLogAppendRequest): UserscriptLogAppendResult =
        notUsed()

    override suspend fun logs(scriptId: String, limit: Int): List<UserscriptLogEntry> = notUsed()

    override suspend fun clearLogs(scriptId: String) = notUsed<Unit>()

    private fun <T> notUsed(): T = throw UnsupportedOperationException("not used by W14-13 tests")
}
