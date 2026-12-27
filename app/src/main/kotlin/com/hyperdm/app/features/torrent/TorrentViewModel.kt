package com.hyperdm.app.features.torrent

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import com.hyperdm.app.downloads.torrent.TorrentSafAutoPublish
import com.hyperdm.downloads.torrent.TorrentAddRequest
import com.hyperdm.downloads.torrent.TorrentAddResult
import com.hyperdm.downloads.torrent.TorrentAutoSavePolicy
import com.hyperdm.downloads.torrent.TorrentBoundaryPriorityPolicy
import com.hyperdm.downloads.torrent.TorrentEngine
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TorrentFileEntry
import com.hyperdm.downloads.torrent.TorrentInputParser
import com.hyperdm.downloads.torrent.TorrentJobState
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TorrentOperationResult
import com.hyperdm.downloads.torrent.TorrentParseResult
import com.hyperdm.downloads.torrent.TorrentPriority
import com.hyperdm.downloads.torrent.TorrentRemovalMode
import com.hyperdm.downloads.torrent.TorrentSafPublishResult
import com.hyperdm.downloads.torrent.TorrentTextInput
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Immutable state of the Torrents screen.
 *
 * Only inputs live here; derived list projections ([jobRows], [folderGroups], [listState],
 * [detailJob]) are computed from them, so the screen never sorts or filters on its own.
 */
data class TorrentUiState(
    val isLoading: Boolean = true,
    /** Error from the job observation stream (or an unavailable engine); shown as the error state. */
    val loadError: TorrentError? = null,
    /** True once the engine reported [TorrentErrorCode.ENGINE_UNAVAILABLE]; mutations are disabled. */
    val engineUnavailable: Boolean = false,
    val jobs: List<TorrentJobState> = emptyList(),
    val searchQuery: String = "",
    val statusFilter: TorrentStatusFilter = TorrentStatusFilter.ALL,
    val sortOption: TorrentSortOption = TorrentSortOption.ADDED,
    val sortDirection: TorrentSortDirection = TorrentSortDirection.DESCENDING,
    val layout: TorrentListLayout = TorrentListLayout.FOLDERS,
    val selectionMode: Boolean = false,
    val selectedJobIds: Set<String> = emptySet(),
    val detailJobId: String? = null,
    val busyJobIds: Set<String> = emptySet(),
    // Add-torrent form (2.10.1, 2.10.6, 2.10.7, 2.10.10).
    val addInput: String = "",
    val addInputError: TorrentError? = null,
    val isAdding: Boolean = false,
    val addStartPaused: Boolean = false,
    val prioritizeFirstPiece: Boolean = true,
    val prioritizeLastPiece: Boolean = true,
    /** SAF tree URI chosen for the new torrent's save folder; null keeps the default folder. */
    val saveFolderUri: String? = null,
    /** Auto-save `.torrent` metainfo (2.10.7); off by default and requires a folder URI. */
    val autoSaveEnabled: Boolean = false,
    val autoSaveFolderUri: String? = null,
    /** Set while the remove-confirmation dialog is shown. */
    val pendingRemoval: TorrentRemovalRequest? = null,
) {
    /** Jobs passing search and status filter, in the selected sort order. */
    val visibleJobs: List<TorrentJobState>
        get() = TorrentListProjection.sort(
            TorrentListProjection.filter(jobs, searchQuery, statusFilter),
            sortOption,
            sortDirection,
        )

    val jobRows: List<TorrentJobRow>
        get() = visibleJobs.map {
            TorrentJobRow(job = it, isSelected = it.id in selectedJobIds, isBusy = it.id in busyJobIds)
        }

    /** Folder view sections for the visible rows (default folder first). */
    val folderGroups: List<TorrentFolderGroup>
        get() = TorrentListProjection.groupByFolder(jobRows)

    val listState: TorrentListState
        get() = when {
            isLoading && jobs.isEmpty() -> TorrentListState.LOADING
            loadError != null -> TorrentListState.ERROR
            jobs.isEmpty() -> TorrentListState.EMPTY
            jobRows.isEmpty() -> TorrentListState.NO_MATCHES
            else -> TorrentListState.CONTENT
        }

    /** Snapshot of the job whose files are open, or null when the job disappeared. */
    val detailJob: TorrentJobState?
        get() = detailJobId?.let { id -> jobs.firstOrNull { it.id == id } }

    val selectedJobs: List<TorrentJobState>
        get() = jobs.filter { it.id in selectedJobIds }

    val canSubmitAdd: Boolean
        get() = !isAdding && !engineUnavailable && addInput.isNotBlank()

    /**
     * True when the load error is marked retryable by the contract (W11-10 F-08). The screen
     * offers the retry affordance only when this holds so a non-retryable failure such as
     * `ENGINE_UNAVAILABLE` never invites a fruitless retry.
     */
    val canRetryLoad: Boolean
        get() = loadError?.retryable == true

    /** Boundary piece policy sent with the next add (2.10.6). */
    val boundaryPolicy: TorrentBoundaryPriorityPolicy
        get() = TorrentBoundaryPriorityPolicy(
            prioritizeFirstPiece = prioritizeFirstPiece,
            prioritizeLastPiece = prioritizeLastPiece,
        )

    /** Auto-save policy sent with the next add; OFF unless both the switch and a folder are set. */
    val autoSavePolicy: TorrentAutoSavePolicy
        get() = if (autoSaveEnabled && !autoSaveFolderUri.isNullOrBlank()) {
            TorrentAutoSavePolicy(enabled = true, folderUri = autoSaveFolderUri)
        } else {
            TorrentAutoSavePolicy.OFF
        }

    /**
     * Redacted text form (W11-10 F-02): the raw add-field text (a pasted magnet may carry
     * passkey trackers) and the chosen SAF folder URIs are never printed, nor are the raw
     * job models (their own `toString()` is redacted).
     */
    override fun toString(): String =
        "TorrentUiState(isLoading=$isLoading, loadError=$loadError, " +
            "engineUnavailable=$engineUnavailable, jobs=${jobs.size}, " +
            "searchQuery=$searchQuery, statusFilter=$statusFilter, sortOption=$sortOption, " +
            "sortDirection=$sortDirection, layout=$layout, selectionMode=$selectionMode, " +
            "selectedJobIds=$selectedJobIds, detailJobId=$detailJobId, " +
            "busyJobIds=$busyJobIds, " +
            "addInput=${if (addInput.isNotEmpty()) REDACTED_URI else "\"\""}, " +
            "addInputError=$addInputError, isAdding=$isAdding, " +
            "addStartPaused=$addStartPaused, prioritizeFirstPiece=$prioritizeFirstPiece, " +
            "prioritizeLastPiece=$prioritizeLastPiece, " +
            "saveFolderUri=${if (saveFolderUri != null) REDACTED_URI else "null"}, " +
            "autoSaveEnabled=$autoSaveEnabled, " +
            "autoSaveFolderUri=${if (autoSaveFolderUri != null) REDACTED_URI else "null"}, " +
            "pendingRemoval=$pendingRemoval)"
}

/**
 * ViewModel for the Torrents screen (2.10.1–2.10.7, 2.10.10, 2.10.11 UI).
 *
 * Depends only on the frozen `TorrentEngine` port and the pure W11-01 models; no engine library
 * type is visible here. Every action calls the engine, and the job list is always the engine's
 * `observeJobs()` stream, never an optimistic copy.
 */
@HiltViewModel
class TorrentViewModel @Inject constructor(
    private val engine: TorrentEngine,
    private val safAutoPublish: TorrentSafAutoPublish = TorrentSafAutoPublish.Disabled,
) : ViewModel() {

    /** Completed SAF-folder jobs already handed to the publisher by this ViewModel instance. */
    private val autoPublishAttempted = HashSet<String>()

    private val _ui = MutableStateFlow(TorrentUiState())
    val ui: StateFlow<TorrentUiState> = _ui.asStateFlow()

    private val _events = Channel<TorrentUiEvent>(Channel.UNLIMITED)
    /** One-shot snackbar notices; each item is consumed exactly once by the screen. */
    val events: Flow<TorrentUiEvent> = _events.receiveAsFlow()

    private var observationJob: Job? = null

    init {
        observeJobs()
    }

    // ---------------------------------------------------------------------------------------
    // Job list observation
    // ---------------------------------------------------------------------------------------

    private fun observeJobs() {
        observationJob?.cancel()
        _ui.update { it.copy(isLoading = true, loadError = null) }
        observationJob = viewModelScope.launch {
            try {
                engine.observeJobs().collect { jobs ->
                    _ui.update { state -> state.withJobs(jobs) }
                    jobs.forEach(::autoPublishIfNeeded)
                }
                _ui.update { it.copy(isLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The contract returns typed errors from operations; an exception escaping the
                // stream is unexpected, so it is reported as a generic engine error.
                _ui.update { it.copy(isLoading = false, loadError = engineFailure()) }
            }
        }
    }

    /** Reloads after an error state (retry button). */
    fun retryLoad() {
        observeJobs()
    }

    /**
     * Publishes a completed job's payload into the SAF folder the user picked as its save folder
     * (W11-11). Each job is attempted once per ViewModel instance; a failure surfaces the typed
     * error as a one-shot notice (permission denied vs. storage), and nothing logs the folder URI.
     */
    private fun autoPublishIfNeeded(job: TorrentJobState) {
        if (job.status != TorrentJobStatus.COMPLETED) return
        if (!job.saveDirectory.orEmpty().trim().startsWith(SAF_SCHEME, ignoreCase = true)) return
        if (!autoPublishAttempted.add(job.id)) return
        viewModelScope.launch {
            val result = try {
                safAutoPublish.publishCompleted(job)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            }
            val failure = result as? TorrentSafPublishResult.Failed ?: return@launch
            val notice = when (failure.error.code) {
                TorrentErrorCode.PERMISSION_DENIED -> R.string.w11_error_permission_denied
                else -> R.string.w11_error_storage
            }
            emitNotice(UiText.of(notice))
        }
    }

    private fun TorrentUiState.withJobs(jobs: List<TorrentJobState>): TorrentUiState {
        val aliveIds = jobs.mapTo(HashSet()) { it.id }
        val selection = selectedJobIds.filterTo(LinkedHashSet()) { it in aliveIds }
        val pending = pendingRemoval
            ?.let { request -> request.jobIds.filter { it in aliveIds } }
            ?.takeIf { it.isNotEmpty() }
            ?.let(::TorrentRemovalRequest)
        return copy(
            isLoading = false,
            loadError = null,
            jobs = jobs,
            selectedJobIds = selection,
            selectionMode = selectionMode && selection.isNotEmpty(),
            detailJobId = detailJobId?.takeIf { it in aliveIds },
            busyJobIds = busyJobIds.filterTo(HashSet()) { it in aliveIds },
            pendingRemoval = pending,
        )
    }

    // ---------------------------------------------------------------------------------------
    // Search, filter, sort, layout
    // ---------------------------------------------------------------------------------------

    fun setSearchQuery(query: String) {
        _ui.update { it.copy(searchQuery = query.take(MAX_SEARCH_LENGTH)) }
    }

    fun setStatusFilter(filter: TorrentStatusFilter) {
        _ui.update { it.copy(statusFilter = filter) }
    }

    fun clearFilters() {
        _ui.update { it.copy(searchQuery = "", statusFilter = TorrentStatusFilter.ALL) }
    }

    fun setSortOption(option: TorrentSortOption) {
        _ui.update { it.copy(sortOption = option, sortDirection = option.naturalDirection) }
    }

    fun toggleSortDirection() {
        _ui.update {
            it.copy(
                sortDirection = if (it.sortDirection == TorrentSortDirection.ASCENDING) {
                    TorrentSortDirection.DESCENDING
                } else {
                    TorrentSortDirection.ASCENDING
                },
            )
        }
    }

    fun setLayout(layout: TorrentListLayout) {
        _ui.update { it.copy(layout = layout) }
    }

    fun toggleLayout() {
        _ui.update {
            it.copy(
                layout = if (it.layout == TorrentListLayout.FOLDERS) {
                    TorrentListLayout.FLAT
                } else {
                    TorrentListLayout.FOLDERS
                },
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Add torrent (2.10.1, 2.10.6 first/last piece, 2.10.7 auto-save, 2.10.10 SAF folder)
    // ---------------------------------------------------------------------------------------

    fun onAddInputChange(value: String) {
        _ui.update { it.copy(addInput = value.take(MAX_ADD_INPUT_LENGTH), addInputError = null) }
    }

    /**
     * Validates the typed magnet/info-hash input and asks the engine to add it.
     * Returns false (with [TorrentUiState.addInputError] set) when the input cannot be added,
     * so the dialog stays open; true once a request is sent.
     */
    fun submitAddText(): Boolean {
        val state = _ui.value
        if (state.isAdding || state.engineUnavailable) return false
        val parsed = when (val result = TorrentInputParser.parseTextInput(state.addInput)) {
            is TorrentParseResult.Invalid -> {
                _ui.update { it.copy(addInputError = result.error) }
                return false
            }
            is TorrentParseResult.Success -> result.value
        }
        val rawMagnet = state.addInput.trim()
        val request = buildAddRequest(state)
        _ui.update { it.copy(isAdding = true, addInputError = null) }
        viewModelScope.launch {
            val result = try {
                when (parsed) {
                    is TorrentTextInput.Magnet -> engine.addMagnet(rawMagnet, request)
                    is TorrentTextInput.InfoHash -> engine.addInfoHash(parsed.infoHash, request)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                TorrentAddResult.Failed(engineFailure())
            }
            finishAdd(result)
        }
        return true
    }

    /** Adds `.torrent` metainfo bytes chosen through the system document picker. */
    fun addTorrentFileBytes(bytes: ByteArray) {
        val state = _ui.value
        if (state.isAdding || state.engineUnavailable) return
        if (bytes.isEmpty() || bytes.size > MAX_TORRENT_FILE_BYTES) {
            emitNotice(UiText.of(R.string.w11_error_invalid_torrent_file))
            return
        }
        val request = buildAddRequest(state)
        _ui.update { it.copy(isAdding = true, addInputError = null) }
        viewModelScope.launch {
            val result = try {
                engine.addTorrentFile(bytes, request)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                TorrentAddResult.Failed(engineFailure())
            }
            finishAdd(result)
        }
    }

    /** The document picker returned a URI whose bytes could not be read. */
    fun onTorrentFileReadFailed() {
        emitNotice(UiText.of(R.string.w11_error_torrent_file_unreadable))
    }

    private fun finishAdd(result: TorrentAddResult) {
        when (result) {
            is TorrentAddResult.Added -> {
                _ui.update { it.copy(isAdding = false, addInput = "", addInputError = null) }
                emitNotice(UiText.of(R.string.w11_notice_added, result.state.displayName))
            }
            is TorrentAddResult.Duplicate -> {
                val duplicate = TorrentError(TorrentErrorCode.DUPLICATE_TORRENT, "Torrent already exists.")
                val existingName = _ui.value.jobs.firstOrNull { it.id == result.existingJobId }?.displayName
                _ui.update { it.copy(isAdding = false, addInputError = duplicate) }
                emitNotice(
                    if (existingName != null) {
                        UiText.of(R.string.w11_error_duplicate_torrent, existingName)
                    } else {
                        UiText.of(R.string.w11_error_duplicate)
                    },
                )
            }
            is TorrentAddResult.Rejected -> {
                _ui.update { it.copy(isAdding = false, addInputError = result.error) }
                if (result.error.code == TorrentErrorCode.ENGINE_UNAVAILABLE) {
                    markEngineUnavailable(result.error)
                }
                // W11-10 F-04: every rejection is announced as a fixed, non-echoing notice so a
                // failure is visible and spoken even after the add dialog has closed.
                emitNotice(result.error.toUiText())
            }
            is TorrentAddResult.Failed -> {
                _ui.update { it.copy(isAdding = false) }
                handleFailure(result.error)
            }
        }
    }

    fun setAddStartPaused(paused: Boolean) {
        _ui.update { it.copy(addStartPaused = paused) }
    }

    fun setPrioritizeFirstPiece(enabled: Boolean) {
        _ui.update { it.copy(prioritizeFirstPiece = enabled) }
    }

    fun setPrioritizeLastPiece(enabled: Boolean) {
        _ui.update { it.copy(prioritizeLastPiece = enabled) }
    }

    /** The SAF folder picker returned a tree whose persistable grant could not be kept. */
    fun onFolderPermissionFailed() {
        emitNotice(UiText.of(R.string.w11_error_permission_denied))
    }

    /** Result of the SAF folder picker for the save directory; null restores the default. */
    fun setSaveFolder(folderUri: String?) {
        _ui.update { it.copy(saveFolderUri = folderUri?.takeIf { uri -> uri.isNotBlank() }) }
    }

    /** Result of the SAF folder picker for auto-save; clearing the folder switches it off. */
    fun setAutoSaveFolder(folderUri: String?) {
        val clean = folderUri?.takeIf { it.isNotBlank() }
        _ui.update { state ->
            state.copy(
                autoSaveFolderUri = clean,
                autoSaveEnabled = state.autoSaveEnabled && clean != null,
            )
        }
    }

    fun setAutoSaveEnabled(enabled: Boolean) {
        if (!enabled) {
            _ui.update { it.copy(autoSaveEnabled = false) }
            return
        }
        if (_ui.value.autoSaveFolderUri.isNullOrBlank()) {
            emitNotice(UiText.of(R.string.w11_add_auto_save_requires_folder))
            return
        }
        _ui.update { it.copy(autoSaveEnabled = true) }
    }

    private fun buildAddRequest(state: TorrentUiState): TorrentAddRequest = TorrentAddRequest(
        saveDirectory = state.saveFolderUri,
        startPaused = state.addStartPaused,
        boundaryPriority = state.boundaryPolicy,
        autoSave = state.autoSavePolicy,
    )

    // ---------------------------------------------------------------------------------------
    // Selection mode and bulk actions
    // ---------------------------------------------------------------------------------------

    /** Enters selection mode, optionally pre-selecting the given jobs that still exist. */
    fun startSelection(jobIds: Collection<String> = emptyList()) {
        val existing = _ui.value.jobs.mapTo(HashSet()) { it.id }
        val valid = jobIds.filterTo(LinkedHashSet()) { it in existing }
        _ui.update { it.copy(selectionMode = true, selectedJobIds = it.selectedJobIds + valid) }
    }

    fun toggleSelectionMode() {
        _ui.update { state ->
            if (state.selectionMode) {
                state.copy(selectionMode = false, selectedJobIds = emptySet())
            } else {
                state.copy(selectionMode = true, selectedJobIds = emptySet())
            }
        }
    }

    /** Toggles one job in selection mode; deselecting the last job leaves selection mode. */
    fun toggleJobSelection(jobId: String) {
        _ui.update { state ->
            if (!state.selectionMode || state.jobs.none { it.id == jobId }) return@update state
            val next = if (jobId in state.selectedJobIds) {
                state.selectedJobIds - jobId
            } else {
                state.selectedJobIds + jobId
            }
            state.copy(selectedJobIds = next, selectionMode = next.isNotEmpty())
        }
    }

    /** Selects every job currently visible under the search and status filter. */
    fun selectAllVisible() {
        _ui.update { state ->
            val visible = state.visibleJobs.mapTo(LinkedHashSet()) { it.id }
            state.copy(
                selectedJobIds = visible,
                selectionMode = state.selectionMode || visible.isNotEmpty(),
            )
        }
    }

    fun clearSelection() {
        _ui.update { it.copy(selectionMode = false, selectedJobIds = emptySet()) }
    }

    fun bulkPauseSelected() {
        runBulk(TorrentBulkAction.PAUSE)
    }

    fun bulkResumeSelected() {
        runBulk(TorrentBulkAction.RESUME)
    }

    fun bulkRemoveSelected() {
        requestRemoveJobs(_ui.value.selectedJobIds)
    }

    private fun runBulk(action: TorrentBulkAction) {
        val state = _ui.value
        if (state.engineUnavailable) return
        val targets = state.selectedJobs.filter { it.id !in state.busyJobIds && action.canApply(it) }
        if (targets.isEmpty()) {
            clearSelection()
            return
        }
        val ids = targets.map { it.id }
        _ui.update { it.copy(busyJobIds = it.busyJobIds + ids) }
        viewModelScope.launch {
            var failures = 0
            for (id in ids) {
                val result = try {
                    action.execute(engine, id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    TorrentOperationResult.Failure(engineFailure())
                }
                if (result is TorrentOperationResult.Failure) {
                    failures += 1
                    if (result.error.code == TorrentErrorCode.ENGINE_UNAVAILABLE) {
                        markEngineUnavailable(result.error)
                    }
                }
                unmarkBusy(id)
            }
            _ui.update { current ->
                current.copy(
                    selectionMode = false,
                    selectedJobIds = emptySet(),
                    busyJobIds = current.busyJobIds - ids.toSet(),
                )
            }
            if (failures == 0) {
                emitNotice(UiText.of(R.string.w11_notice_bulk_done, ids.size))
            } else {
                emitNotice(UiText.of(R.string.w11_notice_bulk_failed, failures))
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Per-job actions (2.10.9 force check, 2.10.11 safe remove)
    // ---------------------------------------------------------------------------------------

    fun pauseJob(jobId: String) {
        runJobOperation(jobId) { engine.pause(jobId) }
    }

    fun resumeJob(jobId: String) {
        runJobOperation(jobId) { engine.resume(jobId) }
    }

    fun forceRecheckJob(jobId: String) {
        runJobOperation(jobId) { engine.forceRecheck(jobId) }
    }

    private fun runJobOperation(jobId: String, operation: suspend () -> TorrentOperationResult) {
        val state = _ui.value
        if (state.engineUnavailable || jobId.isBlank() || jobId in state.busyJobIds) return
        markBusy(jobId)
        viewModelScope.launch {
            val result = try {
                operation()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                TorrentOperationResult.Failure(engineFailure())
            }
            unmarkBusy(jobId)
            if (result is TorrentOperationResult.Failure) {
                handleFailure(result.error)
            }
        }
    }

    /** Opens the remove confirmation for the given jobs (kept files vs scoped delete). */
    fun requestRemoveJobs(jobIds: Collection<String>) {
        val existing = _ui.value.jobs.mapTo(HashSet()) { it.id }
        val targets = jobIds.filterTo(LinkedHashSet()) { it in existing }
        if (targets.isEmpty()) return
        _ui.update { it.copy(pendingRemoval = TorrentRemovalRequest(targets.toList())) }
    }

    fun requestRemoveJob(jobId: String) {
        requestRemoveJobs(listOf(jobId))
    }

    fun cancelRemove() {
        _ui.update { it.copy(pendingRemoval = null) }
    }

    /** Executes the confirmed removal with the chosen [TorrentRemovalMode]. */
    fun confirmRemove(mode: TorrentRemovalMode) {
        if (_ui.value.engineUnavailable) return
        val request = _ui.value.pendingRemoval ?: return
        _ui.update { it.copy(pendingRemoval = null) }
        val state = _ui.value
        val existing = state.jobs.mapTo(HashSet()) { it.id }
        val targets = request.jobIds.filter { it in existing && it !in state.busyJobIds }
        if (targets.isEmpty()) {
            clearSelection()
            return
        }
        _ui.update { it.copy(busyJobIds = it.busyJobIds + targets) }
        viewModelScope.launch {
            var failures = 0
            for (id in targets) {
                val result = try {
                    engine.remove(id, mode)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    TorrentOperationResult.Failure(engineFailure())
                }
                if (result is TorrentOperationResult.Failure) {
                    failures += 1
                    if (result.error.code == TorrentErrorCode.ENGINE_UNAVAILABLE) {
                        markEngineUnavailable(result.error)
                    }
                }
                unmarkBusy(id)
            }
            _ui.update { current ->
                current.copy(
                    selectionMode = false,
                    selectedJobIds = emptySet(),
                    busyJobIds = current.busyJobIds - targets.toSet(),
                )
            }
            if (failures > 0) {
                emitNotice(UiText.of(R.string.w11_notice_bulk_failed, failures))
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Job details and live file priorities (2.10.4, 2.10.5)
    // ---------------------------------------------------------------------------------------

    fun openJobDetails(jobId: String) {
        if (_ui.value.jobs.none { it.id == jobId }) return
        _ui.update { it.copy(detailJobId = jobId) }
    }

    fun closeJobDetails() {
        _ui.update { it.copy(detailJobId = null) }
    }

    /** Live per-file priority change; unanswered indices keep their current priority. */
    fun setFilePriorities(jobId: String, priorities: Map<Int, TorrentPriority>) {
        val state = _ui.value
        if (state.engineUnavailable || jobId in state.busyJobIds) return
        val valid = priorities.filterKeys { it >= 0 }
        if (valid.isEmpty()) return
        markBusy(jobId)
        viewModelScope.launch {
            val result = try {
                engine.setFilePriorities(jobId, valid)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                TorrentOperationResult.Failure(engineFailure())
            }
            unmarkBusy(jobId)
            if (result is TorrentOperationResult.Failure) {
                handleFailure(result.error)
            }
        }
    }

    fun setFilePriority(jobId: String, fileIndex: Int, priority: TorrentPriority) {
        setFilePriorities(jobId, mapOf(fileIndex to priority))
    }

    /** Checkbox action on a file row: selected files are NORMAL, unselected ones SKIP. */
    fun toggleFileSelected(jobId: String, file: TorrentFileEntry) {
        val next = if (file.isSelected) TorrentPriority.SKIP else TorrentPriority.NORMAL
        setFilePriority(jobId, file.index, next)
    }

    /** Applies [priority] to every file of the job in one live update. */
    fun setAllFilePriorities(jobId: String, priority: TorrentPriority) {
        val job = _ui.value.jobs.firstOrNull { it.id == jobId } ?: return
        if (job.files.isEmpty()) return
        setFilePriorities(jobId, job.files.associate { it.index to priority })
    }

    // ---------------------------------------------------------------------------------------
    // Shared helpers
    // ---------------------------------------------------------------------------------------

    private fun markBusy(jobId: String) {
        _ui.update { it.copy(busyJobIds = it.busyJobIds + jobId) }
    }

    private fun unmarkBusy(jobId: String) {
        _ui.update { it.copy(busyJobIds = it.busyJobIds - jobId) }
    }

    private fun markEngineUnavailable(error: TorrentError) {
        _ui.update { state ->
            state.copy(
                engineUnavailable = true,
                loadError = if (state.jobs.isEmpty() && state.loadError == null) error else state.loadError,
            )
        }
    }

    private fun handleFailure(error: TorrentError) {
        if (error.code == TorrentErrorCode.ENGINE_UNAVAILABLE) markEngineUnavailable(error)
        emitNotice(error.toUiText())
    }

    private fun emitNotice(text: UiText) {
        _events.trySend(TorrentUiEvent.Notice(text))
    }

    /** User-safe placeholder for an unexpected exception from the engine port. */
    private fun engineFailure(): TorrentError = TorrentError(
        TorrentErrorCode.ENGINE_ERROR,
        "The torrent engine could not complete the request.",
        // Re-observing the job stream is a meaningful retry for a stream failure (W11-10 F-08).
        retryable = true,
    )

    private enum class TorrentBulkAction {
        PAUSE {
            override fun canApply(job: TorrentJobState): Boolean =
                job.isActive || job.status == TorrentJobStatus.PAUSED

            override suspend fun execute(engine: TorrentEngine, jobId: String): TorrentOperationResult =
                engine.pause(jobId)
        },
        RESUME {
            override fun canApply(job: TorrentJobState): Boolean =
                job.status == TorrentJobStatus.PAUSED ||
                    job.status == TorrentJobStatus.QUEUED ||
                    job.status == TorrentJobStatus.FAILED

            override suspend fun execute(engine: TorrentEngine, jobId: String): TorrentOperationResult =
                engine.resume(jobId)
        },
        ;

        abstract fun canApply(job: TorrentJobState): Boolean
        abstract suspend fun execute(engine: TorrentEngine, jobId: String): TorrentOperationResult
    }

    private companion object {
        const val SAF_SCHEME = "content://"
        const val MAX_ADD_INPUT_LENGTH = 16_384
        const val MAX_SEARCH_LENGTH = 200
    }
}
