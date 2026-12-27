package com.hyperdm.app.features.userscripts

import com.hyperdm.browser.userscript.UserscriptInstallError
import com.hyperdm.core.userscript.UserscriptHeaderParser
import com.hyperdm.core.userscript.UserscriptManifest
import com.hyperdm.core.userscript.UserscriptParseResult
import com.hyperdm.storage.userscript.UserscriptApprovalOutcome
import com.hyperdm.storage.userscript.UserscriptInstallRequest
import com.hyperdm.storage.userscript.UserscriptInstallResult
import com.hyperdm.storage.userscript.UserscriptMutationResult
import com.hyperdm.storage.userscript.UserscriptUpdateCheckOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * State holder for the userscript manager (catalog 2.14.5, 2.14.9, 2.14.11).
 *
 * The view model never performs I/O itself: runtime and persistence access go through
 * [UserscriptRuntimePort] / [UserscriptStoragePort], which the app adapts to the single
 * W14-03 engine instance and W14-04 store/update runner. It owns no Android types, so the
 * whole state machine is exercised by plain JVM unit tests with fakes.
 *
 * Safety invariants:
 * - A script is installed into the runtime and the store only after [approveInstall].
 * - A wider-access update is applied only after [approvePendingUpdate]; narrower/equal updates
 *   are applied by the W14-04 runner and merely surface as a typed count in [UserscriptNotice].
 * - Script source, raw page URLs and GM values never enter [state]; [pendingInstall] keeps the
 *   approved-pending source in a private field only until the install completes or is cancelled.
 */
class UserscriptManagerViewModel(
    private val runtime: UserscriptRuntimePort,
    private val storage: UserscriptStoragePort,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.currentTimeMillis() },
    initialState: UserscriptManagerUiState = UserscriptManagerUiState(),
) {

    private val _state = MutableStateFlow(initialState)

    /** Observable UI state; collect with `collectAsStateWithLifecycle`. */
    val state: StateFlow<UserscriptManagerUiState> = _state.asStateFlow()

    /** Parsed, user-reviewed source awaiting [approveInstall]. Never part of [state]. */
    private var pendingInstall: PendingInstall? = null

    /** Wider-access updates the user closed without approving, so auto-popup does not reopen. */
    private val deferredUpdateIds = mutableSetOf<String>()

    private data class PendingInstall(
        val scriptId: String,
        val source: String,
        val manifest: UserscriptManifest,
    )

    // -------------------------------------------------------------------------------------
    // Loading
    // -------------------------------------------------------------------------------------

    /** Loads the installed list from the store. Shows the loading state on the first call. */
    fun load() {
        _state.update { it.copy(loading = true, loadError = false) }
        scope.launch { reloadScripts() }
    }

    /** Retries after a load error. */
    fun retryLoad() = load()

    /** Clears a one-shot notice after the screen showed it. */
    fun consumeNotice() {
        _state.update { it.copy(notice = null) }
    }

    // -------------------------------------------------------------------------------------
    // Install review
    // -------------------------------------------------------------------------------------

    /** Opens the paste/import source dialog. */
    fun openInstallInput() {
        if (_state.value.installBusy) return
        _state.update { it.copy(installInputOpen = true, installParseErrors = emptyList()) }
    }

    /** Closes the paste/import source dialog without changing anything. */
    fun closeInstallInput() {
        if (_state.value.installBusy) return
        _state.update { it.copy(installInputOpen = false, installParseErrors = emptyList()) }
    }

    /**
     * Parses [source] with the W14-01 parser and, on success, shows the install review sheet.
     * Nothing is installed until [approveInstall]; parse failures show typed errors only.
     */
    fun prepareInstall(source: String) {
        if (_state.value.installBusy) return
        val result = try {
            UserscriptHeaderParser.parse(source)
        } catch (e: RuntimeException) {
            _state.update {
                it.copy(
                    installReview = null,
                    installParseErrors = emptyList(),
                    notice = UserscriptNotice(UserscriptNotice.Kind.OPERATION_FAILED),
                )
            }
            return
        }
        when (result) {
            is UserscriptParseResult.Failure -> {
                pendingInstall = null
                _state.update {
                    it.copy(
                        installReview = null,
                        installInputOpen = true,
                        installParseErrors = result.errors,
                        notice = UserscriptNotice(
                            kind = UserscriptNotice.Kind.INSTALL_PARSE_FAILED,
                            parseErrors = result.errors,
                        ),
                    )
                }
            }

            is UserscriptParseResult.Success -> {
                val manifest = result.manifest
                val scriptId = UserscriptPresentation.deriveScriptId(manifest)
                if (_state.value.scripts.any { it.id == scriptId }) {
                    pendingInstall = null
                    _state.update {
                        it.copy(
                            installInputOpen = false,
                            installReview = null,
                            installParseErrors = emptyList(),
                            notice = UserscriptNotice(
                                kind = UserscriptNotice.Kind.INSTALL_DUPLICATE_ID,
                                scriptName = manifest.name,
                            ),
                        )
                    }
                    return
                }
                pendingInstall = PendingInstall(scriptId, source, manifest)
                _state.update {
                    it.copy(
                        installInputOpen = false,
                        installParseErrors = emptyList(),
                        installReview = UserscriptPresentation.installReview(manifest, scriptId),
                        notice = null,
                    )
                }
            }
        }
    }

    /** Cancels the install review; nothing is installed. */
    fun cancelInstall() {
        if (_state.value.installBusy) return
        pendingInstall = null
        _state.update { it.copy(installReview = null) }
    }

    /** Installs the reviewed script into the runtime engine and then the persistent store. */
    fun approveInstall() {
        val pending = pendingInstall ?: return
        if (_state.value.installBusy) return
        _state.update { it.copy(installBusy = true) }
        scope.launch {
            try {
                when (val runtimeOutcome = runtime.install(pending.scriptId, pending.source, pending.manifest)) {
                    is UserscriptRuntimeInstall.Rejected -> {
                        val kind = if (runtimeOutcome.error == UserscriptInstallError.DUPLICATE_SCRIPT_ID) {
                            pendingInstall = null
                            UserscriptNotice.Kind.INSTALL_DUPLICATE_ID
                        } else {
                            UserscriptNotice.Kind.INSTALL_FAILED
                        }
                        _state.update {
                            it.copy(
                                installReview = if (pendingInstall == null) null else it.installReview,
                                installBusy = false,
                                notice = UserscriptNotice(
                                    kind = kind,
                                    scriptName = pending.manifest.name,
                                    runtimeError = runtimeOutcome.error,
                                ),
                            )
                        }
                    }

                    UserscriptRuntimeInstall.Installed -> {
                        val storeResult = storage.install(
                            UserscriptInstallRequest(
                                id = pending.scriptId,
                                source = pending.source,
                                atEpochMs = clock(),
                                enabled = true,
                            ),
                        )
                        when (storeResult) {
                            is UserscriptInstallResult.Installed -> {
                                pendingInstall = null
                                _state.update {
                                    it.copy(
                                        installReview = null,
                                        installBusy = false,
                                        notice = UserscriptNotice(
                                            kind = UserscriptNotice.Kind.INSTALLED,
                                            scriptName = pending.manifest.name,
                                            appliedCount = 1,
                                        ),
                                    )
                                }
                                reloadScripts()
                            }

                            is UserscriptInstallResult.Malformed -> {
                                runtime.uninstallScript(pending.scriptId, clearValues = true)
                                pendingInstall = null
                                _state.update {
                                    it.copy(
                                        installReview = null,
                                        installBusy = false,
                                        notice = UserscriptNotice(
                                            kind = UserscriptNotice.Kind.INSTALL_PARSE_FAILED,
                                            scriptName = pending.manifest.name,
                                            parseErrors = storeResult.errors,
                                        ),
                                    )
                                }
                            }

                            is UserscriptInstallResult.Rejected -> {
                                runtime.uninstallScript(pending.scriptId, clearValues = true)
                                pendingInstall = null
                                _state.update {
                                    it.copy(
                                        installReview = null,
                                        installBusy = false,
                                        notice = UserscriptNotice(
                                            kind = UserscriptNotice.Kind.INSTALL_REJECTED,
                                            scriptName = pending.manifest.name,
                                            rejectReason = storeResult.reason,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        installBusy = false,
                        notice = UserscriptNotice(
                            kind = UserscriptNotice.Kind.OPERATION_FAILED,
                            scriptName = pending.manifest.name,
                        ),
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------------------
    // Installed list actions
    // -------------------------------------------------------------------------------------

    /** Enables (resumes) or pauses a script in the store and the runtime. */
    fun setScriptEnabled(scriptId: String, enabled: Boolean) {
        if (_state.value.updating) return
        _state.update { it.copy(updating = true) }
        scope.launch {
            val knownName = _state.value.scripts.firstOrNull { it.id == scriptId }?.name
            try {
                when (val result = storage.setEnabled(scriptId, enabled)) {
                    UserscriptMutationResult.NotFound -> {
                        _state.update {
                            it.copy(
                                updating = false,
                                notice = UserscriptNotice(UserscriptNotice.Kind.SCRIPT_UNKNOWN),
                            )
                        }
                    }

                    is UserscriptMutationResult.Updated -> {
                        if (enabled) runtime.resumeScript(scriptId) else runtime.pauseScript(scriptId)
                        _state.update {
                            it.copy(
                                updating = false,
                                notice = UserscriptNotice(
                                    kind = if (enabled) {
                                        UserscriptNotice.Kind.SCRIPT_ENABLED
                                    } else {
                                        UserscriptNotice.Kind.SCRIPT_PAUSED
                                    },
                                    scriptName = result.record.name.takeIf { it.isNotEmpty() } ?: knownName,
                                ),
                            )
                        }
                        reloadScripts()
                    }
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        updating = false,
                        notice = UserscriptNotice(
                            kind = UserscriptNotice.Kind.OPERATION_FAILED,
                            scriptName = knownName,
                        ),
                    )
                }
            }
        }
    }

    /** Uninstalls a script from the runtime (including its GM values and logs) and the store. */
    fun uninstallScript(scriptId: String) {
        if (_state.value.updating) return
        _state.update { it.copy(updating = true) }
        scope.launch {
            val knownName = _state.value.scripts.firstOrNull { it.id == scriptId }?.name
            try {
                val removal = runtime.uninstallScript(scriptId, clearValues = true)
                val removed = storage.remove(scriptId)
                if (_state.value.logsScriptId == scriptId) {
                    _state.update {
                        it.copy(
                            logsScriptId = null,
                            logsScriptName = null,
                            logs = emptyList(),
                            logsError = false,
                            logsLoading = false,
                        )
                    }
                }
                _state.update {
                    it.copy(
                        updating = false,
                        notice = if (removed) {
                            UserscriptNotice(
                                kind = UserscriptNotice.Kind.SCRIPT_UNINSTALLED,
                                scriptName = knownName?.takeIf { it.isNotEmpty() },
                                count = removal.clearedLogEntries,
                            )
                        } else {
                            UserscriptNotice(UserscriptNotice.Kind.SCRIPT_UNKNOWN, scriptName = knownName)
                        },
                    )
                }
                reloadScripts()
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        updating = false,
                        notice = UserscriptNotice(
                            kind = UserscriptNotice.Kind.OPERATION_FAILED,
                            scriptName = knownName,
                        ),
                    )
                }
            }
        }
    }

    /**
     * Runs the W14-04 update runner with `force = true`. Narrower/equal updates have already
     * been applied by the runner; wider-access updates surface as an update review dialog.
     */
    fun checkForUpdates() {
        if (_state.value.updating) return
        _state.update { it.copy(updating = true) }
        scope.launch {
            try {
                val report = storage.runUpdateCheck(force = true)
                if (report == null) {
                    _state.update {
                        it.copy(
                            updating = false,
                            notice = UserscriptNotice(UserscriptNotice.Kind.UPDATE_CHECK_UNAVAILABLE),
                        )
                    }
                    return@launch
                }
                val failed = report.outcomes.count { outcome ->
                    outcome is UserscriptUpdateCheckOutcome.Failed ||
                        outcome is UserscriptUpdateCheckOutcome.RejectedMalformed ||
                        outcome is UserscriptUpdateCheckOutcome.RejectedTooLarge
                }
                reloadScripts()
                val review = _state.value.scripts
                    .firstOrNull { it.pendingApprovalRequired && it.id !in deferredUpdateIds }
                    ?.let(UserscriptPresentation::updateReview)
                _state.update {
                    it.copy(
                        updating = false,
                        updateReview = review ?: it.updateReview,
                        notice = UserscriptNotice(
                            kind = UserscriptNotice.Kind.UPDATE_CHECK_DONE,
                            count = report.checkedCount,
                            appliedCount = report.appliedIds.size,
                            pendingCount = report.pendingApprovalIds.size,
                            failedCount = failed,
                        ),
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        updating = false,
                        notice = UserscriptNotice(UserscriptNotice.Kind.UPDATE_CHECK_FAILED),
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------------------
    // Update review
    // -------------------------------------------------------------------------------------

    /** Shows the wider-access review for the pending update of [scriptId], when there is one. */
    fun openUpdateReview(scriptId: String) {
        val summary = _state.value.scripts.firstOrNull { it.id == scriptId } ?: return
        if (!summary.hasPendingUpdate) return
        if (!summary.pendingApprovalRequired) return
        deferredUpdateIds.remove(scriptId)
        _state.update { it.copy(updateReview = UserscriptPresentation.updateReview(summary)) }
    }

    /** Closes the update review without approving or declining (the pending update stays stored). */
    fun dismissUpdateReview() {
        if (_state.value.updating) return
        _state.value.updateReview?.let { deferredUpdateIds += it.scriptId }
        _state.update { it.copy(updateReview = null) }
    }

    /** Explicitly approves a wider-access update: runtime first, then the stored baseline. */
    fun approvePendingUpdate() {
        val review = _state.value.updateReview ?: return
        if (_state.value.updating) return
        _state.update { it.copy(updating = true) }
        scope.launch {
            try {
                val record = storage.list().firstOrNull { it.id == review.scriptId }
                val pending = record?.pendingUpdate
                if (record == null || pending == null) {
                    _state.update {
                        it.copy(
                            updating = false,
                            updateReview = null,
                            notice = UserscriptNotice(
                                UserscriptNotice.Kind.SCRIPT_UNKNOWN,
                                scriptName = review.name,
                            ),
                        )
                    }
                    reloadScripts()
                    return@launch
                }
                val parsed = UserscriptHeaderParser.parse(pending.source)
                if (parsed !is UserscriptParseResult.Success) {
                    _state.update {
                        it.copy(
                            updating = false,
                            notice = UserscriptNotice(
                                kind = UserscriptNotice.Kind.UPDATE_APPROVAL_FAILED,
                                scriptName = review.name,
                                parseErrors = (parsed as UserscriptParseResult.Failure).errors,
                            ),
                        )
                    }
                    return@launch
                }
                when (val runtimeOutcome = runtime.updateScript(record.id, pending.source, parsed.manifest)) {
                    is UserscriptRuntimeInstall.Rejected -> {
                        _state.update {
                            it.copy(
                                updating = false,
                                notice = UserscriptNotice(
                                    kind = UserscriptNotice.Kind.UPDATE_APPROVAL_FAILED,
                                    scriptName = review.name,
                                    runtimeError = runtimeOutcome.error,
                                ),
                            )
                        }
                    }

                    UserscriptRuntimeInstall.Installed -> {
                        when (val approval = storage.approvePendingUpdate(record.id, clock())) {
                            is UserscriptApprovalOutcome.Approved -> {
                                deferredUpdateIds.remove(record.id)
                                _state.update {
                                    it.copy(
                                        updating = false,
                                        updateReview = null,
                                        notice = UserscriptNotice(
                                            kind = UserscriptNotice.Kind.UPDATE_APPROVED,
                                            scriptName = review.name,
                                            appliedCount = 1,
                                        ),
                                    )
                                }
                                reloadScripts()
                            }

                            is UserscriptApprovalOutcome.Malformed -> {
                                _state.update {
                                    it.copy(
                                        updating = false,
                                        notice = UserscriptNotice(
                                            kind = UserscriptNotice.Kind.UPDATE_APPROVAL_FAILED,
                                            scriptName = review.name,
                                            parseErrors = approval.errors,
                                        ),
                                    )
                                }
                            }

                            UserscriptApprovalOutcome.NothingPending,
                            UserscriptApprovalOutcome.NotFound,
                            -> {
                                _state.update {
                                    it.copy(
                                        updating = false,
                                        updateReview = null,
                                        notice = UserscriptNotice(
                                            kind = UserscriptNotice.Kind.OPERATION_FAILED,
                                            scriptName = review.name,
                                        ),
                                    )
                                }
                                reloadScripts()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        updating = false,
                        notice = UserscriptNotice(
                            kind = UserscriptNotice.Kind.OPERATION_FAILED,
                            scriptName = review.name,
                        ),
                    )
                }
            }
        }
    }

    /** Explicitly declines a wider-access update; the stored approved source is unchanged. */
    fun declinePendingUpdate() {
        val review = _state.value.updateReview ?: return
        if (_state.value.updating) return
        _state.update { it.copy(updating = true) }
        scope.launch {
            try {
                when (storage.discardPendingUpdate(review.scriptId)) {
                    is UserscriptMutationResult.Updated -> {
                        deferredUpdateIds += review.scriptId
                        _state.update {
                            it.copy(
                                updating = false,
                                updateReview = null,
                                notice = UserscriptNotice(
                                    kind = UserscriptNotice.Kind.UPDATE_DECLINED,
                                    scriptName = review.name,
                                ),
                            )
                        }
                        reloadScripts()
                    }

                    UserscriptMutationResult.NotFound -> {
                        _state.update {
                            it.copy(
                                updating = false,
                                updateReview = null,
                                notice = UserscriptNotice(
                                    kind = UserscriptNotice.Kind.SCRIPT_UNKNOWN,
                                    scriptName = review.name,
                                ),
                            )
                        }
                        reloadScripts()
                    }
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        updating = false,
                        notice = UserscriptNotice(
                            kind = UserscriptNotice.Kind.OPERATION_FAILED,
                            scriptName = review.name,
                        ),
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------------------
    // Logs
    // -------------------------------------------------------------------------------------

    /** Opens the per-script log view with the W14-03 log buffer entries, newest first. */
    fun openLogs(scriptId: String) {
        val name = _state.value.scripts.firstOrNull { it.id == scriptId }?.name
        _state.update {
            it.copy(
                logsScriptId = scriptId,
                logsScriptName = name,
                logs = emptyList(),
                logsLoading = true,
                logsError = false,
            )
        }
        scope.launch { loadLogs(scriptId) }
    }

    /** Reloads the visible log view. */
    fun refreshLogs() {
        val scriptId = _state.value.logsScriptId ?: return
        _state.update { it.copy(logsLoading = true, logsError = false) }
        scope.launch { loadLogs(scriptId) }
    }

    /** Closes the per-script log view. */
    fun closeLogs() {
        _state.update {
            it.copy(
                logsScriptId = null,
                logsScriptName = null,
                logs = emptyList(),
                logsLoading = false,
                logsError = false,
            )
        }
    }

    /** Clears the log buffer entries of the script whose log view is open. */
    fun clearLogsForCurrentScript() {
        val scriptId = _state.value.logsScriptId ?: return
        scope.launch {
            try {
                val removed = runtime.clearLogsFor(scriptId)
                _state.update {
                    it.copy(
                        logs = emptyList(),
                        notice = UserscriptNotice(
                            kind = UserscriptNotice.Kind.LOGS_CLEARED,
                            scriptName = it.logsScriptName,
                            count = removed,
                        ),
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        notice = UserscriptNotice(
                            kind = UserscriptNotice.Kind.OPERATION_FAILED,
                            scriptName = it.logsScriptName,
                        ),
                    )
                }
            }
        }
    }

    /** Clears every retained log buffer entry. */
    fun clearAllLogs() {
        scope.launch {
            try {
                val removed = runtime.clearAllLogs()
                _state.update {
                    it.copy(
                        logs = if (it.logsScriptId != null) emptyList() else it.logs,
                        notice = UserscriptNotice(
                            kind = UserscriptNotice.Kind.LOGS_CLEARED,
                            scriptName = it.logsScriptName,
                            count = removed,
                        ),
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        notice = UserscriptNotice(
                            kind = UserscriptNotice.Kind.OPERATION_FAILED,
                            scriptName = it.logsScriptName,
                        ),
                    )
                }
            }
        }
    }

    private suspend fun loadLogs(scriptId: String) {
        try {
            val lines = runtime.logEntriesFor(scriptId)
                .map(UserscriptPresentation::logLine)
                .sortedByDescending { it.sequence }
            _state.update {
                if (it.logsScriptId != scriptId) {
                    it
                } else {
                    it.copy(logs = lines, logsLoading = false, logsError = false)
                }
            }
        } catch (e: Exception) {
            _state.update {
                if (it.logsScriptId != scriptId) {
                    it
                } else {
                    it.copy(logsLoading = false, logsError = true, logs = emptyList())
                }
            }
        }
    }

    // -------------------------------------------------------------------------------------
    // Clear with data
    // -------------------------------------------------------------------------------------

    /** Shows the destructive clear-with-data confirmation with the current counts. */
    fun requestClearAll() {
        if (_state.value.clearing) return
        val scripts = _state.value.scripts
        val logCount = try {
            runtime.totalLogCount()
        } catch (e: Exception) {
            0
        }
        _state.update {
            it.copy(
                clearPrompt = UserscriptClearPrompt(
                    scriptCount = scripts.size,
                    pendingUpdateCount = scripts.count { script -> script.hasPendingUpdate },
                    logCount = logCount,
                ),
            )
        }
    }

    /** Cancels the clear-with-data confirmation; nothing is removed. */
    fun cancelClearAll() {
        if (_state.value.clearing) return
        _state.update { it.copy(clearPrompt = null) }
    }

    /** Executes clear-with-data in the runtime (scripts, GM values, logs) and the store. */
    fun confirmClearAll() {
        val prompt = _state.value.clearPrompt ?: return
        if (_state.value.clearing) return
        _state.update { it.copy(clearing = true) }
        scope.launch {
            try {
                runtime.clearWithData()
                storage.clearAllWithData()
                deferredUpdateIds.clear()
                _state.update {
                    it.copy(
                        clearing = false,
                        clearPrompt = null,
                        updateReview = null,
                        logsScriptId = null,
                        logsScriptName = null,
                        logs = emptyList(),
                        logsLoading = false,
                        logsError = false,
                        scripts = emptyList(),
                        notice = UserscriptNotice(
                            kind = UserscriptNotice.Kind.CLEAR_CONFIRMED,
                            count = prompt.scriptCount,
                        ),
                    )
                }
                reloadScripts()
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        clearing = false,
                        clearPrompt = null,
                        notice = UserscriptNotice(UserscriptNotice.Kind.OPERATION_FAILED),
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------------------
    // Internals
    // -------------------------------------------------------------------------------------

    private suspend fun reloadScripts() {
        try {
            val records = storage.list()
            val summaries = records
                .map(UserscriptPresentation::summary)
                .sortedWith(compareBy({ it.name.lowercase() }, { it.id }))
            _state.update { it.copy(loading = false, loadError = false, scripts = summaries) }
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, loadError = true) }
        }
    }
}
