package com.hyperdm.app.features.vault

import com.google.common.truth.Truth.assertThat
import com.hyperdm.core.vault.PasswordGenerator
import com.hyperdm.core.vault.PasswordGeneratorConfig
import com.hyperdm.core.vault.PasswordStrength
import com.hyperdm.core.vault.PasswordStrengthLevel
import com.hyperdm.core.vault.PasswordVaultRepository
import com.hyperdm.core.vault.VaultBulkAction
import com.hyperdm.core.vault.VaultBulkResult
import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.core.vault.VaultFolder
import com.hyperdm.core.vault.VaultFolderFilter
import com.hyperdm.core.vault.VaultRandomSource
import com.hyperdm.core.vault.VaultSnapshot
import com.hyperdm.core.vault.VaultSortOrder
import com.hyperdm.storage.vault.VaultCsvExportResult
import com.hyperdm.storage.vault.VaultCsvFormat
import com.hyperdm.storage.vault.VaultCsvImportResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VaultViewModelTest {

    // ---------------------------------------------------------------------------------------
    // Fakes
    // ---------------------------------------------------------------------------------------

    private class FakeVaultRepository(
        entries: List<VaultEntry> = emptyList(),
        folders: List<VaultFolder> = emptyList(),
    ) : PasswordVaultRepository {
        val entriesFlow = MutableStateFlow(entries)
        val foldersFlow = MutableStateFlow(folders)
        var entriesFailure: Throwable? = null
        var foldersFailure: Throwable? = null
        var upsertFailure: Throwable? = null
        var deleteFailure: Throwable? = null
        var bulkFailure: Throwable? = null
        var snapshotFailure: Throwable? = null
        var entriesCollections = 0
        var foldersCollections = 0
        var snapshotCalls = 0
        val upserted = mutableListOf<VaultEntry>()
        val deletedIds = mutableListOf<String>()
        val bulkCalls = mutableListOf<Pair<VaultBulkAction, Set<String>>>()

        override val entries: Flow<List<VaultEntry>>
            get() = flow {
                entriesCollections += 1
                entriesFailure?.let { throw it }
                emitAll(entriesFlow)
            }

        override val folders: Flow<List<VaultFolder>>
            get() = flow {
                foldersCollections += 1
                foldersFailure?.let { throw it }
                emitAll(foldersFlow)
            }

        override suspend fun snapshot(): VaultSnapshot {
            snapshotCalls += 1
            snapshotFailure?.let { throw it }
            return VaultSnapshot(entriesFlow.value, foldersFlow.value)
        }

        override suspend fun entry(entryId: String): VaultEntry? =
            entriesFlow.value.firstOrNull { it.id == entryId }

        override suspend fun upsertEntry(entry: VaultEntry): VaultEntry {
            upsertFailure?.let { throw it }
            upserted += entry
            val current = entriesFlow.value.toMutableList()
            val index = current.indexOfFirst { it.id == entry.id }
            if (index >= 0) current[index] = entry else current += entry
            entriesFlow.value = current
            return entry
        }

        override suspend fun deleteEntry(entryId: String): Boolean {
            deleteFailure?.let { throw it }
            deletedIds += entryId
            val current = entriesFlow.value
            val next = current.filterNot { it.id == entryId }
            if (next.size == current.size) return false
            entriesFlow.value = next
            return true
        }

        override suspend fun markEntryUsed(entryId: String, usedAtEpochMillis: Long): Boolean {
            val current = entriesFlow.value.toMutableList()
            val index = current.indexOfFirst { it.id == entryId }
            if (index < 0) return false
            current[index] = current[index].copy(lastUsedAtEpochMillis = usedAtEpochMillis)
            entriesFlow.value = current
            return true
        }

        override suspend fun folder(folderId: String): VaultFolder? =
            foldersFlow.value.firstOrNull { it.id == folderId }

        override suspend fun upsertFolder(folder: VaultFolder): VaultFolder {
            val current = foldersFlow.value.toMutableList()
            val index = current.indexOfFirst { it.id == folder.id }
            if (index >= 0) current[index] = folder else current += folder
            foldersFlow.value = current
            return folder
        }

        override suspend fun deleteFolder(folderId: String): Boolean {
            val current = foldersFlow.value
            val next = current.filterNot { it.id == folderId }
            if (next.size == current.size) return false
            foldersFlow.value = next
            return true
        }

        override suspend fun applyBulk(
            action: VaultBulkAction,
            entryIds: Collection<String>,
        ): VaultBulkResult {
            bulkFailure?.let { throw it }
            val requested = entryIds.toSet()
            bulkCalls += action to requested
            val known = entriesFlow.value.associateBy { it.id }
            val succeeded = requested.filterTo(LinkedHashSet()) { it in known }
            val missing = requested - succeeded
            when (action) {
                VaultBulkAction.Delete -> {
                    entriesFlow.value = entriesFlow.value.filterNot { it.id in succeeded }
                }
                is VaultBulkAction.MoveToFolder -> {
                    entriesFlow.value = entriesFlow.value.map { entry ->
                        if (entry.id in succeeded) entry.copy(folderId = action.folderId) else entry
                    }
                }
            }
            return VaultBulkResult(action = action, succeededIds = succeeded, missingIds = missing)
        }
    }

    private class FakeLockSession(
        initial: VaultLockState,
        private val clock: () -> Long = { 1_000L },
    ) : VaultLockSession {
        val flow = MutableStateFlow(initial)
        override val state: StateFlow<VaultLockState> get() = flow

        var biometricAvailable = false
        var nextPinResult: VaultLockResult? = null
        var nextBiometricResult: VaultLockResult? = null
        var biometricFailure: Exception? = null
        var pinCalls = 0
        var biometricCalls = 0
        var lockNowCalls = 0
        var refreshCalls = 0
        var timerTicks = 0
        val requestedPins = mutableListOf<String>()

        private fun lockedState(
            failedAttempts: Int = 0,
            lockoutUntil: Long? = null,
            pinEnabled: Boolean = true,
            biometricEnabled: Boolean = biometricAvailable,
        ): VaultLockState.Locked = VaultLockState.Locked(
            pinEnabled = pinEnabled,
            biometricEnabled = biometricEnabled,
            failedAttempts = failedAttempts,
            lockoutUntilEpochMillis = lockoutUntil,
            autoLockTimeoutMillis = 60_000L,
        )

        override fun isBiometricAvailable(): Boolean = biometricAvailable

        override fun refresh() {
            refreshCalls += 1
        }

        override fun onTimerTick() {
            timerTicks += 1
            val current = flow.value
            if (current is VaultLockState.Locked) {
                val until = current.lockoutUntilEpochMillis
                if (until != null && clock() >= until) {
                    flow.value = current.copy(failedAttempts = 0, lockoutUntilEpochMillis = null)
                }
            }
            refresh()
        }

        override fun lockNow() {
            lockNowCalls += 1
            val current = flow.value
            if (current !is VaultLockState.Uninitialized) {
                flow.value = lockedState()
            }
        }

        override fun unlockWithPin(pin: String): VaultLockResult {
            pinCalls += 1
            requestedPins += pin
            val result = nextPinResult ?: VaultLockResult.Unlocked(
                VaultUnlockMethod.PIN,
                clock(),
            )
            when (result) {
                is VaultLockResult.Unlocked -> {
                    flow.value = VaultLockState.Unlocked(
                        method = result.method,
                        unlockedAtEpochMillis = result.unlockedAtEpochMillis,
                        pinEnabled = true,
                        biometricEnabled = biometricAvailable,
                        autoLockTimeoutMillis = 60_000L,
                        backgroundedAtEpochMillis = null,
                    )
                }
                is VaultLockResult.IncorrectPin -> {
                    flow.value = lockedState(failedAttempts = 5 - result.remainingAttempts)
                }
                is VaultLockResult.LockedOut -> {
                    flow.value = lockedState(failedAttempts = 5, lockoutUntil = result.untilEpochMillis)
                }
                else -> Unit
            }
            return result
        }

        override suspend fun unlockWithBiometric(): VaultLockResult {
            biometricCalls += 1
            biometricFailure?.let { throw it }
            val result = nextBiometricResult ?: VaultLockResult.Unlocked(
                VaultUnlockMethod.BIOMETRIC,
                clock(),
            )
            if (result is VaultLockResult.Unlocked) {
                flow.value = VaultLockState.Unlocked(
                    method = result.method,
                    unlockedAtEpochMillis = result.unlockedAtEpochMillis,
                    pinEnabled = true,
                    biometricEnabled = true,
                    autoLockTimeoutMillis = 60_000L,
                    backgroundedAtEpochMillis = null,
                )
            }
            return result
        }
    }

    private class FakeTransferPort : VaultTransferPort {
        var exportCsvOutcome: VaultTransferOutcome<VaultCsvExportResult> =
            VaultTransferOutcome.Success(VaultCsvExportResult(csv = "csv", entryCount = 0))
        var importCsvOutcome: VaultTransferOutcome<VaultCsvImportResult> =
            VaultTransferOutcome.Success(
                VaultCsvImportResult(
                    entries = emptyList(),
                    folders = emptyList(),
                    format = VaultCsvFormat.BITWARDEN,
                    warnings = emptyList(),
                    skipped = emptyList(),
                    totalRows = 0,
                ),
            )
        var exportBackupOutcome: VaultTransferOutcome<ByteArray> =
            VaultTransferOutcome.Success(byteArrayOf(1, 2, 3))
        var importBackupOutcome: VaultTransferOutcome<VaultSnapshot> =
            VaultTransferOutcome.Success(VaultSnapshot())
        var exportCsvCalls = 0
        var importCsvCalls = 0
        var exportBackupCalls = 0
        var importBackupCalls = 0
        var lastCsvFormat: VaultCsvFormat? = null
        var lastExportSnapshot: VaultSnapshot? = null
        var lastBackupPassword: String? = null
        var lastImportBytes: ByteArray? = null
        var lastImportPassword: String? = null

        override fun exportCsv(
            snapshot: VaultSnapshot,
            format: VaultCsvFormat,
        ): VaultTransferOutcome<VaultCsvExportResult> {
            exportCsvCalls += 1
            lastExportSnapshot = snapshot
            lastCsvFormat = format
            return exportCsvOutcome
        }

        override fun importCsv(csvText: String): VaultTransferOutcome<VaultCsvImportResult> {
            importCsvCalls += 1
            return importCsvOutcome
        }

        override fun exportBackup(
            snapshot: VaultSnapshot,
            password: String,
        ): VaultTransferOutcome<ByteArray> {
            exportBackupCalls += 1
            lastExportSnapshot = snapshot
            lastBackupPassword = password
            return exportBackupOutcome
        }

        override fun importBackup(
            bytes: ByteArray,
            password: String,
        ): VaultTransferOutcome<VaultSnapshot> {
            importBackupCalls += 1
            lastImportBytes = bytes
            lastImportPassword = password
            return importBackupOutcome
        }
    }

    private class InMemoryLockStore(var config: VaultLockConfig? = null) : VaultLockStore {
        override fun load(): VaultLockConfig? = config
        override fun save(config: VaultLockConfig) {
            this.config = config
        }
        override fun clear() {
            config = null
        }
    }

    /** Explicit key-health fake: the ViewModel no longer defaults to a no-op port. */
    private class FakeKeyHealthPort(
        private val deviceBound: Boolean = true,
    ) : VaultKeyHealthPort {
        var resetCalls = 0
        override fun isDeviceAuthBound(): Boolean = deviceBound
        override suspend fun resetInvalidatedVault() {
            resetCalls++
        }
    }

    /** Deterministic random source so generated passwords are repeatable in assertions. */
    private class SequenceRandomSource(private val values: IntArray) : VaultRandomSource {
        private var index = 0
        override fun nextInt(bound: Int): Int {
            val value = values[index % values.size]
            index += 1
            return ((value % bound) + bound) % bound
        }
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    private fun entry(
        id: String,
        site: String,
        title: String = site,
        username: String = "user-$id",
        password: String = "secret-$id",
        notes: String = "",
        folderId: String? = null,
        createdAt: Long = 100L,
        updatedAt: Long = 100L,
        lastUsedAt: Long? = null,
    ): VaultEntry = VaultEntry(
        id = id,
        site = site,
        title = title,
        username = username,
        password = password,
        notes = notes,
        folderId = folderId,
        createdAtEpochMillis = createdAt,
        updatedAtEpochMillis = updatedAt,
        lastUsedAtEpochMillis = lastUsedAt,
    )

    private fun folder(id: String, name: String = "Folder $id"): VaultFolder =
        VaultFolder(id = id, name = name)

    private var now = 5_000L

    private fun TestScope.newViewModel(
        repository: FakeVaultRepository,
        session: VaultLockSession = FakeLockSession(VaultLockState.Uninitialized),
        transfer: VaultTransferPort = FakeTransferPort(),
        clock: () -> Long = { now },
        randomSource: VaultRandomSource = SequenceRandomSource(intArrayOf(0, 1, 2, 3, 4, 5, 6, 7)),
        ids: List<String> = listOf("new-1", "new-2", "new-3"),
    ): VaultViewModel {
        val iterator = ids.iterator()
        return VaultViewModel(
            repository = repository,
            lockSession = session,
            transferPort = transfer,
            randomSource = randomSource,
            clock = clock,
            idGenerator = { if (iterator.hasNext()) iterator.next() else "extra-id" },
            keyHealth = FakeKeyHealthPort(),
        )
    }

    private suspend fun TestScope.withMain(block: suspend TestScope.() -> Unit) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            block()
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun lockedSession(
        clock: () -> Long = { now },
        biometricAvailable: Boolean = false,
    ): FakeLockSession = FakeLockSession(
        initial = VaultLockState.Locked(
            pinEnabled = true,
            biometricEnabled = biometricAvailable,
            failedAttempts = 0,
            lockoutUntilEpochMillis = null,
            autoLockTimeoutMillis = 60_000L,
        ),
        clock = clock,
    ).also { it.biometricAvailable = biometricAvailable }

    // ---------------------------------------------------------------------------------------
    // Load states
    // ---------------------------------------------------------------------------------------

    @Test
    fun `unlocked vault with no entries shows the empty state`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            val vm = newViewModel(repository)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertThat(state.lock).isInstanceOf(VaultLockUiState.Open::class.java)
            assertThat(state.canAccessEntries).isTrue()
            assertThat(state.contentPhase).isEqualTo(VaultContentPhase.EMPTY)
            assertThat(state.totalEntryCount).isEqualTo(0)
            assertThat(state.visibleEntries).isEmpty()
            assertThat(state.isFilteredEmpty).isFalse()
            assertThat(state.folders).isEmpty()
        }
    }

    @Test
    fun `unlocked vault with entries shows content grouped by site with multi-account`() = runTest {
        withMain {
            val repository = FakeVaultRepository(
                entries = listOf(
                    entry("g1", "https://google.com", title = "Personal"),
                    entry("g2", "google.com", title = "Work"),
                    entry("h1", "github.com", title = "GitHub"),
                ),
                folders = listOf(folder("f1", "Work")),
            )
            val vm = newViewModel(repository)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertThat(state.contentPhase).isEqualTo(VaultContentPhase.CONTENT)
            assertThat(state.totalEntryCount).isEqualTo(3)
            assertThat(state.visibleEntries.map { it.id }).containsExactly("h1", "g1", "g2")
            assertThat(state.folders.map { it.id }).containsExactly("f1")
            val groups = state.siteGroups.associateBy { it.siteKey }
            assertThat(groups.keys).containsExactly("google.com", "github.com")
            assertThat(groups.getValue("google.com").isMultiAccount).isTrue()
            assertThat(groups.getValue("google.com").entries.map { it.id })
                .containsExactly("g1", "g2")
            assertThat(groups.getValue("github.com").isMultiAccount).isFalse()
        }
    }

    @Test
    fun `repository failure shows error state and retry reloads content`() = runTest {
        withMain {
            val repository = FakeVaultRepository(entries = listOf(entry("e1", "example.com")))
            repository.entriesFailure = IllegalStateException("disk failed")
            val vm = newViewModel(repository)
            advanceUntilIdle()
            assertThat(vm.uiState.value.contentPhase).isEqualTo(VaultContentPhase.ERROR)
            assertThat(vm.uiState.value.visibleEntries).isEmpty()

            repository.entriesFailure = null
            vm.retryLoad()
            advanceUntilIdle()
            assertThat(vm.uiState.value.contentPhase).isEqualTo(VaultContentPhase.CONTENT)
            assertThat(vm.uiState.value.visibleEntries.map { it.id }).containsExactly("e1")
        }
    }

    @Test
    fun `folders stream failure also reports error state`() = runTest {
        withMain {
            val repository = FakeVaultRepository(entries = listOf(entry("e1", "example.com")))
            repository.foldersFailure = IllegalStateException("folder table failed")
            val vm = newViewModel(repository)
            advanceUntilIdle()
            assertThat(vm.uiState.value.contentPhase).isEqualTo(VaultContentPhase.ERROR)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Search, folder filter, sorting
    // ---------------------------------------------------------------------------------------

    @Test
    fun `search filters by title site username and notes`() = runTest {
        withMain {
            val repository = FakeVaultRepository(
                entries = listOf(
                    entry("e1", "github.com", title = "GitHub", username = "octocat"),
                    entry("e2", "mail.google.com", title = "Gmail", notes = "recovery codes alpha"),
                    entry("e3", "example.org", title = "Example", username = "bob@example.org"),
                ),
            )
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.onSearchTextChanged("recovery")
            assertThat(vm.uiState.value.visibleEntries.map { it.id }).containsExactly("e2")
            assertThat(vm.uiState.value.hasActiveFilter).isTrue()
            assertThat(vm.uiState.value.searchText).isEqualTo("recovery")

            vm.onSearchTextChanged("OCTOCAT")
            assertThat(vm.uiState.value.visibleEntries.map { it.id }).containsExactly("e1")

            vm.onSearchTextChanged("mail.google")
            assertThat(vm.uiState.value.visibleEntries.map { it.id }).containsExactly("e2")

            vm.onSearchTextChanged("zzzz-no-match")
            assertThat(vm.uiState.value.visibleEntries).isEmpty()
            assertThat(vm.uiState.value.isFilteredEmpty).isTrue()
            assertThat(vm.uiState.value.totalEntryCount).isEqualTo(3)

            vm.clearFilters()
            assertThat(vm.uiState.value.visibleEntries).hasSize(3)
            assertThat(vm.uiState.value.hasActiveFilter).isFalse()
        }
    }

    @Test
    fun `folder filter and sort order narrow and order the list`() = runTest {
        withMain {
            val repository = FakeVaultRepository(
                entries = listOf(
                    entry("a", "alpha.com", title = "Bravo", folderId = "f1", updatedAt = 10L),
                    entry("b", "bravo.com", title = "Alpha", folderId = null, updatedAt = 30L),
                    entry("c", "charlie.com", title = "Charlie", folderId = "f1", updatedAt = 20L),
                ),
                folders = listOf(folder("f1")),
            )
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.onFolderFilterSelected(VaultFolderFilter.InFolder("f1"))
            assertThat(vm.uiState.value.visibleEntries.map { it.id }).containsExactly("a", "c")

            vm.onFolderFilterSelected(VaultFolderFilter.Unfiled)
            assertThat(vm.uiState.value.visibleEntries.map { it.id }).containsExactly("b")

            vm.clearFilters()
            vm.onSortOrderSelected(VaultSortOrder.RECENTLY_UPDATED)
            assertThat(vm.uiState.value.visibleEntries.map { it.id })
                .containsExactly("b", "c", "a")
                .inOrder()
            assertThat(vm.uiState.value.sortOrder).isEqualTo(VaultSortOrder.RECENTLY_UPDATED)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Entry CRUD
    // ---------------------------------------------------------------------------------------

    @Test
    fun `add entry validates, saves trimmed draft and closes editor`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            val vm = newViewModel(repository, clock = { 7_777L }, ids = listOf("id-new"))
            advanceUntilIdle()

            vm.openAddEditor(site = "  prefill.com ")
            var editor = vm.uiState.value.editor!!
            assertThat(editor.isNew).isTrue()
            assertThat(editor.site).isEqualTo("prefill.com")

            vm.onEditorSiteChanged("  https://example.com/path ")
            vm.onEditorTitleChanged("  Example  ")
            vm.onEditorUsernameChanged("  alice  ")
            vm.onEditorPasswordChanged("Str0ng!Passw0rd#2026")
            vm.onEditorNotesChanged("recovery codes: 1111 2222")
            vm.onEditorFolderSelected("f1")

            editor = vm.uiState.value.editor!!
            assertThat(editor.validation?.isValid).isTrue()
            assertThat(editor.validation?.strength).isNotEqualTo(PasswordStrengthLevel.VERY_WEAK)

            vm.saveEditor()
            advanceUntilIdle()

            val saved = repository.upserted.single()
            assertThat(saved.id).isEqualTo("id-new")
            assertThat(saved.site).isEqualTo("https://example.com/path")
            assertThat(saved.title).isEqualTo("Example")
            assertThat(saved.username).isEqualTo("alice")
            assertThat(saved.password).isEqualTo("Str0ng!Passw0rd#2026")
            assertThat(saved.notes).isEqualTo("recovery codes: 1111 2222")
            assertThat(saved.folderId).isEqualTo("f1")
            assertThat(saved.createdAtEpochMillis).isEqualTo(7_777L)
            assertThat(saved.updatedAtEpochMillis).isEqualTo(7_777L)
            assertThat(vm.uiState.value.editor).isNull()
            assertThat(vm.uiState.value.message).isEqualTo(VaultMessage.EntrySaved("Example"))
            assertThat(vm.uiState.value.messageId).isEqualTo(1L)
        }
    }

    @Test
    fun `blank site is rejected before saving`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.openAddEditor()
            vm.onEditorTitleChanged("No site")
            vm.saveEditor()
            advanceUntilIdle()

            assertThat(vm.uiState.value.editor?.error).isEqualTo(VaultEditorError.SITE_REQUIRED)
            assertThat(repository.upserted).isEmpty()
            assertThat(repository.entriesFlow.value).isEmpty()
        }
    }

    @Test
    fun `title defaults to matcher host when left blank`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            val vm = newViewModel(repository, ids = listOf("id-host"))
            advanceUntilIdle()

            vm.openAddEditor()
            vm.onEditorSiteChanged("https://accounts.google.com/signin")
            vm.onEditorPasswordChanged("secret")
            vm.saveEditor()
            advanceUntilIdle()

            assertThat(repository.upserted.single().title).isEqualTo("accounts.google.com")
        }
    }

    @Test
    fun `edit entry loads draft, toggles reveal, updates and preserves creation time`() = runTest {
        withMain {
            val existing = entry(
                id = "e1",
                site = "github.com",
                title = "GitHub",
                username = "octocat",
                password = "old-password",
                notes = "old note",
                createdAt = 123L,
                updatedAt = 123L,
                lastUsedAt = 321L,
            )
            val repository = FakeVaultRepository(entries = listOf(existing))
            val vm = newViewModel(repository, clock = { 9_999L })
            advanceUntilIdle()

            vm.openEditEditor("e1")
            var editor = vm.uiState.value.editor!!
            assertThat(editor.isNew).isFalse()
            assertThat(editor.username).isEqualTo("octocat")
            assertThat(editor.password).isEqualTo("old-password")
            assertThat(editor.notes).isEqualTo("old note")
            assertThat(editor.passwordVisible).isFalse()
            assertThat(editor.validation).isNotNull()

            vm.toggleEditorPasswordVisibility()
            assertThat(vm.uiState.value.editor?.passwordVisible).isTrue()
            vm.toggleEditorPasswordVisibility()
            assertThat(vm.uiState.value.editor?.passwordVisible).isFalse()

            vm.onEditorPasswordChanged("N3w!Passw0rd#2026")
            vm.onEditorNotesChanged("updated note")
            vm.onEditorTitleChanged("GitHub Work")
            editor = vm.uiState.value.editor!!
            assertThat(editor.validation?.strength).isNotEqualTo(PasswordStrengthLevel.VERY_WEAK)

            vm.saveEditor()
            advanceUntilIdle()

            val saved = repository.upserted.single()
            assertThat(saved.id).isEqualTo("e1")
            assertThat(saved.createdAtEpochMillis).isEqualTo(123L)
            assertThat(saved.updatedAtEpochMillis).isEqualTo(9_999L)
            assertThat(saved.lastUsedAtEpochMillis).isEqualTo(321L)
            assertThat(saved.password).isEqualTo("N3w!Passw0rd#2026")
            assertThat(saved.notes).isEqualTo("updated note")
            assertThat(saved.title).isEqualTo("GitHub Work")
            assertThat(repository.entriesFlow.value).hasSize(1)
            assertThat(vm.uiState.value.editor).isNull()
        }
    }

    @Test
    fun `editing another account on the same site adds a second entry`() = runTest {
        withMain {
            val repository = FakeVaultRepository(
                entries = listOf(entry("e1", "google.com", title = "Personal", username = "me@gmail.com")),
            )
            val vm = newViewModel(repository, ids = listOf("e2"))
            advanceUntilIdle()

            vm.openAddEditor(site = "google.com")
            vm.onEditorTitleChanged("Work")
            vm.onEditorUsernameChanged("me@work.com")
            vm.onEditorPasswordChanged("W0rk!Passw0rd#2026")
            vm.saveEditor()
            advanceUntilIdle()

            assertThat(repository.entriesFlow.value.map { it.id }).containsExactly("e1", "e2")
            val google = vm.uiState.value.siteGroups.single { it.siteKey == "google.com" }
            assertThat(google.isMultiAccount).isTrue()
            assertThat(google.entries.map { it.username }).containsExactly("me@gmail.com", "me@work.com")
        }
    }

    @Test
    fun `save failure keeps the editor open with a save error`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            repository.upsertFailure = IllegalStateException("constraint failed")
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.openAddEditor()
            vm.onEditorSiteChanged("example.com")
            vm.onEditorPasswordChanged("secret")
            vm.saveEditor()
            advanceUntilIdle()

            val editor = vm.uiState.value.editor!!
            assertThat(editor.error).isEqualTo(VaultEditorError.SAVE_FAILED)
            assertThat(editor.isSaving).isFalse()
            assertThat(repository.entriesFlow.value).isEmpty()
        }
    }

    @Test
    fun `open editor for unknown entry reports not found`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.openEditEditor("missing")
            assertThat(vm.uiState.value.editor).isNull()
            assertThat(vm.uiState.value.message).isEqualTo(VaultMessage.Failure(VaultError.ENTRY_NOT_FOUND))
        }
    }

    @Test
    fun `delete entry requires confirmation and reports missing entries`() = runTest {
        withMain {
            val repository = FakeVaultRepository(
                entries = listOf(entry("e1", "example.com", title = "Example")),
            )
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.requestDeleteEntry("e1")
            assertThat(vm.uiState.value.pendingDelete).isEqualTo(
                VaultPendingDelete(entryIds = setOf("e1"), label = "Example", isBulk = false),
            )
            vm.dismissDelete()
            assertThat(vm.uiState.value.pendingDelete).isNull()
            assertThat(repository.deletedIds).isEmpty()

            vm.requestDeleteEntry("e1")
            vm.confirmDelete()
            advanceUntilIdle()
            assertThat(repository.deletedIds).containsExactly("e1")
            assertThat(repository.entriesFlow.value).isEmpty()
            assertThat(vm.uiState.value.pendingDelete).isNull()
            assertThat(vm.uiState.value.message).isEqualTo(VaultMessage.Deleted(1))

            vm.requestDeleteEntry("gone")
            assertThat(vm.uiState.value.message).isEqualTo(VaultMessage.Failure(VaultError.ENTRY_NOT_FOUND))
        }
    }

    @Test
    fun `delete failure reports DELETE_FAILED and keeps the entry`() = runTest {
        withMain {
            val repository = FakeVaultRepository(entries = listOf(entry("e1", "example.com")))
            repository.deleteFailure = IllegalStateException("io")
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.requestDeleteEntry("e1")
            vm.confirmDelete()
            advanceUntilIdle()

            assertThat(vm.uiState.value.message).isEqualTo(VaultMessage.Failure(VaultError.DELETE_FAILED))
            assertThat(repository.entriesFlow.value).hasSize(1)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Selection and bulk delete
    // ---------------------------------------------------------------------------------------

    @Test
    fun `selection mode toggles entries, selects all visible and bulk deletes with confirm`() = runTest {
        withMain {
            val repository = FakeVaultRepository(
                entries = listOf(
                    entry("e1", "a.com", title = "Alpha"),
                    entry("e2", "b.com", title = "Bravo"),
                    entry("e3", "c.com", title = "Charlie"),
                ),
            )
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.enterSelectionMode("e1")
            assertThat(vm.uiState.value.selectionMode).isTrue()
            assertThat(vm.uiState.value.selectedIds).containsExactly("e1")
            assertThat(vm.uiState.value.selectedCount).isEqualTo(1)

            vm.toggleSelection("e2")
            assertThat(vm.uiState.value.selectedIds).containsExactly("e1", "e2")

            vm.toggleSelection("e1")
            assertThat(vm.uiState.value.selectedIds).containsExactly("e2")

            vm.selectAllVisible()
            assertThat(vm.uiState.value.selectedIds).containsExactly("e1", "e2", "e3")

            vm.toggleSelection("e3")
            vm.requestBulkDelete()
            val pending = vm.uiState.value.pendingDelete!!
            assertThat(pending.isBulk).isTrue()
            assertThat(pending.count).isEqualTo(2)
            assertThat(pending.entryIds).containsExactly("e1", "e2")
            assertThat(repository.bulkCalls).isEmpty()

            vm.confirmDelete()
            advanceUntilIdle()

            val (action, ids) = repository.bulkCalls.single()
            assertThat(action).isEqualTo(VaultBulkAction.Delete)
            assertThat(ids).containsExactly("e1", "e2")
            assertThat(repository.entriesFlow.value.map { it.id }).containsExactly("e3")
            assertThat(vm.uiState.value.selectionMode).isFalse()
            assertThat(vm.uiState.value.selectedIds).isEmpty()
            assertThat(vm.uiState.value.message).isEqualTo(VaultMessage.Deleted(2))
            assertThat(vm.uiState.value.pendingDelete).isNull()
        }
    }

    @Test
    fun `bulk delete where every id disappeared reports ENTRY_NOT_FOUND`() = runTest {
        withMain {
            val repository = FakeVaultRepository(
                entries = listOf(entry("e1", "a.com"), entry("e2", "b.com")),
            )
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.enterSelectionMode("e1")
            vm.toggleSelection("e2")
            vm.requestBulkDelete()
            // Entries vanish between request and confirmation (e.g. sync or another surface).
            repository.entriesFlow.value = emptyList()
            vm.confirmDelete()
            advanceUntilIdle()

            assertThat(repository.bulkCalls.single().first).isEqualTo(VaultBulkAction.Delete)
            assertThat(vm.uiState.value.message)
                .isEqualTo(VaultMessage.Failure(VaultError.ENTRY_NOT_FOUND))
            assertThat(vm.uiState.value.selectionMode).isFalse()
        }
    }

    @Test
    fun `bulk delete failure reports DELETE_FAILED`() = runTest {
        withMain {
            val repository = FakeVaultRepository(entries = listOf(entry("e1", "a.com")))
            repository.bulkFailure = IllegalStateException("db locked")
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.enterSelectionMode("e1")
            vm.requestBulkDelete()
            vm.confirmDelete()
            advanceUntilIdle()

            assertThat(vm.uiState.value.message).isEqualTo(VaultMessage.Failure(VaultError.DELETE_FAILED))
            assertThat(repository.entriesFlow.value).hasSize(1)
        }
    }

    @Test
    fun `exit selection mode clears selection and selected rows pruned after external deletion`() = runTest {
        withMain {
            val repository = FakeVaultRepository(
                entries = listOf(entry("e1", "a.com"), entry("e2", "b.com")),
            )
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.enterSelectionMode("e1")
            vm.toggleSelection("e2")
            vm.exitSelectionMode()
            assertThat(vm.uiState.value.selectionMode).isFalse()
            assertThat(vm.uiState.value.selectedIds).isEmpty()

            vm.enterSelectionMode("e1")
            vm.toggleSelection("e2")
            repository.entriesFlow.value = listOf(entry("e2", "b.com"))
            advanceUntilIdle()
            assertThat(vm.uiState.value.selectedIds).containsExactly("e2")
            assertThat(vm.uiState.value.selectionMode).isTrue()
        }
    }

    // ---------------------------------------------------------------------------------------
    // Password generator and strength
    // ---------------------------------------------------------------------------------------

    @Test
    fun `generator creates password with strength, respects settings and applies to draft`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            val random = SequenceRandomSource(intArrayOf(3, 1, 4, 1, 5, 9, 2, 6))
            val vm = newViewModel(repository, randomSource = random)
            advanceUntilIdle()

            vm.openAddEditor()
            vm.onEditorSiteChanged("example.com")
            vm.onEditorPasswordChanged("weak")
            vm.openGenerator()

            var editor = vm.uiState.value.editor!!
            var generator = editor.generator!!
            assertThat(generator.error).isNull()
            assertThat(generator.generated).isNotNull()
            assertThat(generator.generated!!.length).isEqualTo(VaultGeneratorSettings.DEFAULT_LENGTH)
            assertThat(generator.entropyBits).isGreaterThan(0.0)
            assertThat(generator.strength).isNotNull()
            assertThat(generator.revealed).isFalse()
            val first = generator.generated!!

            // Independent check against W13-01's generator math for the default config.
            val expectedEntropy = PasswordGenerator.entropyBits(PasswordGeneratorConfig())
            assertThat(generator.entropyBits).isWithin(0.001).of(expectedEntropy)
            assertThat(generator.strength)
                .isEqualTo(PasswordStrength.validate(first).strength)

            // Strength meter for the draft still reflects the weak password until applied.
            assertThat(editor.validation?.strength).isEqualTo(PasswordStrengthLevel.VERY_WEAK)

            vm.onGeneratorLengthChanged(12)
            generator = vm.uiState.value.editor!!.generator!!
            assertThat(generator.settings.length).isEqualTo(12)
            assertThat(generator.generated!!.length).isEqualTo(12)
            assertThat(generator.revealed).isFalse()

            vm.onGeneratorExcludeAmbiguousToggled(true)
            vm.onGeneratorLengthChanged(64)
            generator = vm.uiState.value.editor!!.generator!!
            assertThat(generator.generated!!.length).isEqualTo(64)
            assertThat(generator.generated!!.any { it in PasswordGeneratorConfig.AMBIGUOUS_CHARACTERS })
                .isFalse()

            vm.toggleGeneratorReveal()
            assertThat(vm.uiState.value.editor!!.generator!!.revealed).isTrue()

            val toApply = vm.uiState.value.editor!!.generator!!.generated!!
            vm.applyGeneratedPassword()

            editor = vm.uiState.value.editor!!
            assertThat(editor.generator).isNull()
            assertThat(editor.password).isEqualTo(toApply)
            assertThat(editor.validation?.isValid).isTrue()
            assertThat(editor.validation?.strength).isNotEqualTo(PasswordStrengthLevel.VERY_WEAK)
            assertThat(editor.passwordVisible).isFalse()
        }
    }

    @Test
    fun `generator coerces out of range lengths into supported bounds`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.openAddEditor()
            vm.openGenerator()
            vm.onGeneratorLengthChanged(1)
            var generator = vm.uiState.value.editor!!.generator!!
            assertThat(generator.settings.length).isEqualTo(VaultGeneratorSettings.MIN_LENGTH)
            assertThat(generator.generated!!.length).isEqualTo(VaultGeneratorSettings.MIN_LENGTH)

            vm.onGeneratorLengthChanged(9_999)
            generator = vm.uiState.value.editor!!.generator!!
            assertThat(generator.settings.length).isEqualTo(VaultGeneratorSettings.MAX_LENGTH)
            assertThat(generator.generated!!.length).isEqualTo(VaultGeneratorSettings.MAX_LENGTH)
        }
    }

    @Test
    fun `generator reports no character class when every class is disabled`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.openAddEditor()
            vm.openGenerator()
            vm.onGeneratorLowercaseToggled(false)
            vm.onGeneratorUppercaseToggled(false)
            vm.onGeneratorDigitsToggled(false)
            vm.onGeneratorSymbolsToggled(false)

            var generator = vm.uiState.value.editor!!.generator!!
            assertThat(generator.error).isEqualTo(VaultGeneratorError.NO_CHARACTER_CLASS)
            assertThat(generator.generated).isNull()
            assertThat(generator.strength).isNull()

            vm.onGeneratorDigitsToggled(true)
            generator = vm.uiState.value.editor!!.generator!!
            assertThat(generator.error).isNull()
            assertThat(generator.generated).isNotNull()
            assertThat(generator.generated!!.all { it.isDigit() }).isTrue()
        }
    }

    @Test
    fun `closing generator keeps draft password untouched`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.openAddEditor()
            vm.onEditorPasswordChanged("KeepMe!123")
            vm.openGenerator()
            vm.closeGenerator()

            val editor = vm.uiState.value.editor!!
            assertThat(editor.generator).isNull()
            assertThat(editor.password).isEqualTo("KeepMe!123")
        }
    }

    @Test
    fun `generator controls are ignored when no editor is open`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.openGenerator()
            vm.onGeneratorLengthChanged(30)
            vm.applyGeneratedPassword()
            vm.toggleGeneratorReveal()
            vm.regenerateGeneratedPassword()

            assertThat(vm.uiState.value.editor).isNull()
        }
    }

    // ---------------------------------------------------------------------------------------
    // Lock gating and unlock flows
    // ---------------------------------------------------------------------------------------

    @Test
    fun `locked vault does not read repository until unlocked and lock drops secrets`() = runTest {
        val session = lockedSession()
        withMain {
            val repository = FakeVaultRepository(entries = listOf(entry("e1", "example.com")))
            val vm = newViewModel(repository, session = session)
            advanceUntilIdle()

            var state = vm.uiState.value
            assertThat(state.lock).isInstanceOf(VaultLockUiState.Locked::class.java)
            assertThat(state.isLocked).isTrue()
            assertThat(state.canAccessEntries).isFalse()
            assertThat(state.contentPhase).isEqualTo(VaultContentPhase.LOADING)
            assertThat(state.visibleEntries).isEmpty()
            assertThat(repository.entriesCollections).isEqualTo(0)
            assertThat(repository.foldersCollections).isEqualTo(0)

            vm.unlockWithPin("1234")
            advanceUntilIdle()
            state = vm.uiState.value
            assertThat(state.lock).isInstanceOf(VaultLockUiState.Unlocked::class.java)
            assertThat((state.lock as VaultLockUiState.Unlocked).method).isEqualTo(VaultUnlockMethod.PIN)
            assertThat(state.unlockFeedback).isNull()
            assertThat(repository.entriesCollections).isEqualTo(1)
            assertThat(state.visibleEntries.map { it.id }).containsExactly("e1")

            // Open editor and selection, then lock: all decrypted values must disappear.
            vm.openEditEditor("e1")
            vm.enterSelectionMode("e1")
            vm.onSearchTextChanged("example")
            vm.lockNow()
            advanceUntilIdle()

            state = vm.uiState.value
            assertThat(session.lockNowCalls).isEqualTo(1)
            assertThat(state.lock).isInstanceOf(VaultLockUiState.Locked::class.java)
            assertThat(state.visibleEntries).isEmpty()
            assertThat(state.editor).isNull()
            assertThat(state.selectedIds).isEmpty()
            assertThat(state.selectionMode).isFalse()
            assertThat(state.contentPhase).isEqualTo(VaultContentPhase.LOADING)
            assertThat(state.totalEntryCount).isEqualTo(0)
            assertThat(session.requestedPins).containsExactly("1234")
        }
    }

    @Test
    fun `locking again while already locked is a no-op`() = runTest {
        val session = lockedSession()
        withMain {
            val vm = newViewModel(FakeVaultRepository(), session = session)
            advanceUntilIdle()
            vm.lockNow()
            assertThat(session.lockNowCalls).isEqualTo(0)
        }
    }

    @Test
    fun `empty pin shows PinRequired without touching the lock session`() = runTest {
        val session = lockedSession()
        withMain {
            val vm = newViewModel(FakeVaultRepository(), session = session)
            advanceUntilIdle()
            vm.unlockWithPin("")
            assertThat(vm.uiState.value.unlockFeedback).isEqualTo(VaultUnlockFeedback.PinRequired)
            assertThat(session.pinCalls).isEqualTo(0)
        }
    }

    @Test
    fun `wrong pin shows remaining attempts and lockout stays active until timeout tick`() = runTest {
        var currentTime = 10_000L
        val session = lockedSession(clock = { currentTime })
        withMain {
            val repository = FakeVaultRepository(entries = listOf(entry("e1", "example.com")))
            val vm = newViewModel(repository, session = session, clock = { currentTime })
            advanceUntilIdle()

            session.nextPinResult = VaultLockResult.IncorrectPin(remainingAttempts = 3)
            vm.unlockWithPin("0000")
            assertThat(vm.uiState.value.unlockFeedback)
                .isEqualTo(VaultUnlockFeedback.IncorrectPin(3))
            val lockedAfterWrong = vm.uiState.value.lock as VaultLockUiState.Locked
            assertThat(lockedAfterWrong.failedAttempts).isEqualTo(2)
            assertThat(lockedAfterWrong.isLockedOut).isFalse()

            val until = currentTime + 30_000L
            session.nextPinResult = VaultLockResult.LockedOut(untilEpochMillis = until)
            vm.unlockWithPin("0001")
            var locked = vm.uiState.value.lock as VaultLockUiState.Locked
            assertThat(locked.isLockedOut).isTrue()
            assertThat(locked.lockoutRemainingMillis).isEqualTo(30_000L)
            assertThat(vm.uiState.value.unlockFeedback)
                .isEqualTo(VaultUnlockFeedback.LockedOut(until))

            currentTime = until + 1L
            vm.onTimerTick()
            locked = vm.uiState.value.lock as VaultLockUiState.Locked
            assertThat(locked.isLockedOut).isFalse()
            assertThat(locked.lockoutRemainingMillis).isEqualTo(0L)
            assertThat(locked.failedAttempts).isEqualTo(0)
            assertThat(vm.uiState.value.unlockFeedback).isNull()
            assertThat(session.timerTicks).isEqualTo(1)
            assertThat(repository.entriesCollections).isEqualTo(0)
        }
    }

    @Test
    fun `pin policy violation and failed biometric map to feedback`() = runTest {
        val session = lockedSession(biometricAvailable = true)
        withMain {
            val vm = newViewModel(FakeVaultRepository(), session = session)
            advanceUntilIdle()

            session.nextPinResult = VaultLockResult.PinPolicyViolation(VaultPinPolicyViolation.TOO_SHORT)
            vm.unlockWithPin("12")
            assertThat(vm.uiState.value.unlockFeedback)
                .isEqualTo(VaultUnlockFeedback.PinPolicyViolation(VaultPinPolicyViolation.TOO_SHORT))

            session.nextBiometricResult = VaultLockResult.BiometricCanceled
            vm.unlockWithBiometric()
            advanceUntilIdle()
            assertThat(vm.uiState.value.unlockFeedback)
                .isEqualTo(VaultUnlockFeedback.BiometricIssue(VaultBiometricIssue.CANCELED))

            session.nextBiometricResult = VaultLockResult.BiometricFailed
            vm.unlockWithBiometric()
            advanceUntilIdle()
            assertThat(vm.uiState.value.unlockFeedback)
                .isEqualTo(VaultUnlockFeedback.BiometricIssue(VaultBiometricIssue.FAILED))

            session.nextBiometricResult = VaultLockResult.BiometricUnavailable
            vm.unlockWithBiometric()
            advanceUntilIdle()
            assertThat(vm.uiState.value.unlockFeedback)
                .isEqualTo(VaultUnlockFeedback.BiometricIssue(VaultBiometricIssue.UNAVAILABLE))

            session.nextBiometricResult = VaultLockResult.BiometricNotEnabled
            vm.unlockWithBiometric()
            advanceUntilIdle()
            assertThat(vm.uiState.value.unlockFeedback)
                .isEqualTo(VaultUnlockFeedback.BiometricIssue(VaultBiometricIssue.NOT_ENABLED))

            session.nextBiometricResult = VaultLockResult.BiometricCanceled
            session.biometricFailure = IllegalStateException("prompt crashed")
            vm.unlockWithBiometric()
            advanceUntilIdle()
            assertThat(vm.uiState.value.unlockFeedback)
                .isEqualTo(VaultUnlockFeedback.BiometricIssue(VaultBiometricIssue.FAILED))

            session.biometricFailure = null
            session.nextBiometricResult = VaultLockResult.Unlocked(VaultUnlockMethod.BIOMETRIC, 50_000L)
            vm.unlockWithBiometric()
            advanceUntilIdle()
            val lock = vm.uiState.value.lock as VaultLockUiState.Unlocked
            assertThat(lock.method).isEqualTo(VaultUnlockMethod.BIOMETRIC)
            assertThat(vm.uiState.value.unlockFeedback).isNull()
        }
    }

    @Test
    fun `locked vault feedback exposes biometric availability`() = runTest {
        val session = lockedSession(biometricAvailable = true)
        withMain {
            val vm = newViewModel(FakeVaultRepository(), session = session)
            advanceUntilIdle()
            val lock = vm.uiState.value.lock as VaultLockUiState.Locked
            assertThat(lock.biometricEnabled).isTrue()
            assertThat(lock.biometricAvailable).isTrue()
            assertThat(lock.pinEnabled).isTrue()
            assertThat(lock.autoLockTimeoutMillis).isEqualTo(60_000L)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Real W13-03 lock session integration (auto-lock expiry and lockout countdown)
    // ---------------------------------------------------------------------------------------

    @Test
    fun `real lock manager auto-locks backgrounded session after timeout and clears entries`() = runTest {
        var currentTime = 1_000_000L
        val store = InMemoryLockStore()
        val manager = VaultLockManager(
            store = store,
            pinHasher = Pbkdf2VaultPinHasher(iterations = 1_000),
            clock = { currentTime },
            defaultAutoLockTimeoutMillis = 60_000L,
        )
        assertThat(manager.setPin("1234")).isEqualTo(VaultLockResult.Success)
        val session = VaultLockManagerSession(manager)

        withMain {
            val repository = FakeVaultRepository(entries = listOf(entry("e1", "example.com")))
            val vm = newViewModel(repository, session = session, clock = { currentTime })
            advanceUntilIdle()
            assertThat(vm.uiState.value.lock).isInstanceOf(VaultLockUiState.Locked::class.java)
            assertThat(repository.entriesCollections).isEqualTo(0)

            vm.unlockWithPin("1234")
            advanceUntilIdle()
            assertThat(vm.uiState.value.lock).isInstanceOf(VaultLockUiState.Unlocked::class.java)
            assertThat(vm.uiState.value.visibleEntries.map { it.id }).containsExactly("e1")

            vm.openEditEditor("e1")
            manager.onAppBackgrounded(currentTime)
            currentTime += 30_000L
            vm.onTimerTick()
            advanceUntilIdle()
            assertThat(vm.uiState.value.lock).isInstanceOf(VaultLockUiState.Unlocked::class.java)
            assertThat(vm.uiState.value.editor).isNotNull()

            currentTime += 30_001L
            vm.onTimerTick()
            advanceUntilIdle()
            val lock = vm.uiState.value.lock as VaultLockUiState.Locked
            assertThat(lock.pinEnabled).isTrue()
            assertThat(vm.uiState.value.visibleEntries).isEmpty()
            assertThat(vm.uiState.value.editor).isNull()
            assertThat(vm.uiState.value.contentPhase).isEqualTo(VaultContentPhase.LOADING)

            vm.unlockWithPin("1234")
            advanceUntilIdle()
            assertThat(vm.uiState.value.visibleEntries.map { it.id }).containsExactly("e1")
            assertThat(repository.entriesCollections).isEqualTo(2)
        }
    }

    @Test
    fun `real lock manager lockout expires through the view model timer tick`() = runTest {
        var currentTime = 2_000_000L
        val store = InMemoryLockStore()
        val manager = VaultLockManager(
            store = store,
            pinHasher = Pbkdf2VaultPinHasher(iterations = 1_000),
            clock = { currentTime },
            defaultAutoLockTimeoutMillis = 60_000L,
        )
        assertThat(manager.setPin("1234")).isEqualTo(VaultLockResult.Success)
        val session = VaultLockManagerSession(manager)

        withMain {
            val vm = newViewModel(FakeVaultRepository(), session = session, clock = { currentTime })
            advanceUntilIdle()

            repeat(4) { attempt ->
                vm.unlockWithPin("0000")
                assertThat(vm.uiState.value.unlockFeedback)
                    .isEqualTo(VaultUnlockFeedback.IncorrectPin(4 - attempt))
            }

            vm.unlockWithPin("0000")
            val lockedOutFavorite = vm.uiState.value.unlockFeedback as VaultUnlockFeedback.LockedOut
            assertThat(lockedOutFavorite.untilEpochMillis).isEqualTo(currentTime + 30_000L)
            var locked = vm.uiState.value.lock as VaultLockUiState.Locked
            assertThat(locked.isLockedOut).isTrue()
            assertThat(locked.lockoutRemainingMillis).isEqualTo(30_000L)

            // Further attempts during lockout are rejected without extending the window.
            vm.unlockWithPin("1234")
            assertThat(vm.uiState.value.unlockFeedback)
                .isEqualTo(VaultUnlockFeedback.LockedOut(currentTime + 30_000L))
            assertThat(vm.uiState.value.lock).isInstanceOf(VaultLockUiState.Locked::class.java)

            currentTime += 30_001L
            vm.onTimerTick()
            locked = vm.uiState.value.lock as VaultLockUiState.Locked
            assertThat(locked.isLockedOut).isFalse()
            assertThat(locked.failedAttempts).isEqualTo(0)
            assertThat(vm.uiState.value.unlockFeedback).isNull()

            vm.unlockWithPin("1234")
            advanceUntilIdle()
            assertThat(vm.uiState.value.lock).isInstanceOf(VaultLockUiState.Unlocked::class.java)
        }
    }

    @Test
    fun `uninitialized real lock manager opens the vault without a pin`() = runTest {
        val manager = VaultLockManager(store = InMemoryLockStore())
        val session = VaultLockManagerSession(manager)
        withMain {
            val repository = FakeVaultRepository(entries = listOf(entry("e1", "example.com")))
            val vm = newViewModel(repository, session = session)
            advanceUntilIdle()
            assertThat(vm.uiState.value.lock).isEqualTo(VaultLockUiState.Open())
            assertThat(vm.uiState.value.visibleEntries.map { it.id }).containsExactly("e1")
            assertThat(vm.uiState.value.contentPhase).isEqualTo(VaultContentPhase.CONTENT)
        }
    }

    // ---------------------------------------------------------------------------------------
    // CSV / encrypted backup transfer delegates
    // ---------------------------------------------------------------------------------------

    @Test
    fun `csv export delegates to the codec hook and emits the payload as a one-shot event`() = runTest {
        withMain {
            val repository = FakeVaultRepository(
                entries = listOf(entry("e1", "example.com"), entry("e2", "example.org")),
            )
            val transfer = FakeTransferPort()
            transfer.exportCsvOutcome = VaultTransferOutcome.Success(
                VaultCsvExportResult(csv = "header,row", entryCount = 2),
            )
            val vm = newViewModel(repository, transfer = transfer)
            advanceUntilIdle()

            val events = mutableListOf<VaultTransferEvent>()
            // Foreground launch: kotlinx-coroutines-test 1.10 advanceUntilIdle() drives foreground
            // tasks only; backgroundScope work only runs while the test coroutine is suspended.
            val collector = launch { vm.events.collect { events += it } }
            advanceUntilIdle()

            vm.exportCsv()
            advanceUntilIdle()
            collector.cancel()

            assertThat(transfer.exportCsvCalls).isEqualTo(1)
            assertThat(transfer.lastCsvFormat).isEqualTo(VaultCsvFormat.BITWARDEN)
            assertThat(transfer.lastExportSnapshot?.entries?.map { it.id })
                .containsExactly("e1", "e2")
            val event = events.single() as VaultTransferEvent.SaveCsv
            assertThat(event.fileName).isEqualTo("hyperdm-vault-bitwarden.csv")
            assertThat(event.csv).isEqualTo("header,row")
            assertThat(vm.uiState.value.message)
                .isEqualTo(VaultMessage.ExportReady(VaultTransferKind.CSV, 2))
            assertThat(vm.uiState.value.transferBusy).isFalse()
        }
    }

    @Test
    fun `csv export failure maps to a non-secret error message and emits no event`() = runTest {
        withMain {
            val repository = FakeVaultRepository(entries = listOf(entry("e1", "example.com")))
            val transfer = FakeTransferPort()
            transfer.exportCsvOutcome = VaultTransferOutcome.Failure(VaultError.UNSUPPORTED_FORMAT)
            val vm = newViewModel(repository, transfer = transfer)
            advanceUntilIdle()

            val events = mutableListOf<VaultTransferEvent>()
            val collector = launch { vm.events.collect { events += it } }
            advanceUntilIdle()

            vm.exportCsv()
            advanceUntilIdle()
            collector.cancel()

            assertThat(events).isEmpty()
            assertThat(vm.uiState.value.message)
                .isEqualTo(VaultMessage.Failure(VaultError.UNSUPPORTED_FORMAT))
        }
    }

    @Test
    fun `transfer from repository failure reports TRANSFER_FAILED`() = runTest {
        withMain {
            val repository = FakeVaultRepository(entries = listOf(entry("e1", "example.com")))
            repository.snapshotFailure = IllegalStateException("db closed")
            val transfer = FakeTransferPort()
            val vm = newViewModel(repository, transfer = transfer)
            advanceUntilIdle()

            vm.exportCsv()
            advanceUntilIdle()

            assertThat(transfer.exportCsvCalls).isEqualTo(0)
            assertThat(vm.uiState.value.message)
                .isEqualTo(VaultMessage.Failure(VaultError.TRANSFER_FAILED))
            assertThat(vm.uiState.value.transferBusy).isFalse()
        }
    }

    @Test
    fun `backup export requires a password and emits encrypted bytes on success`() = runTest {
        withMain {
            val repository = FakeVaultRepository(
                entries = listOf(entry("e1", "example.com"), entry("e2", "example.org")),
            )
            val transfer = FakeTransferPort()
            transfer.exportBackupOutcome = VaultTransferOutcome.Success(byteArrayOf(9, 8, 7))
            val vm = newViewModel(repository, transfer = transfer)
            advanceUntilIdle()

            vm.exportBackup("")
            advanceUntilIdle()
            assertThat(transfer.exportBackupCalls).isEqualTo(0)
            assertThat(vm.uiState.value.message)
                .isEqualTo(VaultMessage.Failure(VaultError.PASSWORD_REQUIRED))

            val events = mutableListOf<VaultTransferEvent>()
            val collector = launch { vm.events.collect { events += it } }
            advanceUntilIdle()

            vm.exportBackup("correct horse battery staple")
            advanceUntilIdle()
            collector.cancel()

            assertThat(transfer.exportBackupCalls).isEqualTo(1)
            assertThat(transfer.lastBackupPassword).isEqualTo("correct horse battery staple")
            val event = events.single() as VaultTransferEvent.SaveBackup
            assertThat(event.fileName).isEqualTo("hyperdm-vault-backup.hvault")
            assertThat(event.bytes).isEqualTo(byteArrayOf(9, 8, 7))
            assertThat(vm.uiState.value.message)
                .isEqualTo(VaultMessage.ExportReady(VaultTransferKind.ENCRYPTED_BACKUP, 2))
        }
    }

    @Test
    fun `backup export maps typed codec failures`() = runTest {
        withMain {
            val repository = FakeVaultRepository(entries = listOf(entry("e1", "example.com")))
            val transfer = FakeTransferPort()
            transfer.exportBackupOutcome = VaultTransferOutcome.Failure(VaultError.WEAK_PASSWORD)
            val vm = newViewModel(repository, transfer = transfer)
            advanceUntilIdle()

            vm.exportBackup("short")
            advanceUntilIdle()
            assertThat(vm.uiState.value.message)
                .isEqualTo(VaultMessage.Failure(VaultError.WEAK_PASSWORD))
        }
    }

    @Test
    fun `csv import persists imported folders and entries and counts skipped rows`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            val transfer = FakeTransferPort()
            transfer.importCsvOutcome = VaultTransferOutcome.Success(
                VaultCsvImportResult(
                    entries = listOf(entry("imp-1", "imported.example", title = "Imported")),
                    folders = listOf(folder("f-imp", "Imported Folder")),
                    format = VaultCsvFormat.BITWARDEN,
                    warnings = emptyList(),
                    skipped = emptyList(),
                    totalRows = 1,
                ),
            )
            val vm = newViewModel(repository, transfer = transfer)
            advanceUntilIdle()

            vm.importCsv("raw,header\n")
            advanceUntilIdle()

            assertThat(transfer.importCsvCalls).isEqualTo(1)
            assertThat(repository.foldersFlow.value.map { it.id }).containsExactly("f-imp")
            assertThat(repository.upserted.map { it.id }).containsExactly("imp-1")
            assertThat(vm.uiState.value.message).isEqualTo(VaultMessage.Imported(1, 0))
        }
    }

    @Test
    fun `backup import requires a password and persists decrypted snapshot`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            val transfer = FakeTransferPort()
            transfer.importBackupOutcome = VaultTransferOutcome.Success(
                VaultSnapshot(
                    entries = listOf(entry("restored", "restored.example")),
                    folders = listOf(folder("rf")),
                ),
            )
            val vm = newViewModel(repository, transfer = transfer)
            advanceUntilIdle()

            vm.importBackup(byteArrayOf(1, 2, 3), "")
            advanceUntilIdle()
            assertThat(transfer.importBackupCalls).isEqualTo(0)
            assertThat(vm.uiState.value.message)
                .isEqualTo(VaultMessage.Failure(VaultError.PASSWORD_REQUIRED))

            vm.importBackup(byteArrayOf(1, 2, 3), "backup-pass-123")
            advanceUntilIdle()

            assertThat(transfer.importBackupCalls).isEqualTo(1)
            assertThat(transfer.lastImportPassword).isEqualTo("backup-pass-123")
            assertThat(transfer.lastImportBytes).isEqualTo(byteArrayOf(1, 2, 3))
            assertThat(repository.foldersFlow.value.map { it.id }).containsExactly("rf")
            assertThat(repository.upserted.map { it.id }).containsExactly("restored")
            assertThat(vm.uiState.value.message).isEqualTo(VaultMessage.Imported(1, 0))
        }
    }

    @Test
    fun `backup import wrong password maps to WRONG_PASSWORD_OR_CORRUPT`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            val transfer = FakeTransferPort()
            transfer.importBackupOutcome =
                VaultTransferOutcome.Failure(VaultError.WRONG_PASSWORD_OR_CORRUPT)
            val vm = newViewModel(repository, transfer = transfer)
            advanceUntilIdle()

            vm.importBackup(byteArrayOf(1), "wrong-password")
            advanceUntilIdle()

            assertThat(vm.uiState.value.message)
                .isEqualTo(VaultMessage.Failure(VaultError.WRONG_PASSWORD_OR_CORRUPT))
            assertThat(repository.upserted).isEmpty()
        }
    }

    @Test
    fun `import persist failure reports IMPORT_FAILED`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            repository.upsertFailure = IllegalStateException("disk full")
            val transfer = FakeTransferPort()
            transfer.importCsvOutcome = VaultTransferOutcome.Success(
                VaultCsvImportResult(
                    entries = listOf(entry("imp-1", "imported.example")),
                    folders = emptyList(),
                    format = VaultCsvFormat.BITWARDEN,
                    warnings = emptyList(),
                    skipped = emptyList(),
                    totalRows = 1,
                ),
            )
            val vm = newViewModel(repository, transfer = transfer)
            advanceUntilIdle()

            vm.importCsv("csv")
            advanceUntilIdle()

            assertThat(vm.uiState.value.message)
                .isEqualTo(VaultMessage.Failure(VaultError.IMPORT_FAILED))
        }
    }

    @Test
    fun `transfers are blocked while the vault is locked`() = runTest {
        val session = lockedSession()
        withMain {
            val repository = FakeVaultRepository(entries = listOf(entry("e1", "example.com")))
            val transfer = FakeTransferPort()
            val vm = newViewModel(repository, session = session, transfer = transfer)
            advanceUntilIdle()

            vm.exportCsv()
            vm.exportBackup("correct horse battery staple")
            vm.importCsv("csv")
            vm.importBackup(byteArrayOf(1), "correct horse battery staple")
            advanceUntilIdle()

            assertThat(transfer.exportCsvCalls).isEqualTo(0)
            assertThat(transfer.exportBackupCalls).isEqualTo(0)
            assertThat(transfer.importCsvCalls).isEqualTo(0)
            assertThat(transfer.importBackupCalls).isEqualTo(0)
        }
    }

    @Test
    fun `screen SAF failures are reported through non-secret messages`() = runTest {
        withMain {
            val vm = newViewModel(FakeVaultRepository())
            advanceUntilIdle()

            vm.onTransferReadFailed()
            assertThat(vm.uiState.value.message)
                .isEqualTo(VaultMessage.Failure(VaultError.IMPORT_FAILED))

            vm.onTransferWriteFailed()
            assertThat(vm.uiState.value.message)
                .isEqualTo(VaultMessage.Failure(VaultError.EXPORT_FAILED))

            vm.dismissMessage()
            assertThat(vm.uiState.value.message).isNull()
        }
    }

    // ---------------------------------------------------------------------------------------
    // Secret redaction in toString
    // ---------------------------------------------------------------------------------------

    @Test
    fun `ui state and editor toString redact passwords, usernames, notes and search text`() = runTest {
        withMain {
            val repository = FakeVaultRepository()
            val vm = newViewModel(repository)
            advanceUntilIdle()

            vm.onSearchTextChanged("my-private-search")
            vm.openAddEditor()
            vm.onEditorSiteChanged("example.com")
            vm.onEditorTitleChanged("Example")
            vm.onEditorUsernameChanged("alice@example.com")
            vm.onEditorPasswordChanged("S3cret!Password#99")
            vm.onEditorNotesChanged("private recovery note")
            vm.openGenerator()

            val state = vm.uiState.value
            val stateText = state.toString()
            val editorText = state.editor.toString()
            val generatorText = state.editor!!.generator.toString()
            val searchQueryText = com.hyperdm.core.vault.VaultSearchQuery(text = "my-private-search").toString()

            val forbidden = listOf(
                "my-private-search",
                "alice@example.com",
                "S3cret!Password#99",
                "private recovery note",
                state.editor!!.generator!!.generated!!,
            )
            forbidden.forEach { secret ->
                assertThat(stateText).doesNotContain(secret)
                assertThat(editorText).doesNotContain(secret)
            }
            assertThat(generatorText).doesNotContain(state.editor!!.generator!!.generated!!)
            assertThat(searchQueryText).doesNotContain("my-private-search")
            assertThat(stateText).contains("editorOpen=true")
            assertThat(editorText).contains("passwordLength=")
            assertThat(editorText).contains("hasUsername=true")
            assertThat(editorText).contains("hasNotes=true")
            assertThat(generatorText).contains("generatedLength=20")
        }
    }

    @Test
    fun `transfer events and site groups redact payloads`() {
        val csvEvent: VaultTransferEvent = VaultTransferEvent.SaveCsv(
            fileName = "vault.csv",
            csv = "url,username,password\nhttps://x,alice,S3cret!Password#99\n",
        )
        val backupEvent: VaultTransferEvent = VaultTransferEvent.SaveBackup(
            fileName = "vault.hvault",
            bytes = byteArrayOf(0x53, 0x33, 0x63),
        )
        assertThat(csvEvent.toString()).doesNotContain("S3cret!Password#99")
        assertThat(csvEvent.toString()).contains("length=")
        assertThat(backupEvent.toString()).contains("byteCount=3")

        val group = VaultSiteGroup(
            siteKey = "example.com",
            entries = listOf(entry("e1", "example.com", username = "alice", password = "S3cret!")),
        )
        assertThat(group.toString()).isEqualTo("VaultSiteGroup(siteKey=example.com, accountCount=1)")
    }
}
