package com.hyperdm.app.features.userscripts

import com.hyperdm.browser.userscript.ScriptPermissionChange
import com.hyperdm.browser.userscript.UserscriptInstallError
import com.hyperdm.core.userscript.UserscriptGrantMode
import com.hyperdm.core.userscript.UserscriptParseError
import com.hyperdm.core.userscript.UserscriptRunAt
import com.hyperdm.storage.userscript.UserscriptInstallRejectReason

/** Permission categories shown in the install review, mapped to `usr_perm_*` strings. */
enum class UserscriptPermissionGroupKind {
    GRANTS,
    MATCHES,
    EXCLUDES_MATCH,
    INCLUDES,
    EXCLUDES,
    CONNECTS,
    REQUIRES,
    RESOURCES,
}

/** One non-empty permission category with safe display tokens (URL queries/fragments redacted). */
data class UserscriptPermissionGroup(
    val kind: UserscriptPermissionGroupKind,
    val entries: List<String>,
)

/**
 * Source-free view of an installed userscript for the manager list. Deliberately carries no
 * script source, raw update URL or GM value.
 */
data class UserscriptSummary(
    val id: String,
    val name: String,
    val version: String?,
    val description: String?,
    val author: String?,
    val runAt: UserscriptRunAt,
    val enabled: Boolean,
    val approvedVersion: String?,
    val approvedAtEpochMs: Long,
    val installedAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val lastUpdateCheckEpochMs: Long?,
    val hasUpdateSource: Boolean,
    val hasPendingUpdate: Boolean,
    val pendingUpdateVersion: String?,
    val pendingUpdateDetectedAtEpochMs: Long?,
    val pendingApprovalRequired: Boolean,
    val pendingChanges: List<ScriptPermissionChange>,
) {
    /** True when the script is paused (add-on disabled). */
    val paused: Boolean get() = !enabled

    /** True when the user may run a manual update check for this script right now. */
    val canCheckForUpdates: Boolean get() = enabled && hasUpdateSource && !hasPendingUpdate
}

/**
 * Install review shown before a parsed script is approved. Holds only metadata and redacted
 * permission tokens; the script source stays inside the view model and is never part of state.
 */
data class UserscriptInstallReview(
    val scriptId: String,
    val name: String,
    val namespace: String?,
    val version: String?,
    val description: String?,
    val author: String?,
    val runAt: UserscriptRunAt,
    val noFrames: Boolean,
    val grantMode: UserscriptGrantMode,
    val permissionGroups: List<UserscriptPermissionGroup>,
    val hasUpdateUrl: Boolean,
    val hasDownloadUrl: Boolean,
)

/**
 * Wider-access update review. [changes] are W14-02 [ScriptPermissionChange] entries whose
 * `target` is already a redacted display token (never a raw URL with a query string).
 */
data class UserscriptUpdateReview(
    val scriptId: String,
    val name: String,
    val approvedVersion: String?,
    val availableVersion: String?,
    val approvedAtEpochMs: Long,
    val detectedAtEpochMs: Long,
    val approvalRequired: Boolean,
    val changes: List<ScriptPermissionChange>,
)

/** UI log severity, mapped from the W14-03 [com.hyperdm.browser.userscript.UserscriptLogLevel]. */
enum class UserscriptUiLogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

/** One redacted script log line as stored by the W14-03 buffer (newest shown first). */
data class UserscriptLogLine(
    val sequence: Long,
    val level: UserscriptUiLogLevel,
    val message: String,
    val truncated: Boolean,
)

/** Counts shown in the clear-with-data confirmation dialog. */
data class UserscriptClearPrompt(
    val scriptCount: Int,
    val pendingUpdateCount: Int,
    val logCount: Int,
)

/**
 * One-shot typed notice mapped to string resources in the manager screens.
 *
 * Every field is safe to display: script names, typed parse errors (non-echoing per W14-01),
 * rejection reasons and counts only. No source text, page URL or GM value is ever carried here.
 */
data class UserscriptNotice(
    val kind: Kind,
    val scriptName: String? = null,
    val parseErrors: List<UserscriptParseError> = emptyList(),
    val rejectReason: UserscriptInstallRejectReason? = null,
    val runtimeError: UserscriptInstallError? = null,
    val count: Int = 0,
    val appliedCount: Int = 0,
    val pendingCount: Int = 0,
    val failedCount: Int = 0,
) {
    enum class Kind {
        INSTALLED,
        INSTALL_PARSE_FAILED,
        INSTALL_DUPLICATE_ID,
        INSTALL_REJECTED,
        INSTALL_FAILED,
        UPDATE_APPROVED,
        UPDATE_DECLINED,
        UPDATE_APPROVAL_FAILED,
        UPDATE_CHECK_DONE,
        UPDATE_CHECK_FAILED,
        UPDATE_CHECK_UNAVAILABLE,
        SCRIPT_ENABLED,
        SCRIPT_PAUSED,
        SCRIPT_UNINSTALLED,
        SCRIPT_UNKNOWN,
        CLEAR_CONFIRMED,
        LOGS_CLEARED,
        OPERATION_FAILED,
    }
}

/** Full state of the userscript manager (list, dialogs and logs view). */
data class UserscriptManagerUiState(
    val loading: Boolean = true,
    val loadError: Boolean = false,
    val scripts: List<UserscriptSummary> = emptyList(),
    val installInputOpen: Boolean = false,
    val installParseErrors: List<UserscriptParseError> = emptyList(),
    val installReview: UserscriptInstallReview? = null,
    val installBusy: Boolean = false,
    val updateReview: UserscriptUpdateReview? = null,
    val updating: Boolean = false,
    val logsScriptId: String? = null,
    val logsScriptName: String? = null,
    val logs: List<UserscriptLogLine> = emptyList(),
    val logsLoading: Boolean = false,
    val logsError: Boolean = false,
    val clearPrompt: UserscriptClearPrompt? = null,
    val clearing: Boolean = false,
    val notice: UserscriptNotice? = null,
)
