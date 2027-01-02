package com.hyperdm.app.features.vault

import com.hyperdm.core.vault.VaultSnapshot
import com.hyperdm.storage.vault.VaultBackupCodec
import com.hyperdm.storage.vault.VaultBackupError
import com.hyperdm.storage.vault.VaultBackupExportResult
import com.hyperdm.storage.vault.VaultBackupOutcome
import com.hyperdm.storage.vault.VaultCsvCodec
import com.hyperdm.storage.vault.VaultCsvError
import com.hyperdm.storage.vault.VaultCsvExportResult
import com.hyperdm.storage.vault.VaultCsvFormat
import com.hyperdm.storage.vault.VaultCsvImportResult
import com.hyperdm.storage.vault.VaultKeyRotationResult
import kotlinx.coroutines.flow.StateFlow

/**
 * Narrow port over W13-03's [VaultLockManager] for the vault UI (W13-06).
 *
 * The ViewModel only needs the lock session's observable state and the unlock/lock actions.
 * Lock configuration (PIN setup, biometric enrollment, auto-lock timeout) stays with the
 * settings surface; lifecycle background/foreground hooks stay with the host activity. Tests
 * wrap a real [VaultLockManager] with a fake store and clock, so auto-lock expiry is exercised
 * against the production state machine without any Android dependency.
 */
interface VaultLockSession {
    val state: StateFlow<VaultLockState>

    fun isBiometricAvailable(): Boolean

    /** Re-evaluates elapsed lockout/auto-lock at the session's clock. */
    fun refresh()

    /** Lifecycle/frame tick; locks a backgrounded session whose timeout has elapsed. */
    fun onTimerTick()

    fun lockNow()

    fun unlockWithPin(pin: String): VaultLockResult

    suspend fun unlockWithBiometric(): VaultLockResult

    /**
     * Refreshes an expired Keystore user-auth window via biometric/device credential prompt
     * without requiring the app-level vault session to be locked first.
     */
    suspend fun reauthenticate(): VaultLockResult = unlockWithBiometric()
}

/**
 * Reports whether the vault Keystore key is bound to device authentication and handles explicit
 * user-confirmed reset after permanent key invalidation (never called automatically).
 */
interface VaultKeyHealthPort {
    /** True when the active vault key requires device authentication (false on no-lockscreen fallback). */
    fun isDeviceAuthBound(): Boolean = true

    /**
     * One-time resumable rotation from the legacy unbound vault key to the auth-bound key.
     * Defaults to [VaultKeyRotationResult.NotNeeded] so test fakes and no-op ports keep compiling;
     * the production port overrides it with the real Keystore + Room migration.
     */
    suspend fun rotateIfUnbound(): VaultKeyRotationResult = VaultKeyRotationResult.NotNeeded

    /**
     * Permanently deletes all unreadable vault rows and the invalidated Keystore alias so a new
     * key can be created. Must only be invoked after an explicit user confirmation warning about
     * permanent data loss.
     */
    suspend fun resetInvalidatedVault() {}
}

/** Adapter binding [VaultLockSession] to the production [VaultLockManager]. */
class VaultLockManagerSession(
    private val manager: VaultLockManager,
) : VaultLockSession {
    override val state: StateFlow<VaultLockState> get() = manager.state

    override fun isBiometricAvailable(): Boolean = manager.isBiometricAvailable()

    override fun refresh() = manager.refresh()

    override fun onTimerTick() = manager.onTimerTick()

    override fun lockNow() = manager.lockNow()

    override fun unlockWithPin(pin: String): VaultLockResult = manager.unlockWithPin(pin)

    override suspend fun unlockWithBiometric(): VaultLockResult = manager.unlockWithBiometric()

    override suspend fun reauthenticate(): VaultLockResult = manager.reauthenticate()
}

/**
 * Outcome of a vault transfer delegate call. Failures are reduced to non-secret [VaultError]
 * codes so the UI never surfaces storage exception messages.
 */
sealed interface VaultTransferOutcome<out T> {
    data class Success<T>(val value: T) : VaultTransferOutcome<T>
    data class Failure(val error: VaultError) : VaultTransferOutcome<Nothing>
}

/**
 * Pure-codec transfer hook for the vault screen (catalog 2.13.4).
 *
 * The production implementation [StorageVaultTransferPort] calls the W13-04 CSV codec and the
 * W13-05 encrypted backup codec. Both are pure (no file I/O); the screen performs the SAF read
 * or write. The hook is only invoked while the vault is accessible because the snapshot
 * contains decrypted secrets.
 */
interface VaultTransferPort {
    fun exportCsv(snapshot: VaultSnapshot, format: VaultCsvFormat): VaultTransferOutcome<VaultCsvExportResult>

    fun importCsv(csvText: String): VaultTransferOutcome<VaultCsvImportResult>

    fun exportBackup(snapshot: VaultSnapshot, password: String): VaultTransferOutcome<ByteArray>

    fun importBackup(bytes: ByteArray, password: String): VaultTransferOutcome<VaultSnapshot>
}

/**
 * Production [VaultTransferPort] over W13-04 [VaultCsvCodec] and W13-05 [VaultBackupCodec].
 *
 * Mapping notes:
 * - CSV export/import surface typed [VaultCsvError]s as [VaultError] codes; row-level CSV issues
 *   stay inside [VaultCsvImportResult.warnings] and [VaultCsvImportResult.skipped] and are
 *   counted by the ViewModel.
 * - Backup export/import surface typed `VaultBackupError`s; an envelope that cannot be parsed
 *   or decrypted maps to [VaultError.WRONG_PASSWORD_OR_CORRUPT] because the codec deliberately
 *   does not distinguish a wrong password from tampering.
 * - The exported CSV string is plaintext (see W13-04); the ViewModel never stores it in state
 *   and hands it to the screen through a one-shot event only.
 */
class StorageVaultTransferPort(
    private val backupCodec: VaultBackupCodec = VaultBackupCodec(),
) : VaultTransferPort {

    override fun exportCsv(
        snapshot: VaultSnapshot,
        format: VaultCsvFormat,
    ): VaultTransferOutcome<VaultCsvExportResult> = try {
        VaultTransferOutcome.Success(VaultCsvCodec.export(snapshot = snapshot, format = format))
    } catch (error: VaultCsvError) {
        VaultTransferOutcome.Failure(mapCsvError(error))
    }

    override fun importCsv(csvText: String): VaultTransferOutcome<VaultCsvImportResult> = try {
        VaultTransferOutcome.Success(VaultCsvCodec.import(csvText))
    } catch (error: VaultCsvError) {
        VaultTransferOutcome.Failure(mapCsvError(error))
    }

    override fun exportBackup(
        snapshot: VaultSnapshot,
        password: String,
    ): VaultTransferOutcome<ByteArray> = when (val result = backupCodec.export(snapshot, password)) {
        is VaultBackupExportResult.Success -> VaultTransferOutcome.Success(result.bytes)
        is VaultBackupExportResult.Failure -> VaultTransferOutcome.Failure(mapBackupError(result.error))
    }

    override fun importBackup(bytes: ByteArray, password: String): VaultTransferOutcome<VaultSnapshot> =
        when (val outcome = backupCodec.import(bytes, password)) {
            is VaultBackupOutcome.Success -> VaultTransferOutcome.Success(outcome.backup.snapshot)
            is VaultBackupOutcome.Failure -> VaultTransferOutcome.Failure(mapBackupError(outcome.error))
        }

    private fun mapCsvError(error: VaultCsvError): VaultError = when (error) {
        VaultCsvError.EmptyInput -> VaultError.EMPTY_INPUT
        is VaultCsvError.UnrecognizedFormat -> VaultError.UNRECOGNIZED_FORMAT
        is VaultCsvError.MalformedCsv -> VaultError.MALFORMED_INPUT
        is VaultCsvError.TooLarge -> VaultError.TOO_LARGE
        is VaultCsvError.UnsupportedExportFormat -> VaultError.UNSUPPORTED_FORMAT
        is VaultCsvError.InvalidGeneratedId -> VaultError.IMPORT_FAILED
    }

    private fun mapBackupError(error: VaultBackupError): VaultError = when (error) {
        VaultBackupError.PasswordRequired -> VaultError.PASSWORD_REQUIRED
        is VaultBackupError.WeakPassword -> VaultError.WEAK_PASSWORD
        VaultBackupError.Truncated,
        is VaultBackupError.MalformedEnvelope,
        is VaultBackupError.UnsupportedVersion,
        is VaultBackupError.InvalidIterations,
        VaultBackupError.WrongPasswordOrCorrupt,
        is VaultBackupError.MalformedPayload,
        is VaultBackupError.InvalidEntry,
        is VaultBackupError.InvalidFolder,
        -> VaultError.WRONG_PASSWORD_OR_CORRUPT
        is VaultBackupError.PayloadTooLarge -> VaultError.TOO_LARGE
        is VaultBackupError.CryptoUnavailable -> VaultError.CRYPTO_UNAVAILABLE
    }
}
