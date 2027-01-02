package com.hyperdm.app.features.vault

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.hyperdm.core.vault.PasswordGenerator
import com.hyperdm.core.vault.PasswordGeneratorConfig
import com.hyperdm.core.vault.PasswordStrength
import com.hyperdm.core.vault.PasswordVaultRepository
import com.hyperdm.core.vault.PasswordValidationResult
import com.hyperdm.core.vault.SecureRandomSource
import com.hyperdm.core.vault.VaultBulkAction
import com.hyperdm.core.vault.VaultDomainMatcher
import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.core.vault.VaultFolder
import com.hyperdm.core.vault.VaultFolderFilter
import com.hyperdm.core.vault.VaultRandomSource
import com.hyperdm.core.vault.VaultSearch
import com.hyperdm.core.vault.VaultSearchQuery
import com.hyperdm.core.vault.VaultSortOrder
import com.hyperdm.core.security.SecretKeyAuthRequiredException
import com.hyperdm.core.security.SecretKeyInvalidatedException
import com.hyperdm.storage.vault.VaultCryptoException
import com.hyperdm.storage.vault.VaultCryptoFailureReason
import com.hyperdm.storage.vault.VaultCsvFormat
import com.hyperdm.storage.vault.VaultKeyRotationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * ViewModel for the Wave 13 password vault screen (catalog 2.13.1 / 2.13.2, worker W13-06).
 *
 * Responsibilities:
 * - Lock gating: entries are only read from [PasswordVaultRepository] while the W13-03 lock
 *   session is accessible (unprotected or unlocked); locking cancels the repository collection
 *   and drops every decrypted value and draft from memory and UI state.
 * - List: filtering/sorting via [VaultSearch], multi-account grouping via
 *   [VaultSearch.groupBySite], folder filter and deterministic sort orders.
 * - Entry CRUD with notes and folder assignment; an entry is unique by id while several
 *   entries may share one site (multi-account).
 * - Password generator and strength meter through [PasswordGenerator] and [PasswordStrength].
 * - Selection mode with a bulk-delete confirmation routed to [PasswordVaultRepository.applyBulk].
 * - CSV / encrypted backup export and import delegated to [VaultTransferPort] (W13-04/W13-05
 *   codecs); exported payloads leave the ViewModel through [events] only.
 *
 * Secret hygiene: passwords, usernames, notes, generated passwords and PINs never appear in
 * logs, messages or `toString()` output; PIN input stays in the Compose screen and is passed
 * straight to [VaultLockSession.unlockWithPin].
 */
class VaultViewModel(
    private val repository: PasswordVaultRepository,
    private val lockSession: VaultLockSession,
    private val transferPort: VaultTransferPort,
    private val matcher: VaultDomainMatcher = VaultDomainMatcher.Default,
    private val randomSource: VaultRandomSource = SecureRandomSource,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val keyHealth: VaultKeyHealthPort = object : VaultKeyHealthPort {},
) : ViewModel() {

    private val _uiState = MutableStateFlow(VaultUiState())
    val uiState: StateFlow<VaultUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<VaultTransferEvent>(extraBufferCapacity = 1)

    /** One-shot export payloads the screen writes through SAF. Never cached. */
    val events: SharedFlow<VaultTransferEvent> = _events.asSharedFlow()

    private val allEntries = MutableStateFlow<List<VaultEntry>>(emptyList())
    private val folders = MutableStateFlow<List<VaultFolder>>(emptyList())
    private val contentPhase = MutableStateFlow(VaultContentPhase.LOADING)
    private val searchText = MutableStateFlow("")
    private val folderFilter = MutableStateFlow<VaultFolderFilter>(VaultFolderFilter.All)
    private val sortOrder = MutableStateFlow(VaultSortOrder.TITLE_ASC)
    private val selectionMode = MutableStateFlow(false)
    private val selectedIds = MutableStateFlow<Set<String>>(emptySet())
    private val editor = MutableStateFlow<VaultEditorState?>(null)
    private val pendingDelete = MutableStateFlow<VaultPendingDelete?>(null)
    private val unlockFeedback = MutableStateFlow<VaultUnlockFeedback?>(null)
    private val message = MutableStateFlow<VaultMessage?>(null)
    private val transferBusy = MutableStateFlow(false)
    private val isDeviceBound = MutableStateFlow(keyHealth.isDeviceAuthBound())
    private val keyInvalidated = MutableStateFlow(false)
    private val lockUi = MutableStateFlow<VaultLockUiState>(VaultLockUiState.Loading)

    private var dataJob: Job? = null
    private var lastLockState: VaultLockState? = null
    private var lastAccessible: Boolean? = null
    private var visibleIds: Set<String> = emptySet()
    private var messageSeq = 0L
    private var loadAuthRetried = false

    init {
        observeLockSession()
    }

    // ---------------------------------------------------------------------------------------
    // Lock session
    // ---------------------------------------------------------------------------------------

    private fun observeLockSession() {
        applyLockState(lockSession.state.value, force = true)
        viewModelScope.launch {
            lockSession.state.collect { state -> applyLockState(state) }
        }
    }

    private fun applyLockState(state: VaultLockState, force: Boolean = false) {
        if (!force && state == lastLockState) {
            // Same lock state: only refresh the countdown for a running lockout.
            if (lockUi.value is VaultLockUiState.Locked) {
                lockUi.value = mapLockState(state)
            }
            return
        }
        lastLockState = state
        lockUi.value = mapLockState(state)
        val accessible = isAccessible(lockUi.value)
        when {
            accessible && lastAccessible != true -> {
                lastAccessible = true
                startDataCollection()
            }
            !accessible && lastAccessible != false -> {
                lastAccessible = false
                stopDataCollectionAndClearSecrets()
            }
        }
        rebuildState()
    }

    private fun mapLockState(state: VaultLockState): VaultLockUiState = when (state) {
        VaultLockState.Uninitialized -> VaultLockUiState.Open()
        is VaultLockState.Locked -> VaultLockUiState.Locked(
            pinEnabled = state.pinEnabled,
            biometricEnabled = state.biometricEnabled,
            biometricAvailable = lockSession.isBiometricAvailable(),
            failedAttempts = state.failedAttempts,
            lockoutUntilEpochMillis = state.lockoutUntilEpochMillis,
            lockoutRemainingMillis = lockoutRemaining(state.lockoutUntilEpochMillis),
            autoLockTimeoutMillis = state.autoLockTimeoutMillis,
        )
        is VaultLockState.Unlocked -> VaultLockUiState.Unlocked(
            method = state.method,
            autoLockTimeoutMillis = state.autoLockTimeoutMillis,
        )
    }

    private fun lockoutRemaining(untilEpochMillis: Long?): Long =
        if (untilEpochMillis == null) 0L else (untilEpochMillis - clock()).coerceAtLeast(0L)

    private fun isAccessible(lock: VaultLockUiState): Boolean =
        lock is VaultLockUiState.Open || lock is VaultLockUiState.Unlocked

    /**
     * Drives time-based lock transitions (background auto-lock, lockout expiry) from the
     * screen's lifecycle tick and refreshes the lockout countdown.
     */
    fun onTimerTick() {
        lockSession.onTimerTick()
        val state = lockSession.state.value
        if (state != lastLockState) {
            applyLockState(state)
        } else {
            lockUi.value = mapLockState(state)
            rebuildState()
        }
    }

    /** Locks the vault immediately; decrypted entries and drafts are dropped. */
    fun lockNow() {
        if (!isAccessible(lockUi.value)) return
        lockSession.lockNow()
        applyLockState(lockSession.state.value)
    }

    /** Attempts to unlock with [pin]; the PIN is never stored in ViewModel state. */
    fun unlockWithPin(pin: String) {
        if (pin.isEmpty()) {
            unlockFeedback.value = VaultUnlockFeedback.PinRequired
            rebuildState()
            return
        }
        handleUnlockResult(lockSession.unlockWithPin(pin))
    }

    /** Shows the biometric prompt through the W13-03 session and maps its outcome. */
    fun unlockWithBiometric() {
        viewModelScope.launch {
            val result = try {
                lockSession.unlockWithBiometric()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                VaultLockResult.BiometricFailed
            }
            handleUnlockResult(result)
        }
    }

    private fun handleUnlockResult(result: VaultLockResult) {
        when (result) {
            is VaultLockResult.Unlocked -> {
                unlockFeedback.value = null
                applyLockState(lockSession.state.value)
                rotateVaultKeyIfUnbound()
            }
            is VaultLockResult.IncorrectPin ->
                unlockFeedback.value = VaultUnlockFeedback.IncorrectPin(result.remainingAttempts)
            is VaultLockResult.LockedOut ->
                unlockFeedback.value = VaultUnlockFeedback.LockedOut(result.untilEpochMillis)
            is VaultLockResult.PinPolicyViolation ->
                unlockFeedback.value = VaultUnlockFeedback.PinPolicyViolation(result.reason)
            VaultLockResult.BiometricNotEnabled ->
                unlockFeedback.value = VaultUnlockFeedback.BiometricIssue(VaultBiometricIssue.NOT_ENABLED)
            VaultLockResult.BiometricUnavailable ->
                unlockFeedback.value = VaultUnlockFeedback.BiometricIssue(VaultBiometricIssue.UNAVAILABLE)
            VaultLockResult.BiometricCanceled ->
                unlockFeedback.value = VaultUnlockFeedback.BiometricIssue(VaultBiometricIssue.CANCELED)
            VaultLockResult.BiometricFailed,
            VaultLockResult.Success,
            VaultLockResult.PinAlreadyConfigured,
            VaultLockResult.PinNotConfigured,
            VaultLockResult.VaultUnlockedRequired,
            VaultLockResult.NotInitialized,
            -> unlockFeedback.value = VaultUnlockFeedback.BiometricIssue(VaultBiometricIssue.FAILED)
        }
        // Refresh the lock UI (failed attempts, lockout window) even without a state change.
        val state = lockSession.state.value
        if (state != lastLockState) {
            applyLockState(state)
        } else {
            lockUi.value = mapLockState(state)
            rebuildState()
        }
    }

    /**
     * Runs the one-time legacy -> auth-bound key rotation after a successful unlock.
     *
     * The migration re-encrypts every vault row, so it runs on [Dispatchers.IO] and never blocks
     * or fails the unlock itself: any non-cancellation failure is swallowed (the rotation is
     * resumable and retried on the next unlock). When the active alias actually switched, the
     * device-binding flag is refreshed so the UI stops offering the legacy fallback.
     */
    private fun rotateVaultKeyIfUnbound() {
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { keyHealth.rotateIfUnbound() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@launch
            }
            if (result != VaultKeyRotationResult.NotNeeded) {
                isDeviceBound.value = keyHealth.isDeviceAuthBound()
                rebuildState()
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Repository loading
    // ---------------------------------------------------------------------------------------

    private fun startDataCollection() {
        if (dataJob?.isActive == true) return
        contentPhase.value = VaultContentPhase.LOADING
        dataJob = viewModelScope.launch {
            coroutineScope {
                launch {
                    repository.entries
                        .catch { failure ->
                            if (failure is CancellationException) throw failure
                            handleLoadFailure(failure)
                        }
                        .collect { list ->
                            loadAuthRetried = false
                            allEntries.value = list
                            contentPhase.value =
                                if (list.isEmpty()) VaultContentPhase.EMPTY else VaultContentPhase.CONTENT
                            rebuildState()
                        }
                }
                launch {
                    repository.folders
                        .catch { failure ->
                            if (failure is CancellationException) throw failure
                            handleLoadFailure(failure)
                        }
                        .collect { list ->
                            folders.value = list
                            rebuildState()
                        }
                }
            }
        }
        rebuildState()
    }

    private suspend fun handleLoadFailure(failure: Throwable) {
        when {
            failure.isKeyAuthRequired() -> {
                if (!loadAuthRetried) {
                    loadAuthRetried = true
                    val reauth = lockSession.reauthenticate()
                    if (reauth is VaultLockResult.Unlocked || reauth == VaultLockResult.Success) {
                        dataJob?.cancel()
                        dataJob = null
                        startDataCollection()
                        return
                    }
                }
                postMessage(VaultMessage.Failure(VaultError.AUTH_REQUIRED))
                onLoadFailed()
            }
            failure.isKeyInvalidated() -> {
                keyInvalidated.value = true
                postMessage(VaultMessage.Failure(VaultError.KEY_INVALIDATED))
                onLoadFailed()
            }
            else -> onLoadFailed()
        }
    }

    private fun onLoadFailed() {
        contentPhase.value = VaultContentPhase.ERROR
        rebuildState()
    }

    fun dismissKeyInvalidatedDialog() {
        keyInvalidated.value = false
        rebuildState()
    }

    /**
     * Executes an explicit, user-confirmed reset after permanent key invalidation. Never called
     * automatically. Clears unreadable vault rows and the invalidated Keystore alias, then reloads.
     */
    fun confirmResetInvalidatedVault() {
        viewModelScope.launch {
            try {
                keyHealth.resetInvalidatedVault()
                keyInvalidated.value = false
                isDeviceBound.value = keyHealth.isDeviceAuthBound()
                loadAuthRetried = false
                if (isAccessible(lockUi.value)) {
                    retryLoad()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                postMessage(VaultMessage.Failure(VaultError.CRYPTO_UNAVAILABLE))
            }
            rebuildState()
        }
    }

    private fun stopDataCollectionAndClearSecrets() {
        dataJob?.cancel()
        dataJob = null
        allEntries.value = emptyList()
        folders.value = emptyList()
        contentPhase.value = VaultContentPhase.LOADING
        editor.value = null
        pendingDelete.value = null
        selectedIds.value = emptySet()
        selectionMode.value = false
        visibleIds = emptySet()
    }

    /** Retries reading the vault after a repository failure. */
    fun retryLoad() {
        if (!isAccessible(lockUi.value)) return
        dataJob?.cancel()
        dataJob = null
        startDataCollection()
    }

    // ---------------------------------------------------------------------------------------
    // List, search and filters
    // ---------------------------------------------------------------------------------------

    fun onSearchTextChanged(text: String) {
        searchText.value = text
        rebuildState()
    }

    fun onFolderFilterSelected(filter: VaultFolderFilter) {
        folderFilter.value = filter
        rebuildState()
    }

    fun onSortOrderSelected(order: VaultSortOrder) {
        sortOrder.value = order
        rebuildState()
    }

    fun clearFilters() {
        searchText.value = ""
        folderFilter.value = VaultFolderFilter.All
        rebuildState()
    }

    // ---------------------------------------------------------------------------------------
    // Selection and deletion
    // ---------------------------------------------------------------------------------------

    fun enterSelectionMode(entryId: String) {
        if (!canEditEntries()) return
        if (allEntries.value.none { it.id == entryId }) return
        selectionMode.value = true
        selectedIds.value = selectedIds.value + entryId
        rebuildState()
    }

    fun toggleSelection(entryId: String) {
        if (!canEditEntries()) return
        val current = selectedIds.value
        selectedIds.value = if (entryId in current) current - entryId else current + entryId
        if (selectedIds.value.isNotEmpty()) selectionMode.value = true
        rebuildState()
    }

    fun selectAllVisible() {
        if (!canEditEntries()) return
        selectedIds.value = selectedIds.value + visibleIds
        if (selectedIds.value.isNotEmpty()) selectionMode.value = true
        rebuildState()
    }

    fun exitSelectionMode() {
        selectedIds.value = emptySet()
        selectionMode.value = false
        rebuildState()
    }

    fun requestDeleteEntry(entryId: String) {
        if (!canEditEntries()) return
        val entry = allEntries.value.firstOrNull { it.id == entryId }
        if (entry == null) {
            postMessage(VaultMessage.Failure(VaultError.ENTRY_NOT_FOUND))
            return
        }
        pendingDelete.value = VaultPendingDelete(
            entryIds = setOf(entryId),
            label = entry.title.ifBlank { entry.site },
            isBulk = false,
        )
        rebuildState()
    }

    fun requestBulkDelete() {
        if (!canEditEntries()) return
        val ids = selectedIds.value
        if (ids.isEmpty()) return
        pendingDelete.value = VaultPendingDelete(entryIds = ids.toSet(), label = "", isBulk = true)
        rebuildState()
    }

    fun dismissDelete() {
        pendingDelete.value = null
        rebuildState()
    }

    fun confirmDelete() {
        if (!canEditEntries()) return
        val request = pendingDelete.value ?: return
        pendingDelete.value = null
        viewModelScope.launch {
            try {
                if (request.isBulk) {
                    val result = repository.applyBulk(VaultBulkAction.Delete, request.entryIds)
                    selectedIds.value = selectedIds.value - result.succeededIds
                    if (selectedIds.value.isEmpty()) selectionMode.value = false
                    postMessage(
                        if (result.missingCount > 0 && result.succeededCount == 0) {
                            VaultMessage.Failure(VaultError.ENTRY_NOT_FOUND)
                        } else {
                            VaultMessage.Deleted(result.succeededCount)
                        },
                    )
                } else {
                    val id = request.entryIds.first()
                    val existed = repository.deleteEntry(id)
                    selectedIds.value = selectedIds.value - id
                    postMessage(
                        if (existed) {
                            VaultMessage.Deleted(1)
                        } else {
                            VaultMessage.Failure(VaultError.ENTRY_NOT_FOUND)
                        },
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                postMessage(VaultMessage.Failure(VaultError.DELETE_FAILED))
            }
            rebuildState()
        }
    }

    // ---------------------------------------------------------------------------------------
    // Entry editor
    // ---------------------------------------------------------------------------------------

    /** Opens the editor for a new entry, optionally prefilled with [site] (add another account). */
    fun openAddEditor(site: String = "") {
        if (!canEditEntries()) return
        editor.value = VaultEditorState(site = site.trim())
        rebuildState()
    }

    fun openEditEditor(entryId: String) {
        if (!canEditEntries()) return
        val entry = allEntries.value.firstOrNull { it.id == entryId }
        if (entry == null) {
            postMessage(VaultMessage.Failure(VaultError.ENTRY_NOT_FOUND))
            return
        }
        editor.value = VaultEditorState(
            entryId = entry.id,
            site = entry.site,
            title = entry.title,
            username = entry.username,
            password = entry.password,
            notes = entry.notes,
            folderId = entry.folderId,
            createdAtEpochMillis = entry.createdAtEpochMillis,
            lastUsedAtEpochMillis = entry.lastUsedAtEpochMillis,
            validation = validationFor(entry.password),
        )
        rebuildState()
    }

    fun closeEditor() {
        editor.value = null
        rebuildState()
    }

    fun onEditorSiteChanged(value: String) = updateEditor { it.copy(site = value, error = null) }

    fun onEditorTitleChanged(value: String) = updateEditor { it.copy(title = value) }

    fun onEditorUsernameChanged(value: String) = updateEditor { it.copy(username = value) }

    fun onEditorPasswordChanged(value: String) =
        updateEditor { it.copy(password = value, validation = validationFor(value)) }

    fun onEditorNotesChanged(value: String) = updateEditor { it.copy(notes = value) }

    fun onEditorFolderSelected(folderId: String?) = updateEditor { it.copy(folderId = folderId) }

    fun toggleEditorPasswordVisibility() =
        updateEditor { it.copy(passwordVisible = !it.passwordVisible) }

    private fun updateEditor(transform: (VaultEditorState) -> VaultEditorState) {
        val current = editor.value ?: return
        editor.value = transform(current)
        rebuildState()
    }

    private fun validationFor(password: String): PasswordValidationResult? =
        if (password.isEmpty()) null else PasswordStrength.validate(password)

    fun saveEditor() {
        if (!canEditEntries()) return
        val draft = editor.value ?: return
        if (draft.isSaving) return
        val site = draft.site.trim()
        if (site.isEmpty()) {
            editor.value = draft.copy(error = VaultEditorError.SITE_REQUIRED)
            rebuildState()
            return
        }
        val now = clock()
        val title = draft.title.trim().ifBlank { matcher.host(site) ?: site }
        val entry = VaultEntry(
            id = draft.entryId ?: idGenerator(),
            site = site,
            title = title,
            username = draft.username.trim(),
            password = draft.password,
            notes = draft.notes,
            folderId = draft.folderId,
            createdAtEpochMillis = if (draft.isNew) now else draft.createdAtEpochMillis,
            updatedAtEpochMillis = now,
            lastUsedAtEpochMillis = draft.lastUsedAtEpochMillis,
        )
        editor.value = draft.copy(isSaving = true, error = null)
        rebuildState()
        viewModelScope.launch {
            try {
                runWithAuthRetryOnce { repository.upsertEntry(entry) }
                editor.value = null
                postMessage(VaultMessage.EntrySaved(title))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val editorError = when {
                    failure.isKeyAuthRequired() -> VaultEditorError.AUTH_REQUIRED
                    failure.isKeyInvalidated() -> {
                        keyInvalidated.value = true
                        VaultEditorError.KEY_INVALIDATED
                    }
                    else -> VaultEditorError.SAVE_FAILED
                }
                editor.value = editor.value?.copy(isSaving = false, error = editorError)
            }
            rebuildState()
        }
    }

    // ---------------------------------------------------------------------------------------
    // Password generator
    // ---------------------------------------------------------------------------------------

    fun openGenerator() {
        val current = editor.value ?: return
        editor.value = current.copy(generator = buildGeneratorState(VaultGeneratorSettings()))
        rebuildState()
    }

    fun closeGenerator() = updateEditor { it.copy(generator = null) }

    fun onGeneratorLengthChanged(length: Int) = updateGenerator { settings ->
        settings.copy(
            length = length.coerceIn(VaultGeneratorSettings.MIN_LENGTH, VaultGeneratorSettings.MAX_LENGTH),
        )
    }

    fun onGeneratorLowercaseToggled(enabled: Boolean) = updateGenerator { it.copy(includeLowercase = enabled) }

    fun onGeneratorUppercaseToggled(enabled: Boolean) = updateGenerator { it.copy(includeUppercase = enabled) }

    fun onGeneratorDigitsToggled(enabled: Boolean) = updateGenerator { it.copy(includeDigits = enabled) }

    fun onGeneratorSymbolsToggled(enabled: Boolean) = updateGenerator { it.copy(includeSymbols = enabled) }

    fun onGeneratorExcludeAmbiguousToggled(enabled: Boolean) =
        updateGenerator { it.copy(excludeAmbiguous = enabled) }

    fun regenerateGeneratedPassword() = updateGenerator { it }

    fun toggleGeneratorReveal() {
        updateEditor { current ->
            val generator = current.generator ?: return@updateEditor current
            current.copy(generator = generator.copy(revealed = !generator.revealed))
        }
    }

    fun applyGeneratedPassword() {
        updateEditor { current ->
            val generated = current.generator?.generated ?: return@updateEditor current
            current.copy(
                password = generated,
                validation = validationFor(generated),
                passwordVisible = false,
                generator = null,
            )
        }
    }

    private fun updateGenerator(transform: (VaultGeneratorSettings) -> VaultGeneratorSettings) {
        updateEditor { current ->
            val generator = current.generator ?: return@updateEditor current
            val settings = transform(generator.settings)
            current.copy(generator = buildGeneratorState(settings, revealed = false))
        }
    }

    private fun buildGeneratorState(
        settings: VaultGeneratorSettings,
        revealed: Boolean = false,
    ): VaultGeneratorState {
        val selectedClasses = listOf(
            settings.includeLowercase,
            settings.includeUppercase,
            settings.includeDigits,
            settings.includeSymbols,
        ).count { it }
        if (selectedClasses == 0) {
            return VaultGeneratorState(
                settings = settings,
                generated = null,
                revealed = revealed,
                error = VaultGeneratorError.NO_CHARACTER_CLASS,
            )
        }
        val length = maxOf(settings.length, selectedClasses)
            .coerceIn(VaultGeneratorSettings.MIN_LENGTH, VaultGeneratorSettings.MAX_LENGTH)
        return try {
            val config = PasswordGeneratorConfig(
                length = length,
                includeLowercase = settings.includeLowercase,
                includeUppercase = settings.includeUppercase,
                includeDigits = settings.includeDigits,
                includeSymbols = settings.includeSymbols,
                excludeAmbiguous = settings.excludeAmbiguous,
            )
            val generated = PasswordGenerator.generate(config, randomSource)
            VaultGeneratorState(
                settings = settings.copy(length = length),
                generated = generated.value,
                entropyBits = generated.entropyBits,
                strength = PasswordStrength.validate(generated.value).strength,
                revealed = revealed,
                error = null,
            )
        } catch (invalid: IllegalArgumentException) {
            VaultGeneratorState(
                settings = settings,
                generated = null,
                revealed = revealed,
                error = VaultGeneratorError.INVALID_SETTINGS,
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // CSV / encrypted backup transfer (W13-04 / W13-05 codecs)
    // ---------------------------------------------------------------------------------------

    fun exportCsv(format: VaultCsvFormat = VaultCsvFormat.BITWARDEN) {
        if (!canEditEntries()) return
        runTransfer {
            val snapshot = repository.snapshot()
            when (val outcome = transferPort.exportCsv(snapshot, format)) {
                is VaultTransferOutcome.Success -> {
                    val result = outcome.value
                    val fileName = "hyperdm-vault-${format.name.lowercase()}.csv"
                    postMessage(VaultMessage.ExportReady(VaultTransferKind.CSV, result.entryCount))
                    _events.tryEmit(VaultTransferEvent.SaveCsv(fileName = fileName, csv = result.csv))
                }
                is VaultTransferOutcome.Failure -> postMessage(VaultMessage.Failure(outcome.error))
            }
        }
    }

    /** Exports an encrypted backup protected by [password] (W13-05); blank passwords are rejected. */
    fun exportBackup(password: String) {
        if (!canEditEntries()) return
        if (password.isEmpty()) {
            postMessage(VaultMessage.Failure(VaultError.PASSWORD_REQUIRED))
            return
        }
        runTransfer {
            val snapshot = repository.snapshot()
            when (val outcome = transferPort.exportBackup(snapshot, password)) {
                is VaultTransferOutcome.Success -> {
                    postMessage(VaultMessage.ExportReady(VaultTransferKind.ENCRYPTED_BACKUP, snapshot.entries.size))
                    _events.tryEmit(
                        VaultTransferEvent.SaveBackup(
                            fileName = "hyperdm-vault-backup.hvault",
                            bytes = outcome.value,
                        ),
                    )
                }
                is VaultTransferOutcome.Failure -> postMessage(VaultMessage.Failure(outcome.error))
            }
        }
    }

    /** Parses [csvText] with W13-04 and upserts every imported folder and entry. */
    fun importCsv(csvText: String) {
        if (!canEditEntries()) return
        runTransfer {
            when (val outcome = transferPort.importCsv(csvText)) {
                is VaultTransferOutcome.Success -> persistImported(
                    folders = outcome.value.folders,
                    entries = outcome.value.entries,
                    skippedCount = outcome.value.skipped.size,
                )
                is VaultTransferOutcome.Failure -> postMessage(VaultMessage.Failure(outcome.error))
            }
        }
    }

    /** Decrypts [bytes] with W13-05 and upserts every folder and entry in the backup. */
    fun importBackup(bytes: ByteArray, password: String) {
        if (!canEditEntries()) return
        if (password.isEmpty()) {
            postMessage(VaultMessage.Failure(VaultError.PASSWORD_REQUIRED))
            return
        }
        runTransfer {
            when (val outcome = transferPort.importBackup(bytes, password)) {
                is VaultTransferOutcome.Success -> persistImported(
                    folders = outcome.value.folders,
                    entries = outcome.value.entries,
                    skippedCount = 0,
                )
                is VaultTransferOutcome.Failure -> postMessage(VaultMessage.Failure(outcome.error))
            }
        }
    }

    private suspend fun persistImported(
        folders: List<VaultFolder>,
        entries: List<VaultEntry>,
        skippedCount: Int,
    ) {
        try {
            runWithAuthRetryOnce {
                folders.forEach { folder -> repository.upsertFolder(folder) }
                entries.forEach { entry -> repository.upsertEntry(entry) }
            }
            postMessage(VaultMessage.Imported(entries.size, skippedCount))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            postMessage(VaultMessage.Failure(mapTransferError(failure, VaultError.IMPORT_FAILED)))
        }
    }

    private fun runTransfer(block: suspend () -> Unit) {
        if (transferBusy.value) return
        transferBusy.value = true
        rebuildState()
        viewModelScope.launch {
            try {
                runWithAuthRetryOnce(block)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                postMessage(VaultMessage.Failure(mapTransferError(failure, VaultError.TRANSFER_FAILED)))
            } finally {
                transferBusy.value = false
                rebuildState()
            }
        }
    }

    private suspend fun <T> runWithAuthRetryOnce(block: suspend () -> T): T {
        var retried = false
        while (true) {
            try {
                return block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                if (failure.isKeyAuthRequired() && !retried) {
                    retried = true
                    val reauth = lockSession.reauthenticate()
                    if (reauth is VaultLockResult.Unlocked || reauth == VaultLockResult.Success) {
                        continue
                    }
                }
                if (failure.isKeyInvalidated()) {
                    keyInvalidated.value = true
                }
                throw failure
            }
        }
    }

    private fun mapTransferError(failure: Throwable, fallback: VaultError): VaultError = when {
        failure.isKeyAuthRequired() -> VaultError.AUTH_REQUIRED
        failure.isKeyInvalidated() -> {
            keyInvalidated.value = true
            VaultError.KEY_INVALIDATED
        }
        else -> fallback
    }

    private fun Throwable.isKeyAuthRequired(): Boolean =
        this is SecretKeyAuthRequiredException ||
            (this is VaultCryptoException && reason == VaultCryptoFailureReason.AUTH_REQUIRED)

    private fun Throwable.isKeyInvalidated(): Boolean =
        this is SecretKeyInvalidatedException ||
            (this is VaultCryptoException && reason == VaultCryptoFailureReason.KEY_INVALIDATED)

    // Screen-level SAF failures (file picker read/write) reported back as non-secret messages.
    fun onTransferReadFailed() {
        postMessage(VaultMessage.Failure(VaultError.IMPORT_FAILED))
    }

    fun onTransferWriteFailed() {
        postMessage(VaultMessage.Failure(VaultError.EXPORT_FAILED))
    }

    // ---------------------------------------------------------------------------------------
    // Messages
    // ---------------------------------------------------------------------------------------

    fun dismissMessage() {
        message.value = null
        rebuildState()
    }

    private fun postMessage(newMessage: VaultMessage) {
        messageSeq += 1
        message.value = newMessage
        rebuildState()
    }

    // ---------------------------------------------------------------------------------------
    // State derivation
    // ---------------------------------------------------------------------------------------

    private fun canEditEntries(): Boolean = isAccessible(lockUi.value)

    private fun rebuildState() {
        val lock = lockUi.value
        if (lock is VaultLockUiState.Locked &&
            !lock.isLockedOut &&
            unlockFeedback.value is VaultUnlockFeedback.LockedOut
        ) {
            // The lockout window elapsed; drop the stale lockout notice.
            unlockFeedback.value = null
        }
        val accessible = isAccessible(lock)
        val entries = if (accessible) allEntries.value else emptyList()
        val folderList = if (accessible) folders.value else emptyList()
        val query = VaultSearchQuery(
            text = searchText.value,
            folder = folderFilter.value,
            sortOrder = sortOrder.value,
        )
        val filtered = if (accessible) VaultSearch.filter(entries, query, matcher).entries else emptyList()
        val groups = if (filtered.isEmpty()) {
            emptyList()
        } else {
            VaultSearch.groupBySite(filtered, matcher).map { (siteKey, groupEntries) ->
                VaultSiteGroup(siteKey = siteKey, entries = groupEntries)
            }
        }
        visibleIds = filtered.mapTo(LinkedHashSet()) { it.id }
        val knownIds = entries.mapTo(HashSet()) { it.id }
        val selection = selectedIds.value.filterTo(LinkedHashSet()) { it in knownIds }
        if (selection != selectedIds.value) {
            selectedIds.value = selection
        }
        if (selection.isEmpty() && selectionMode.value) {
            selectionMode.value = false
        }
        val editorSnapshot = if (accessible) editor.value else null
        _uiState.value = VaultUiState(
            lock = lock,
            contentPhase = if (accessible) contentPhase.value else VaultContentPhase.LOADING,
            searchText = searchText.value,
            folderFilter = folderFilter.value,
            sortOrder = sortOrder.value,
            totalEntryCount = entries.size,
            visibleEntries = filtered,
            siteGroups = groups,
            folders = folderList,
            selectionMode = selectionMode.value,
            selectedIds = selection,
            editor = editorSnapshot,
            pendingDelete = pendingDelete.value,
            unlockFeedback = unlockFeedback.value,
            message = message.value,
            messageId = messageSeq,
            transferBusy = transferBusy.value,
            isDeviceBound = isDeviceBound.value,
            keyInvalidated = keyInvalidated.value,
        )
    }

    companion object {
        /**
         * Factory for `viewModel(factory = VaultViewModel.factory(...))` in the NavHost route.
         * Wiring snippet in `_handoff/W13-06-report.md`.
         */
        fun factory(
            repository: PasswordVaultRepository,
            lockSession: VaultLockSession,
            transferPort: VaultTransferPort,
            clock: () -> Long = System::currentTimeMillis,
            idGenerator: () -> String = { UUID.randomUUID().toString() },
            keyHealth: VaultKeyHealthPort = object : VaultKeyHealthPort {},
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                VaultViewModel(
                    repository = repository,
                    lockSession = lockSession,
                    transferPort = transferPort,
                    clock = clock,
                    idGenerator = idGenerator,
                    keyHealth = keyHealth,
                )
            }
        }
    }
}
