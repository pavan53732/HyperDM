package com.hyperdm.app.features.userscripts

import com.hyperdm.browser.userscript.UserscriptInstallError
import com.hyperdm.browser.userscript.UserscriptLogEntry
import com.hyperdm.core.userscript.UserscriptManifest
import com.hyperdm.storage.userscript.UserscriptApprovalOutcome
import com.hyperdm.storage.userscript.UserscriptInstallRequest
import com.hyperdm.storage.userscript.UserscriptInstallResult
import com.hyperdm.storage.userscript.UserscriptMutationResult
import com.hyperdm.storage.userscript.UserscriptRecord
import com.hyperdm.storage.userscript.UserscriptUpdateRunReport

/**
 * Outcome of installing an approved script into the W14-03 runtime engine.
 */
sealed interface UserscriptRuntimeInstall {
    /** The script was accepted by the runtime store. */
    data object Installed : UserscriptRuntimeInstall

    /** The runtime store refused the script (invalid id, too large, duplicate, limit). */
    data class Rejected(val error: UserscriptInstallError) : UserscriptRuntimeInstall
}

/** Outcome of [UserscriptRuntimePort.uninstallScript]. */
data class UserscriptRuntimeRemoval(
    val removed: Boolean,
    val clearedLogEntries: Int,
)

/** Outcome of [UserscriptRuntimePort.clearWithData]. */
data class UserscriptRuntimeClear(
    val clearedScriptCount: Int,
    val clearedValueEntries: Int,
    val clearedLogEntries: Int,
)

/**
 * App-owned port over the W14-03 runtime engine (`com.hyperdm.browser.userscript.UserscriptEngine`).
 *
 * The production adapter is a thin wrapper holding the single engine instance the Captain owns
 * (the same instance `UserscriptPortBridge.engine` points at); JVM tests inject a fake.
 * No method performs I/O or touches Android APIs.
 */
interface UserscriptRuntimePort {

    /** Installs an approved script into the runtime store. Called only after user approval. */
    fun install(scriptId: String, source: String, manifest: UserscriptManifest): UserscriptRuntimeInstall

    /** Replaces an approved script's source in the runtime (after an update was applied). */
    fun updateScript(scriptId: String, source: String, manifest: UserscriptManifest): UserscriptRuntimeInstall

    /** Pauses a script: running instances are torn down and it is not injected. */
    fun pauseScript(scriptId: String)

    /** Resumes a paused script (late-attached where the document phase allows). */
    fun resumeScript(scriptId: String)

    /** Uninstalls a script from the runtime, clearing its logs, menu commands and styles. */
    fun uninstallScript(scriptId: String, clearValues: Boolean): UserscriptRuntimeRemoval

    /** Clear-with-data in the runtime: scripts, GM values, logs, menu commands and styles. */
    fun clearWithData(): UserscriptRuntimeClear

    /** W14-03 log buffer entries for [scriptId], oldest first; messages are already redacted. */
    fun logEntriesFor(scriptId: String): List<UserscriptLogEntry>

    /** Total number of retained log lines across all scripts (for the clear-with-data prompt). */
    fun totalLogCount(): Int

    /** Removes the log lines of [scriptId]; returns the removed count. */
    fun clearLogsFor(scriptId: String): Int

    /** Removes every retained log line; returns the removed count. */
    fun clearAllLogs(): Int
}

/**
 * App-owned port over the W14-04 persistence layer (`UserscriptStore`) and update runner
 * (`UserscriptUpdateRunner`). The production adapter delegates to the single `RoomUserscriptStore`
 * and the `UserscriptUpdateRunner` built with the app's network fetcher; JVM tests inject a fake.
 */
interface UserscriptStoragePort {

    suspend fun list(): List<UserscriptRecord>

    suspend fun install(request: UserscriptInstallRequest): UserscriptInstallResult

    suspend fun setEnabled(id: String, enabled: Boolean): UserscriptMutationResult

    suspend fun remove(id: String): Boolean

    suspend fun clearAllWithData()

    suspend fun approvePendingUpdate(id: String, atEpochMs: Long): UserscriptApprovalOutcome

    suspend fun discardPendingUpdate(id: String): UserscriptMutationResult

    /**
     * Runs the W14-04 update runner with `force = true` ("Check for updates now"). Returns `null`
     * when no update fetcher is wired in this build, so the UI can show a typed notice.
     */
    suspend fun runUpdateCheck(force: Boolean): UserscriptUpdateRunReport?
}
