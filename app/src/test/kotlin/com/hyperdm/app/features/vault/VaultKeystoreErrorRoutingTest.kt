package com.hyperdm.app.features.vault

import com.google.common.truth.Truth.assertThat
import com.hyperdm.browser.autofill.AutofillOrigin
import com.hyperdm.core.vault.PasswordVaultRepository
import com.hyperdm.core.vault.VaultBulkAction
import com.hyperdm.core.vault.VaultBulkResult
import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.core.vault.VaultFolder
import com.hyperdm.core.vault.VaultSnapshot
import com.hyperdm.storage.vault.VaultCryptoException
import com.hyperdm.storage.vault.VaultCryptoFailureReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VaultKeystoreErrorRoutingTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun autofillCreateEntry_retriesOnceAfterAuthRequired_andSucceeds() = runTest {
        val repo = FlakyVaultRepository(failAuthCount = 1)
        val bio = FakeBiometricAuthenticator(BiometricResult.Succeeded)
        val lockManager = VaultLockManager(
            store = InMemoryLockStore(),
            biometricAuthenticator = bio,
            clock = { 1_000L },
        )
        val port = VaultAutofillPromptVaultPort(repo, lockManager)
        val origin = AutofillOrigin.parse("https://example.com")!!

        val result = port.createEntry(origin, "Example", "alice", "secret", 2_000L)

        assertThat(result).isInstanceOf(AutofillVaultWriteResult.Success::class.java)
        assertThat(bio.calls).isEqualTo(1)
        assertThat(repo.upsertCalls).isEqualTo(2)
    }

    @Test
    fun autofillCreateEntry_stopsAfterOneRetryOnPersistentAuthRequired() = runTest {
        val repo = FlakyVaultRepository(failAuthCount = 5)
        val bio = FakeBiometricAuthenticator(BiometricResult.Succeeded)
        val lockManager = VaultLockManager(
            store = InMemoryLockStore(),
            biometricAuthenticator = bio,
            clock = { 1_000L },
        )
        val port = VaultAutofillPromptVaultPort(repo, lockManager)
        val origin = AutofillOrigin.parse("https://example.com")!!

        val result = port.createEntry(origin, "Example", "alice", "secret", 2_000L)

        assertThat(result).isEqualTo(AutofillVaultWriteResult.Failure(AutofillPromptError.VAULT_LOCKED))
        assertThat(bio.calls).isEqualTo(1)
        assertThat(repo.upsertCalls).isEqualTo(2)
    }

    @Test
    fun autofillUpdateEntry_returnsKeyInvalidatedInsteadOfGenericFailure() = runTest {
        val repo = FlakyVaultRepository(alwaysThrowInvalidated = true)
        val bio = FakeBiometricAuthenticator(BiometricResult.Succeeded)
        val lockManager = VaultLockManager(
            store = InMemoryLockStore(),
            biometricAuthenticator = bio,
            clock = { 1_000L },
        )
        val port = VaultAutofillPromptVaultPort(repo, lockManager)
        val origin = AutofillOrigin.parse("https://example.com")!!

        val result = port.updateEntryPassword(origin, "entry-1", "newpass", 2_000L)

        assertThat(result).isEqualTo(AutofillVaultWriteResult.Failure(AutofillPromptError.KEY_INVALIDATED))
        assertThat(bio.calls).isEqualTo(0)
    }

    @Test
    fun viewModel_saveEditor_retriesOnceOnAuthRequired_andSaves() = runTest(testDispatcher) {
        val repo = FlakyVaultRepository(failAuthCount = 1)
        val session = FakeLockSession(reauthResult = VaultLockResult.Unlocked(VaultUnlockMethod.BIOMETRIC, 10L))
        val vm = VaultViewModel(
            repository = repo,
            lockSession = session,
            transferPort = NoopTransferPort(),
            keyHealth = FakeKeyHealthPort(),
        )
        advanceUntilIdle()
        vm.openAddEditor("https://example.com")
        vm.onEditorPasswordChanged("strong-pass-123!")
        vm.saveEditor()
        advanceUntilIdle()

        assertThat(session.reauthCalls).isEqualTo(1)
        assertThat(repo.upsertCalls).isEqualTo(2)
        assertThat(vm.uiState.value.editor).isNull()
        assertThat(vm.uiState.value.message).isInstanceOf(VaultMessage.EntrySaved::class.java)
    }

    @Test
    fun viewModel_saveEditor_surfacesKeyInvalidatedRecoveryWithoutSilentWipe() = runTest(testDispatcher) {
        val repo = FlakyVaultRepository(alwaysThrowInvalidated = true)
        val session = FakeLockSession(reauthResult = VaultLockResult.Unlocked(VaultUnlockMethod.BIOMETRIC, 10L))
        val keyHealth = FakeKeyHealthPort(deviceBound = false)
        val vm = VaultViewModel(
            repository = repo,
            lockSession = session,
            transferPort = NoopTransferPort(),
            keyHealth = keyHealth,
        )
        advanceUntilIdle()
        assertThat(vm.uiState.value.isDeviceBound).isFalse()

        vm.openAddEditor("https://example.com")
        vm.saveEditor()
        advanceUntilIdle()

        assertThat(vm.uiState.value.keyInvalidated).isTrue()
        assertThat(vm.uiState.value.editor?.error).isEqualTo(VaultEditorError.KEY_INVALIDATED)
        assertThat(keyHealth.resetCalls).isEqualTo(0)

        vm.confirmResetInvalidatedVault()
        advanceUntilIdle()
        assertThat(keyHealth.resetCalls).isEqualTo(1)
        assertThat(vm.uiState.value.keyInvalidated).isFalse()
    }

    @Test
    fun viewModel_exportBackup_retriesOnceOnAuthRequired() = runTest(testDispatcher) {
        val repo = FlakyVaultRepository(snapshotFailAuthCount = 1)
        val session = FakeLockSession(reauthResult = VaultLockResult.Unlocked(VaultUnlockMethod.BIOMETRIC, 10L))
        val vm = VaultViewModel(
            repository = repo,
            lockSession = session,
            transferPort = NoopTransferPort(),
            keyHealth = FakeKeyHealthPort(),
        )
        advanceUntilIdle()

        vm.exportBackup("correct-horse-battery")
        advanceUntilIdle()

        assertThat(session.reauthCalls).isEqualTo(1)
        assertThat(repo.snapshotCalls).isEqualTo(2)
        assertThat(vm.uiState.value.message).isInstanceOf(VaultMessage.ExportReady::class.java)
    }

    private class FakeKeyHealthPort(
        private val deviceBound: Boolean = true,
    ) : VaultKeyHealthPort {
        var resetCalls = 0
        override fun isDeviceAuthBound(): Boolean = deviceBound
        override suspend fun resetInvalidatedVault() {
            resetCalls++
        }
    }

    private class FakeBiometricAuthenticator(
        private val result: BiometricResult,
    ) : BiometricAuthenticator {
        var calls = 0
        override fun isAvailable(): Boolean = true
        override suspend fun authenticate(): BiometricResult {
            calls++
            return result
        }
    }

    private class InMemoryLockStore : VaultLockStore {
        private var cfg: VaultLockConfig? = null
        override fun load(): VaultLockConfig? = cfg
        override fun save(config: VaultLockConfig) {
            cfg = config
        }
        override fun clear() {
            cfg = null
        }
    }

    private class FakeLockSession(
        private val reauthResult: VaultLockResult,
    ) : VaultLockSession {
        var reauthCalls = 0
        override val state: StateFlow<VaultLockState> = MutableStateFlow(VaultLockState.Uninitialized)
        override fun isBiometricAvailable(): Boolean = true
        override fun refresh() = Unit
        override fun onTimerTick() = Unit
        override fun lockNow() = Unit
        override fun unlockWithPin(pin: String): VaultLockResult = VaultLockResult.NotInitialized
        override suspend fun unlockWithBiometric(): VaultLockResult = reauthResult
        override suspend fun reauthenticate(): VaultLockResult {
            reauthCalls++
            return reauthResult
        }
    }

    private class NoopTransferPort : VaultTransferPort {
        override fun exportCsv(
            snapshot: VaultSnapshot,
            format: com.hyperdm.storage.vault.VaultCsvFormat,
        ): VaultTransferOutcome<com.hyperdm.storage.vault.VaultCsvExportResult> =
            VaultTransferOutcome.Failure(VaultError.EXPORT_FAILED)

        override fun importCsv(csvText: String): VaultTransferOutcome<com.hyperdm.storage.vault.VaultCsvImportResult> =
            VaultTransferOutcome.Failure(VaultError.IMPORT_FAILED)

        override fun exportBackup(snapshot: VaultSnapshot, password: String): VaultTransferOutcome<ByteArray> =
            VaultTransferOutcome.Success(byteArrayOf(1, 2, 3))

        override fun importBackup(bytes: ByteArray, password: String): VaultTransferOutcome<VaultSnapshot> =
            VaultTransferOutcome.Success(VaultSnapshot())
    }

    private class FlakyVaultRepository(
        private var failAuthCount: Int = 0,
        private var snapshotFailAuthCount: Int = 0,
        private val alwaysThrowInvalidated: Boolean = false,
    ) : PasswordVaultRepository {
        var upsertCalls = 0
        var snapshotCalls = 0

        override val entries: Flow<List<VaultEntry>> = flowOf(emptyList())
        override val folders: Flow<List<VaultFolder>> = flowOf(emptyList())
        override fun observeEntry(entryId: String): Flow<VaultEntry?> = flowOf(null)

        override suspend fun snapshot(): VaultSnapshot {
            snapshotCalls++
            if (alwaysThrowInvalidated) {
                throw VaultCryptoException(VaultCryptoFailureReason.KEY_INVALIDATED)
            }
            if (snapshotFailAuthCount > 0) {
                snapshotFailAuthCount--
                throw VaultCryptoException(VaultCryptoFailureReason.AUTH_REQUIRED)
            }
            return VaultSnapshot()
        }

        override suspend fun entry(entryId: String): VaultEntry? {
            if (alwaysThrowInvalidated) {
                throw VaultCryptoException(VaultCryptoFailureReason.KEY_INVALIDATED, entryId)
            }
            return null
        }

        override suspend fun upsertEntry(entry: VaultEntry): VaultEntry {
            upsertCalls++
            if (alwaysThrowInvalidated) {
                throw VaultCryptoException(VaultCryptoFailureReason.KEY_INVALIDATED, entry.id)
            }
            if (failAuthCount > 0) {
                failAuthCount--
                throw VaultCryptoException(VaultCryptoFailureReason.AUTH_REQUIRED, entry.id)
            }
            return entry
        }

        override suspend fun deleteEntry(entryId: String): Boolean = false
        override suspend fun markEntryUsed(entryId: String, usedAtEpochMillis: Long): Boolean = false
        override suspend fun folder(folderId: String): VaultFolder? = null
        override suspend fun upsertFolder(folder: VaultFolder): VaultFolder = folder
        override suspend fun deleteFolder(folderId: String): Boolean = false
        override suspend fun applyBulk(action: VaultBulkAction, entryIds: Collection<String>): VaultBulkResult =
            VaultBulkResult(action)
    }
}
