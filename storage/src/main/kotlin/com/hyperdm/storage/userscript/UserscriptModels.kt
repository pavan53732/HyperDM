package com.hyperdm.storage.userscript

import com.hyperdm.browser.userscript.ScriptAccessLevel
import com.hyperdm.browser.userscript.ScriptManifestSide
import com.hyperdm.browser.userscript.ScriptPermissionChange
import com.hyperdm.browser.userscript.ScriptPermissionDiff
import com.hyperdm.browser.userscript.ScriptPermissionSnapshot
import com.hyperdm.core.userscript.UserscriptParseError
import com.hyperdm.core.userscript.UserscriptRunAt

/**
 * Bounds enforced by the userscript persistence layer.
 *
 * These caps are independent of [com.hyperdm.core.userscript.UserscriptLimits]: source size is
 * checked by W14-01's parser during install/update, while this object bounds what the store
 * itself writes into Room (log ring, row counts, serialized snapshot tokens).
 */
object UserscriptStorageLimits {
    /** Newest log rows kept for a single script; older rows are dropped on insert. */
    const val MAX_LOGS_PER_SCRIPT: Int = 200

    /** Newest log rows kept across all scripts; older rows are dropped on insert. */
    const val MAX_LOGS_TOTAL: Int = 2000

    /** Maximum stored characters of a single log message (longer messages are truncated). */
    const val MAX_LOG_MESSAGE_LENGTH: Int = 500

    /** Maximum length of a caller-supplied script id. */
    const val MAX_SCRIPT_ID_LENGTH: Int = 128

    /** Maximum number of installed scripts. */
    const val MAX_INSTALLED_SCRIPTS: Int = 200

    /** Maximum tokens stored per snapshot category (grants, matches, connects, …). */
    const val MAX_SNAPSHOT_ENTRIES_PER_CATEGORY: Int = 512

    /** Maximum stored serialized token length (a `@resource` token is `"<name> <url>"`). */
    const val MAX_SNAPSHOT_TOKEN_LENGTH: Int = 16 * 1024

    /** Maximum `ScriptPermissionChange` entries inside a serialized pending update. */
    const val MAX_PENDING_CHANGES: Int = 1024
}

/** Log severity of a stored userscript log line. */
enum class UserscriptLogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
    ;

    companion object {
        /** Case-sensitive enum lookup with a safe [INFO] fallback for corrupt rows. */
        fun fromName(raw: String?): UserscriptLogLevel =
            entries.firstOrNull { it.name == raw } ?: INFO
    }
}

/**
 * Categories of the normalised `userscript_permissions` projection of a script's approved
 * permission snapshot. Every category maps 1:1 to a list on
 * [ScriptPermissionSnapshot]; `position` is the canonical (sorted, distinct) index.
 */
enum class UserscriptPermissionCategory {
    GRANT,
    MATCH,
    EXCLUDE_MATCH,
    INCLUDE,
    EXCLUDE,
    CONNECT,
    REQUIRE,
    RESOURCE,
    ;

    companion object {
        fun fromName(raw: String?): UserscriptPermissionCategory? =
            entries.firstOrNull { it.name == raw }
    }
}

/**
 * A userscript update that widened access and is waiting for explicit user approval
 * (catalog 2.14.4 / 2.14.12). The approved script row is left untouched until
 * [UserscriptStore.approvePendingUpdate] runs; the candidate source is bounded by
 * [com.hyperdm.core.userscript.UserscriptLimits.MAX_SCRIPT_BYTES].
 *
 * @param availableVersion `@version` of the candidate source, when the candidate declares one.
 * @param source the full downloaded candidate source.
 * @param detectedAtEpochMs when the wider-access update was detected.
 * @param access always [ScriptAccessLevel.WIDER_ACCESS] in practice; stored so the review UI
 *   and future classifications round-trip without re-evaluating.
 * @param changes typed diff entries (safe display targets, no raw query strings) for review.
 */
data class PendingUserscriptUpdate(
    val availableVersion: String?,
    val source: String,
    val detectedAtEpochMs: Long,
    val access: ScriptAccessLevel,
    val changes: List<ScriptPermissionChange>,
) {
    /** True exactly when applying this pending update still needs the user's approval. */
    val approvalRequired: Boolean get() = access == ScriptAccessLevel.WIDER_ACCESS
}

/**
 * Persisted installed userscript (domain model). [approvedSnapshot] is the canonical permission
 * baseline that update diffs compare against; it is stored twice: serialized in
 * `userscripts.approvedSnapshotJson` (authoritative, decoded by [UserscriptSnapshotCodec]) and
 * projected into `userscript_permissions` rows for querying/display.
 *
 * `source` is always the approved source (never the pending candidate). Raw page URLs, cookies
 * and tokens are never stored here.
 */
data class UserscriptRecord(
    val id: String,
    val name: String,
    val namespace: String?,
    val version: String?,
    val description: String?,
    val author: String?,
    val source: String,
    val runAt: UserscriptRunAt,
    val noFrames: Boolean,
    val enabled: Boolean,
    val installedAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val lastUpdateCheckEpochMs: Long?,
    val approvedVersion: String?,
    val approvedAtEpochMs: Long,
    val updateUrl: String?,
    val downloadUrl: String?,
    val approvedSnapshot: ScriptPermissionSnapshot,
    /**
     * True when the stored `approvedSnapshotJson` could not be decoded. The record then carries
     * an empty baseline, so any update is classified as wider access (fail closed).
     */
    val approvedSnapshotCorrupt: Boolean = false,
    val pendingUpdate: PendingUserscriptUpdate? = null,
) {
    /** True when the script declares an update source (`@updateURL` or `@downloadURL`). */
    val hasUpdateSource: Boolean get() = updateUrl != null || downloadUrl != null

    /** True when the script is paused (add-on disabled). */
    val isPaused: Boolean get() = !enabled

    /** True when a wider-access update awaits explicit approval. */
    val hasPendingUpdate: Boolean get() = pendingUpdate != null
}

/** One stored userscript log line. The message is already redacted by the engine (W14-03). */
data class UserscriptLogEntry(
    val id: Long,
    val scriptId: String,
    val timestampEpochMs: Long,
    val level: UserscriptLogLevel,
    val message: String,
)

/** Request to append a log line. The store enforces caps only; redaction is the caller's job. */
data class UserscriptLogAppendRequest(
    val scriptId: String,
    val timestampEpochMs: Long,
    val level: UserscriptLogLevel,
    val message: String,
)

enum class UserscriptLogRejectReason {
    INVALID_SCRIPT_ID,
    UNKNOWN_SCRIPT,
    EMPTY_MESSAGE,
}

/** Result of [UserscriptStore.appendLog]. */
sealed interface UserscriptLogAppendResult {
    data class Stored(val entry: UserscriptLogEntry) : UserscriptLogAppendResult
    data class Rejected(val reason: UserscriptLogRejectReason) : UserscriptLogAppendResult
}

/** Request to install (or reinstall over the same id) a userscript source. */
data class UserscriptInstallRequest(
    val id: String,
    val source: String,
    val atEpochMs: Long,
    val enabled: Boolean = true,
)

enum class UserscriptInstallRejectReason {
    INVALID_ID,
    ID_TOO_LONG,
    TOO_MANY_SCRIPTS,
}

/** Result of [UserscriptStore.install]. Malformed sources are never stored. */
sealed interface UserscriptInstallResult {
    data class Installed(val record: UserscriptRecord) : UserscriptInstallResult
    data class Malformed(val errors: List<UserscriptParseError>) : UserscriptInstallResult
    data class Rejected(val reason: UserscriptInstallRejectReason) : UserscriptInstallResult
}

/** Generic mutation result for disable/enable/discard operations. */
sealed interface UserscriptMutationResult {
    data class Updated(val record: UserscriptRecord) : UserscriptMutationResult
    object NotFound : UserscriptMutationResult
}

/**
 * Result of [UserscriptStore.applyUpdate].
 *
 * - [Applied]: SAME_ACCESS or REDUCED_ACCESS; source/version/snapshot refreshed immediately.
 * - [PendingApproval]: WIDER_ACCESS; candidate stored as [UserscriptRecord.pendingUpdate] and the
 *   approved row is unchanged until [UserscriptStore.approvePendingUpdate] is called.
 * - [RejectedMalformed]: a source header failed validation; nothing but the check timestamp changed.
 * - [RejectedTooLarge]: the downloaded source exceeded the update size bound.
 */
sealed interface UserscriptUpdateOutcome {
    data class Applied(
        val record: UserscriptRecord,
        val diff: ScriptPermissionDiff,
        val access: ScriptAccessLevel,
    ) : UserscriptUpdateOutcome

    data class PendingApproval(
        val record: UserscriptRecord,
        val diff: ScriptPermissionDiff,
    ) : UserscriptUpdateOutcome

    data class RejectedMalformed(
        val side: ScriptManifestSide,
        val errors: List<UserscriptParseError>,
    ) : UserscriptUpdateOutcome

    data class RejectedTooLarge(val utf8Bytes: Long) : UserscriptUpdateOutcome

    object NotFound : UserscriptUpdateOutcome
}

/** Result of [UserscriptStore.approvePendingUpdate]. */
sealed interface UserscriptApprovalOutcome {
    data class Approved(val record: UserscriptRecord) : UserscriptApprovalOutcome
    data class Malformed(val errors: List<UserscriptParseError>) : UserscriptApprovalOutcome
    object NothingPending : UserscriptApprovalOutcome
    object NotFound : UserscriptApprovalOutcome
}
