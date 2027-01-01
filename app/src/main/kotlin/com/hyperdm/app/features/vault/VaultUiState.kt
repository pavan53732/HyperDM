package com.hyperdm.app.features.vault

import com.hyperdm.core.vault.PasswordStrengthLevel
import com.hyperdm.core.vault.PasswordValidationResult
import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.core.vault.VaultFolder
import com.hyperdm.core.vault.VaultFolderFilter
import com.hyperdm.core.vault.VaultSortOrder

/**
 * Immutable UI state for the Wave 13 vault screen (catalog 2.13.1 / 2.13.2, worker W13-06).
 *
 * Secret hygiene: no password, username, note body or PIN is ever stored as a printable field.
 * The editor keeps the in-progress draft fields because the user is typing them, and every
 * state class in this file overrides `toString()` so accidental logging or crash reporting
 * redacts those values (matching the W13-01 [VaultEntry] redaction contract).
 */
data class VaultUiState(
    val lock: VaultLockUiState = VaultLockUiState.Loading,
    val contentPhase: VaultContentPhase = VaultContentPhase.LOADING,
    val searchText: String = "",
    val folderFilter: VaultFolderFilter = VaultFolderFilter.All,
    val sortOrder: VaultSortOrder = VaultSortOrder.TITLE_ASC,
    val totalEntryCount: Int = 0,
    val visibleEntries: List<VaultEntry> = emptyList(),
    val siteGroups: List<VaultSiteGroup> = emptyList(),
    val folders: List<VaultFolder> = emptyList(),
    val selectionMode: Boolean = false,
    val selectedIds: Set<String> = emptySet(),
    val editor: VaultEditorState? = null,
    val pendingDelete: VaultPendingDelete? = null,
    val unlockFeedback: VaultUnlockFeedback? = null,
    val message: VaultMessage? = null,
    val messageId: Long = 0L,
    val transferBusy: Boolean = false,
    val isDeviceBound: Boolean = true,
    val keyInvalidated: Boolean = false,
) {
    /** True while the lock screen must be shown. */
    val isLocked: Boolean get() = lock is VaultLockUiState.Locked

    /** True when the vault is reachable without (or after) authentication. */
    val canAccessEntries: Boolean
        get() = lock is VaultLockUiState.Open || lock is VaultLockUiState.Unlocked

    /** True when a search or folder filter is narrowing the list. */
    val hasActiveFilter: Boolean
        get() = searchText.isNotBlank() || folderFilter != VaultFolderFilter.All

    /** True when the vault has entries but none match the current search/folder filter. */
    val isFilteredEmpty: Boolean
        get() = canAccessEntries &&
            contentPhase == VaultContentPhase.CONTENT &&
            visibleEntries.isEmpty()

    val selectedCount: Int get() = selectedIds.size

    override fun toString(): String =
        "VaultUiState(lock=$lock, contentPhase=$contentPhase, totalEntryCount=$totalEntryCount, " +
            "visibleCount=${visibleEntries.size}, filtered=$hasActiveFilter, " +
            "selectionMode=$selectionMode, selectedCount=${selectedIds.size}, " +
            "editorOpen=${editor != null}, pendingDelete=${pendingDelete != null}, " +
            "transferBusy=$transferBusy, searchText=<redacted>)"
}

/** Access state derived from the W13-03 lock session. */
sealed interface VaultLockUiState {
    /** Waiting for the first lock state from [VaultLockSession.state]. */
    data object Loading : VaultLockUiState

    /**
     * Equivalent of W13-03's `VaultLockState.Uninitialized`: no PIN or
     * biometric is configured yet, so the vault is readable and the UI may offer onboarding.
     */
    data class Open(val autoLockTimeoutMillis: Long? = null) : VaultLockUiState

    data class Locked(
        val pinEnabled: Boolean,
        val biometricEnabled: Boolean,
        val biometricAvailable: Boolean,
        val failedAttempts: Int,
        val lockoutUntilEpochMillis: Long?,
        val lockoutRemainingMillis: Long,
        val autoLockTimeoutMillis: Long?,
    ) : VaultLockUiState {
        val isLockedOut: Boolean get() = lockoutRemainingMillis > 0L
    }

    data class Unlocked(
        val method: VaultUnlockMethod,
        val autoLockTimeoutMillis: Long?,
    ) : VaultLockUiState
}

/** Repository loading state shown behind an unlocked vault. */
enum class VaultContentPhase {
    LOADING,
    CONTENT,
    EMPTY,
    ERROR,
}

/** Entries for one normalized site key (multi-account grouping from [VaultSearch]). */
data class VaultSiteGroup(
    val siteKey: String,
    val entries: List<VaultEntry>,
) {
    val isMultiAccount: Boolean get() = entries.size > 1

    override fun toString(): String = "VaultSiteGroup(siteKey=$siteKey, accountCount=${entries.size})"
}

/** Outcome of a PIN or biometric unlock attempt, mapped from W13-03's `VaultLockResult`. */
sealed interface VaultUnlockFeedback {
    data object PinRequired : VaultUnlockFeedback
    data class IncorrectPin(val remainingAttempts: Int) : VaultUnlockFeedback
    data class LockedOut(val untilEpochMillis: Long) : VaultUnlockFeedback
    data class PinPolicyViolation(val reason: VaultPinPolicyViolation) : VaultUnlockFeedback
    data class BiometricIssue(val issue: VaultBiometricIssue) : VaultUnlockFeedback
    data object Failed : VaultUnlockFeedback
}

enum class VaultBiometricIssue {
    NOT_ENABLED,
    UNAVAILABLE,
    FAILED,
    CANCELED,
}

/** Validation problems the entry editor can show. */
enum class VaultEditorError {
    SITE_REQUIRED,
    SAVE_FAILED,
    AUTH_REQUIRED,
    KEY_INVALIDATED,
}

/** Generator settings the panel edits; always safe to convert with [VaultGeneratorSettings.toConfig]. */
data class VaultGeneratorSettings(
    val length: Int = DEFAULT_LENGTH,
    val includeLowercase: Boolean = true,
    val includeUppercase: Boolean = true,
    val includeDigits: Boolean = true,
    val includeSymbols: Boolean = true,
    val excludeAmbiguous: Boolean = false,
) {
    companion object {
        const val DEFAULT_LENGTH = 20
        const val MIN_LENGTH = 8
        const val MAX_LENGTH = 128
    }
}

enum class VaultGeneratorError {
    NO_CHARACTER_CLASS,
    INVALID_SETTINGS,
}

/**
 * Password generator panel state. [generated] is a secret: [toString] reports only its length
 * and entropy so the value never reaches logs or crash reports.
 */
data class VaultGeneratorState(
    val settings: VaultGeneratorSettings = VaultGeneratorSettings(),
    val generated: String? = null,
    val entropyBits: Double = 0.0,
    val strength: PasswordStrengthLevel? = null,
    val revealed: Boolean = false,
    val error: VaultGeneratorError? = null,
) {
    override fun toString(): String =
        "VaultGeneratorState(length=${settings.length}, hasGenerated=${generated != null}, " +
            "generatedLength=${generated?.length ?: 0}, entropyBits=$entropyBits, " +
            "strength=$strength, revealed=$revealed, error=$error)"
}

/**
 * Entry editor draft. [password], [username] and [notes] are user-entered secrets and are
 * redacted by [toString]; [validation] is a [PasswordValidationResult] which never retains the
 * password.
 */
data class VaultEditorState(
    val entryId: String? = null,
    val site: String = "",
    val title: String = "",
    val username: String = "",
    val password: String = "",
    val notes: String = "",
    val folderId: String? = null,
    val createdAtEpochMillis: Long = 0L,
    val lastUsedAtEpochMillis: Long? = null,
    val passwordVisible: Boolean = false,
    val isSaving: Boolean = false,
    val validation: PasswordValidationResult? = null,
    val error: VaultEditorError? = null,
    val generator: VaultGeneratorState? = null,
) {
    val isNew: Boolean get() = entryId == null

    override fun toString(): String =
        "VaultEditorState(entryId=$entryId, isNew=$isNew, title=$title, folderId=$folderId, " +
            "passwordVisible=$passwordVisible, isSaving=$isSaving, " +
            "passwordLength=${password.length}, hasUsername=${username.isNotEmpty()}, " +
            "hasNotes=${notes.isNotEmpty()}, strength=${validation?.strength}, error=$error, " +
            "generator=${generator != null})"
}

/** Pending delete confirmation for a single entry or a bulk selection. */
data class VaultPendingDelete(
    val entryIds: Set<String>,
    val label: String,
    val isBulk: Boolean,
) {
    val count: Int get() = entryIds.size
}

/** Export target for the W13-04 CSV codec and W13-05 encrypted backup codec. */
enum class VaultTransferKind {
    CSV,
    ENCRYPTED_BACKUP,
}

/**
 * One-shot payloads handed from the ViewModel to the screen so it can write the result through
 * SAF. [SaveCsv.csv] is plaintext (W13-04 warns about this); [toString] redacts it.
 */
sealed interface VaultTransferEvent {
    data class SaveCsv(val fileName: String, val csv: String) : VaultTransferEvent {
        override fun toString(): String = "SaveCsv(fileName=$fileName, length=${csv.length})"
    }

    class SaveBackup(val fileName: String, val bytes: ByteArray) : VaultTransferEvent {
        override fun toString(): String = "SaveBackup(fileName=$fileName, byteCount=${bytes.size})"
    }
}

/** Non-secret failure codes surfaced as a transient message. */
enum class VaultError {
    LOAD_FAILED,
    SAVE_FAILED,
    DELETE_FAILED,
    ENTRY_NOT_FOUND,
    IMPORT_FAILED,
    EXPORT_FAILED,
    EMPTY_INPUT,
    UNRECOGNIZED_FORMAT,
    MALFORMED_INPUT,
    TOO_LARGE,
    PASSWORD_REQUIRED,
    WEAK_PASSWORD,
    WRONG_PASSWORD_OR_CORRUPT,
    UNSUPPORTED_FORMAT,
    CRYPTO_UNAVAILABLE,
    AUTH_REQUIRED,
    KEY_INVALIDATED,
    TRANSFER_FAILED,
}

/** Transient result banner shown in the screen snackbar; carries counts and labels only. */
sealed interface VaultMessage {
    data class EntrySaved(val title: String) : VaultMessage
    data class Deleted(val count: Int) : VaultMessage
    data class Imported(val entryCount: Int, val skippedCount: Int) : VaultMessage
    data class ExportReady(val kind: VaultTransferKind, val entryCount: Int) : VaultMessage
    data class Failure(val error: VaultError) : VaultMessage
}
