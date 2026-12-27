package com.hyperdm.storage.userscript

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Installed userscript row (`userscripts`).
 *
 * Column notes:
 * - `id`: caller-supplied stable identifier (≤ [UserscriptStorageLimits.MAX_SCRIPT_ID_LENGTH]).
 * - `name`, `namespace`, `version`, `description`, `author`: metadata from the approved source.
 * - `source`: the approved script source, bounded by
 *   [com.hyperdm.core.userscript.UserscriptLimits.MAX_SCRIPT_BYTES] on install/update.
 * - `runAt`: [com.hyperdm.core.userscript.UserscriptRunAt.id] of the approved source.
 * - `noFrames`: `@noframes` flag of the approved source.
 * - `enabled`: false while the add-on is paused (catalog 2.14.8).
 * - `installedAtEpochMs`: first install time (preserved across reinstalls of the same id).
 * - `updatedAtEpochMs`: time the approved source last changed (install, auto-applied update or
 *   approved pending update). Also the update-check cadence anchor when no check ran yet.
 * - `lastUpdateCheckEpochMs`: last update check attempt (nullable; never checked yet).
 * - `approvedVersion`, `approvedAtEpochMs`: version/timestamp of the user-approved baseline.
 * - `updateUrl`, `downloadUrl`: validated `@updateURL` / `@downloadURL` of the approved source.
 * - `approvedSnapshotJson`: [UserscriptSnapshotCodec] serialization of the approved
 *   `ScriptPermissionSnapshot` (authoritative baseline; no raw page URLs or tokens).
 * - `pendingUpdateJson`: [UserscriptPendingUpdateCodec] serialization of a wider-access update
 *   awaiting approval, or null. Never applied automatically.
 */
@Entity(tableName = "userscripts")
data class UserscriptEntity(
    @PrimaryKey val id: String,
    val name: String,
    val namespace: String?,
    val version: String?,
    val description: String?,
    val author: String?,
    val source: String,
    val runAt: String,
    val noFrames: Boolean,
    val enabled: Boolean,
    val installedAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val lastUpdateCheckEpochMs: Long?,
    val approvedVersion: String?,
    val approvedAtEpochMs: Long,
    val updateUrl: String?,
    val downloadUrl: String?,
    val approvedSnapshotJson: String,
    val pendingUpdateJson: String?,
)

/**
 * Normalised projection of a script's approved permission baseline
 * (`userscript_permissions`): one row per canonical token, keyed by
 * (`scriptId`, `category`, `position`).
 *
 * The authoritative copy is `userscripts.approvedSnapshotJson`; these rows are rewritten from
 * the same [ScriptPermissionSnapshot] on every script mutation (install, auto-applied update,
 * approved pending update) and removed with the script. `category` is a
 * [UserscriptPermissionCategory] name; `value` is the canonical token exactly as stored in the
 * snapshot (query strings inside patterns/URLs are part of the canonical value for exact diffing
 * and are redacted by W14-02 whenever a change is displayed).
 */
@Entity(
    tableName = "userscript_permissions",
    primaryKeys = ["scriptId", "category", "position"],
)
data class UserscriptPermissionEntity(
    val scriptId: String,
    val category: String,
    val position: Int,
    val value: String,
)

/**
 * Bounded userscript log ring (`userscript_logs`).
 *
 * Rows are keyed by an autoincrement `id` so insertion order is the ring order; the newest
 * [UserscriptStorageLimits.MAX_LOGS_PER_SCRIPT] rows per script and
 * [UserscriptStorageLimits.MAX_LOGS_TOTAL] rows overall are kept. `message` is bounded to
 * [UserscriptStorageLimits.MAX_LOG_MESSAGE_LENGTH] characters and is stored as given — callers
 * (W14-03 runtime) must redact URLs/tokens before appending. No page URL column exists.
 */
@Entity(
    tableName = "userscript_logs",
    indices = [Index(name = "index_userscript_logs_scriptId", value = ["scriptId"])],
)
data class UserscriptLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val scriptId: String,
    val timestampEpochMs: Long,
    val level: String,
    val message: String,
)
