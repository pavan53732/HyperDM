package com.hyperdm.app.features.userscripts

import com.hyperdm.browser.userscript.UserscriptEngine
import com.hyperdm.browser.userscript.UserscriptInstallResult
import com.hyperdm.browser.userscript.UserscriptLogEntry
import com.hyperdm.browser.userscript.UserscriptRemovalResult
import com.hyperdm.core.userscript.UserscriptManifest
import com.hyperdm.storage.userscript.UserscriptApprovalOutcome
import com.hyperdm.storage.userscript.UserscriptInstallRequest
import com.hyperdm.storage.userscript.UserscriptInstallResult as StoreInstallResult
import com.hyperdm.storage.userscript.UserscriptMutationResult
import com.hyperdm.storage.userscript.UserscriptRecord
import com.hyperdm.storage.userscript.UserscriptStore
import com.hyperdm.storage.userscript.UserscriptUpdateRunReport
import com.hyperdm.storage.userscript.UserscriptUpdateRunner

/**
 * Production [UserscriptRuntimePort] over the single W14-03 [UserscriptEngine] instance the app
 * graph owns (the same instance the browser's `UserscriptPortBridge` points at). Thin 1:1
 * delegation; the engine's host commands are delivered by its own session owner.
 */
class EngineUserscriptRuntimePort(
    private val engine: UserscriptEngine,
) : UserscriptRuntimePort {

    override fun install(
        scriptId: String,
        source: String,
        manifest: UserscriptManifest,
    ): UserscriptRuntimeInstall = when (val result = engine.install(scriptId, source, manifest)) {
        is UserscriptInstallResult.Success -> UserscriptRuntimeInstall.Installed
        is UserscriptInstallResult.Rejected -> UserscriptRuntimeInstall.Rejected(result.error)
    }

    override fun updateScript(
        scriptId: String,
        source: String,
        manifest: UserscriptManifest,
    ): UserscriptRuntimeInstall = when (val result = engine.updateScript(scriptId, source, manifest).install) {
        is UserscriptInstallResult.Success -> UserscriptRuntimeInstall.Installed
        is UserscriptInstallResult.Rejected -> UserscriptRuntimeInstall.Rejected(result.error)
    }

    override fun pauseScript(scriptId: String) {
        engine.pauseScript(scriptId)
    }

    override fun resumeScript(scriptId: String) {
        engine.resumeScript(scriptId)
    }

    override fun uninstallScript(scriptId: String, clearValues: Boolean): UserscriptRuntimeRemoval =
        when (val result = engine.uninstallScript(scriptId, clearValues)) {
            is UserscriptRemovalResult.Removed -> UserscriptRuntimeRemoval(
                removed = true,
                clearedLogEntries = result.clearedLogEntries,
            )
            is UserscriptRemovalResult.NotFound -> UserscriptRuntimeRemoval(
                removed = false,
                clearedLogEntries = 0,
            )
        }

    override fun clearWithData(): UserscriptRuntimeClear {
        val result = engine.clearWithData()
        return UserscriptRuntimeClear(
            clearedScriptCount = result.clearedScriptIds.size,
            clearedValueEntries = result.clearedValueEntries,
            clearedLogEntries = result.clearedLogEntries,
        )
    }

    override fun logEntriesFor(scriptId: String): List<UserscriptLogEntry> =
        engine.logBuffer.entriesFor(scriptId)

    override fun totalLogCount(): Int = engine.logBuffer.size

    override fun clearLogsFor(scriptId: String): Int = engine.logBuffer.clearFor(scriptId)

    override fun clearAllLogs(): Int = engine.logBuffer.clear()
}

/**
 * Production [UserscriptStoragePort] over the W14-04 [UserscriptStore] and [UserscriptUpdateRunner].
 */
class StoreUserscriptStoragePort(
    private val store: UserscriptStore,
    private val updateRunner: UserscriptUpdateRunner?,
) : UserscriptStoragePort {

    override suspend fun list(): List<UserscriptRecord> = store.list()

    override suspend fun install(request: UserscriptInstallRequest): StoreInstallResult =
        store.install(request)

    override suspend fun setEnabled(id: String, enabled: Boolean): UserscriptMutationResult =
        store.setEnabled(id, enabled)

    override suspend fun remove(id: String): Boolean = store.remove(id)

    override suspend fun clearAllWithData() = store.clearAllWithData()

    override suspend fun approvePendingUpdate(id: String, atEpochMs: Long): UserscriptApprovalOutcome =
        store.approvePendingUpdate(id, atEpochMs)

    override suspend fun discardPendingUpdate(id: String): UserscriptMutationResult =
        store.discardPendingUpdate(id)

    override suspend fun runUpdateCheck(force: Boolean): UserscriptUpdateRunReport? =
        updateRunner?.run(force = force)
}
