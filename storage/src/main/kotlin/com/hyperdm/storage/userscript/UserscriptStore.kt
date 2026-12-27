package com.hyperdm.storage.userscript

import com.hyperdm.browser.userscript.ScriptAccessLevel
import com.hyperdm.browser.userscript.ScriptManifestSide
import com.hyperdm.browser.userscript.ScriptPermissionDiff
import com.hyperdm.browser.userscript.ScriptPermissionDiffResult
import com.hyperdm.browser.userscript.ScriptPermissionSnapshot
import com.hyperdm.core.userscript.UserscriptHeaderParser
import com.hyperdm.core.userscript.UserscriptLimits
import com.hyperdm.core.userscript.UserscriptManifest
import com.hyperdm.core.userscript.UserscriptParseResult
import com.hyperdm.core.userscript.UserscriptRunAt

/**
 * Persistent userscript manager contract (catalog 2.14.4, 2.14.8, 2.14.12).
 *
 * Owns installed scripts, their approved permission baseline (`userscript_permissions` mirror of
 * `userscripts.approvedSnapshotJson`), pending wider-access updates and the bounded
 * `userscript_logs` ring. It performs no network I/O and no script execution; update fetching is
 * [UserscriptUpdateFetcher] and execution/log redaction is the W14-03 runtime's job.
 *
 * Update policy (2.14.4): [applyUpdate] diffs the downloaded source against the approved source
 * through W14-02's [ScriptPermissionDiff.evaluateUpdate]. SAME_ACCESS/REDUCED_ACCESS apply
 * immediately; WIDER_ACCESS is stored as [UserscriptRecord.pendingUpdate] and never applied until
 * [approvePendingUpdate] is called explicitly.
 */
interface UserscriptStore {

    /**
     * Installs (or reinstalls over the same id) [request]'s source. The source is parsed with
     * W14-01's [UserscriptHeaderParser]; a malformed header returns
     * [UserscriptInstallResult.Malformed] and stores nothing. A reinstall keeps the original
     * `installedAtEpochMs`, replaces the approved source/snapshot and drops any pending update.
     */
    suspend fun install(request: UserscriptInstallRequest): UserscriptInstallResult

    suspend fun get(id: String): UserscriptRecord?

    /** All installed scripts, ordered by name (case-insensitive) then id. */
    suspend fun list(): List<UserscriptRecord>

    suspend fun count(): Int

    /** Enables or pauses the script ([enabled] false = paused). */
    suspend fun setEnabled(id: String, enabled: Boolean): UserscriptMutationResult

    /** Removes a script with its permission rows and logs. Returns false when the id is unknown. */
    suspend fun remove(id: String): Boolean

    /** Clear-with-browsing-data: scripts, permissions and logs, atomically. */
    suspend fun clearAllWithData()

    /** The normalised permission rows for [id] (category, position, value), in canonical order. */
    suspend fun permissionsFor(id: String): List<UserscriptPermissionEntity>

    /**
     * Applies a downloaded candidate source for the script [id]: auto-applies SAME_ACCESS and
     * REDUCED_ACCESS, stores WIDER_ACCESS as a pending update, rejects malformed or oversized
     * candidates. In every outcome the script's `lastUpdateCheckEpochMs` becomes [atEpochMs]
     * (when the script exists).
     */
    suspend fun applyUpdate(id: String, downloadedSource: String, atEpochMs: Long): UserscriptUpdateOutcome

    /**
     * Explicitly approves the stored pending update (WIDER_ACCESS): the candidate becomes the
     * approved source and its snapshot replaces the approved baseline.
     */
    suspend fun approvePendingUpdate(id: String, atEpochMs: Long): UserscriptApprovalOutcome

    /** Drops a stored pending update without applying it. */
    suspend fun discardPendingUpdate(id: String): UserscriptMutationResult

    /** Records an update-check attempt at [checkedAtEpochMs]. Returns false when the id is unknown. */
    suspend fun recordUpdateCheck(id: String, checkedAtEpochMs: Long): Boolean

    /**
     * Appends a log line for an installed script, enforcing [UserscriptStorageLimits] caps
     * (message truncation to [UserscriptStorageLimits.MAX_LOG_MESSAGE_LENGTH], ring trimming to
     * [UserscriptStorageLimits.MAX_LOGS_PER_SCRIPT] per script and
     * [UserscriptStorageLimits.MAX_LOGS_TOTAL] overall). The caller must redact URLs/tokens first.
     */
    suspend fun appendLog(request: UserscriptLogAppendRequest): UserscriptLogAppendResult

    /** Newest-first log lines for [scriptId], at most [limit] (clamped to the per-script cap). */
    suspend fun logs(scriptId: String, limit: Int = UserscriptStorageLimits.MAX_LOGS_PER_SCRIPT): List<UserscriptLogEntry>

    suspend fun clearLogs(scriptId: String)
}

/**
 * Room-backed [UserscriptStore] over [UserscriptDao].
 *
 * Pure domain logic (parse, diff, canonicalise, encode, bound) lives here so JVM tests with a
 * fake [UserscriptDao] exercise the exact production behaviour. On device the DAO's
 * `@Transaction` methods execute the composite writes atomically.
 */
class RoomUserscriptStore(private val dao: UserscriptDao) : UserscriptStore {

    override suspend fun install(request: UserscriptInstallRequest): UserscriptInstallResult {
        when (validateId(request.id)) {
            IdIssue.BLANK_OR_CONTROL -> return UserscriptInstallResult.Rejected(UserscriptInstallRejectReason.INVALID_ID)
            IdIssue.TOO_LONG -> return UserscriptInstallResult.Rejected(UserscriptInstallRejectReason.ID_TOO_LONG)
            IdIssue.OK -> Unit
        }
        val manifest = when (val parsed = UserscriptHeaderParser.parse(request.source)) {
            is UserscriptParseResult.Failure -> return UserscriptInstallResult.Malformed(parsed.errors)
            is UserscriptParseResult.Success -> parsed.manifest
        }
        val existing = dao.get(request.id)?.toRecord()
        if (existing == null && dao.countScripts() >= UserscriptStorageLimits.MAX_INSTALLED_SCRIPTS) {
            return UserscriptInstallResult.Rejected(UserscriptInstallRejectReason.TOO_MANY_SCRIPTS)
        }
        val snapshot = canonicalSnapshot(manifest)
        val record = UserscriptRecord(
            id = request.id,
            name = manifest.name,
            namespace = manifest.namespace,
            version = manifest.version,
            description = manifest.description,
            author = manifest.author,
            source = request.source,
            runAt = manifest.runAt,
            noFrames = manifest.noFrames,
            enabled = request.enabled,
            installedAtEpochMs = existing?.installedAtEpochMs ?: request.atEpochMs,
            updatedAtEpochMs = request.atEpochMs,
            lastUpdateCheckEpochMs = null,
            approvedVersion = manifest.version,
            approvedAtEpochMs = request.atEpochMs,
            updateUrl = manifest.updateUrl,
            downloadUrl = manifest.downloadUrl,
            approvedSnapshot = snapshot,
            pendingUpdate = null,
        )
        persist(record)
        return UserscriptInstallResult.Installed(record)
    }

    override suspend fun get(id: String): UserscriptRecord? {
        val entity = dao.get(id) ?: return null
        return entity.toRecord()
    }

    override suspend fun list(): List<UserscriptRecord> =
        dao.listAll().mapNotNull { entity -> entity.toRecord() }

    override suspend fun count(): Int = dao.countScripts()

    override suspend fun setEnabled(id: String, enabled: Boolean): UserscriptMutationResult {
        if (dao.setEnabled(id, enabled) == 0) return UserscriptMutationResult.NotFound
        val record = get(id) ?: return UserscriptMutationResult.NotFound
        return UserscriptMutationResult.Updated(record)
    }

    override suspend fun remove(id: String): Boolean = dao.deleteScriptWithData(id) > 0

    override suspend fun clearAllWithData() = dao.clearAllWithData()

    override suspend fun permissionsFor(id: String): List<UserscriptPermissionEntity> = dao.permissionsFor(id)

    override suspend fun applyUpdate(
        id: String,
        downloadedSource: String,
        atEpochMs: Long,
    ): UserscriptUpdateOutcome {
        val existing = get(id) ?: return UserscriptUpdateOutcome.NotFound
        val size = UserscriptUpdateEvaluator.utf8ByteLength(downloadedSource)
        if (size > UserscriptLimits.MAX_SCRIPT_BYTES) {
            recordUpdateCheck(id, atEpochMs)
            return UserscriptUpdateOutcome.RejectedTooLarge(size)
        }
        return when (val evaluated = ScriptPermissionDiff.evaluateUpdate(existing.source, downloadedSource)) {
            is ScriptPermissionDiffResult.Malformed -> {
                recordUpdateCheck(id, atEpochMs)
                UserscriptUpdateOutcome.RejectedMalformed(evaluated.side, evaluated.errors)
            }
            is ScriptPermissionDiffResult.Evaluated -> {
                val manifest = parsedManifest(downloadedSource)
                if (manifest == null) {
                    // evaluateUpdate succeeded, so both headers parse; this branch is defensive.
                    recordUpdateCheck(id, atEpochMs)
                    UserscriptUpdateOutcome.RejectedMalformed(ScriptManifestSide.UPDATED, emptyList())
                } else {
                    applyEvaluated(existing, manifest, downloadedSource, evaluated.diff, atEpochMs)
                }
            }
        }
    }

    override suspend fun approvePendingUpdate(id: String, atEpochMs: Long): UserscriptApprovalOutcome {
        val existing = get(id) ?: return UserscriptApprovalOutcome.NotFound
        val pending = existing.pendingUpdate ?: return UserscriptApprovalOutcome.NothingPending
        val manifest = when (val parsed = UserscriptHeaderParser.parse(pending.source)) {
            is UserscriptParseResult.Failure -> return UserscriptApprovalOutcome.Malformed(parsed.errors)
            is UserscriptParseResult.Success -> parsed.manifest
        }
        val approved = existing.approvedCopy(
            manifest = manifest,
            source = pending.source,
            atEpochMs = atEpochMs,
            lastUpdateCheckEpochMs = atEpochMs,
            pendingUpdate = null,
        )
        persist(approved)
        return UserscriptApprovalOutcome.Approved(approved)
    }

    override suspend fun discardPendingUpdate(id: String): UserscriptMutationResult {
        val existing = get(id) ?: return UserscriptMutationResult.NotFound
        if (existing.pendingUpdate == null) return UserscriptMutationResult.Updated(existing)
        val cleared = existing.copy(pendingUpdate = null)
        persist(cleared)
        return UserscriptMutationResult.Updated(cleared)
    }

    override suspend fun recordUpdateCheck(id: String, checkedAtEpochMs: Long): Boolean =
        dao.setLastUpdateCheck(id, checkedAtEpochMs) > 0

    override suspend fun appendLog(request: UserscriptLogAppendRequest): UserscriptLogAppendResult {
        when (validateId(request.scriptId)) {
            IdIssue.OK -> Unit
            else -> return UserscriptLogAppendResult.Rejected(UserscriptLogRejectReason.INVALID_SCRIPT_ID)
        }
        val message = request.message.take(UserscriptStorageLimits.MAX_LOG_MESSAGE_LENGTH)
        if (message.isBlank()) {
            return UserscriptLogAppendResult.Rejected(UserscriptLogRejectReason.EMPTY_MESSAGE)
        }
        if (!dao.exists(request.scriptId)) {
            return UserscriptLogAppendResult.Rejected(UserscriptLogRejectReason.UNKNOWN_SCRIPT)
        }
        val entity = UserscriptLogEntity(
            scriptId = request.scriptId,
            timestampEpochMs = request.timestampEpochMs,
            level = request.level.name,
            message = message,
        )
        val id = dao.insertLogAndTrim(entity, UserscriptStorageLimits.MAX_LOGS_PER_SCRIPT, UserscriptStorageLimits.MAX_LOGS_TOTAL)
        return UserscriptLogAppendResult.Stored(
            UserscriptLogEntry(
                id = id,
                scriptId = request.scriptId,
                timestampEpochMs = request.timestampEpochMs,
                level = request.level,
                message = message,
            ),
        )
    }

    override suspend fun logs(scriptId: String, limit: Int): List<UserscriptLogEntry> {
        val bounded = limit.coerceIn(1, UserscriptStorageLimits.MAX_LOGS_PER_SCRIPT)
        return dao.logsFor(scriptId, bounded).map { entity ->
            UserscriptLogEntry(
                id = entity.id,
                scriptId = entity.scriptId,
                timestampEpochMs = entity.timestampEpochMs,
                level = UserscriptLogLevel.fromName(entity.level),
                message = entity.message,
            )
        }
    }

    override suspend fun clearLogs(scriptId: String) = dao.clearLogsFor(scriptId)

    private suspend fun applyEvaluated(
        existing: UserscriptRecord,
        manifest: UserscriptManifest,
        downloadedSource: String,
        diff: ScriptPermissionDiff,
        atEpochMs: Long,
    ): UserscriptUpdateOutcome {
        if (diff.access == ScriptAccessLevel.WIDER_ACCESS) {
            val pending = PendingUserscriptUpdate(
                availableVersion = manifest.version,
                source = downloadedSource,
                detectedAtEpochMs = atEpochMs,
                access = diff.access,
                changes = diff.changes.take(UserscriptStorageLimits.MAX_PENDING_CHANGES),
            )
            val updated = existing.copy(lastUpdateCheckEpochMs = atEpochMs, pendingUpdate = pending)
            persist(updated)
            return UserscriptUpdateOutcome.PendingApproval(updated, diff)
        }
        val applied = existing.approvedCopy(
            manifest = manifest,
            source = downloadedSource,
            atEpochMs = atEpochMs,
            lastUpdateCheckEpochMs = atEpochMs,
            pendingUpdate = null,
        )
        persist(applied)
        return UserscriptUpdateOutcome.Applied(applied, diff, diff.access)
    }

    /** The approved copy of an existing record after an accepted source change. */
    private fun UserscriptRecord.approvedCopy(
        manifest: UserscriptManifest,
        source: String,
        atEpochMs: Long,
        lastUpdateCheckEpochMs: Long?,
        pendingUpdate: PendingUserscriptUpdate?,
    ): UserscriptRecord = copy(
        name = manifest.name,
        namespace = manifest.namespace,
        version = manifest.version,
        description = manifest.description,
        author = manifest.author,
        source = source,
        runAt = manifest.runAt,
        noFrames = manifest.noFrames,
        updatedAtEpochMs = atEpochMs,
        lastUpdateCheckEpochMs = lastUpdateCheckEpochMs,
        approvedVersion = manifest.version,
        approvedAtEpochMs = atEpochMs,
        updateUrl = manifest.updateUrl,
        downloadUrl = manifest.downloadUrl,
        approvedSnapshot = canonicalSnapshot(manifest),
        approvedSnapshotCorrupt = false,
        pendingUpdate = pendingUpdate,
    )

    private suspend fun persist(record: UserscriptRecord) {
        dao.replaceScript(record.toEntity(), UserscriptPermissionProjection.rows(record.id, record.approvedSnapshot))
    }

    private enum class IdIssue { OK, BLANK_OR_CONTROL, TOO_LONG }

    private fun validateId(id: String): IdIssue = when {
        id.isBlank() || id.any { it.isISOControl() } -> IdIssue.BLANK_OR_CONTROL
        id.length > UserscriptStorageLimits.MAX_SCRIPT_ID_LENGTH -> IdIssue.TOO_LONG
        else -> IdIssue.OK
    }

    private fun canonicalSnapshot(manifest: UserscriptManifest): ScriptPermissionSnapshot =
        UserscriptSnapshotCodec.canonicalize(ScriptPermissionSnapshot.from(manifest))

    private fun parsedManifest(source: String): UserscriptManifest? =
        (UserscriptHeaderParser.parse(source) as? UserscriptParseResult.Success)?.manifest

    private fun UserscriptEntity.toRecord(): UserscriptRecord {
        val snapshot = when (val decoded = UserscriptSnapshotCodec.decode(approvedSnapshotJson)) {
            is UserscriptSnapshotDecodeResult.Decoded -> decoded.snapshot
            is UserscriptSnapshotDecodeResult.Invalid -> null
        }
        val pending = pendingUpdateJson?.let { json ->
            (UserscriptPendingUpdateCodec.decode(json) as? UserscriptPendingUpdateDecodeResult.Decoded)?.update
        }
        return UserscriptRecord(
            id = id,
            name = name,
            namespace = namespace,
            version = version,
            description = description,
            author = author,
            source = source,
            runAt = UserscriptRunAt.fromId(runAt) ?: UserscriptRunAt.DEFAULT,
            noFrames = noFrames,
            enabled = enabled,
            installedAtEpochMs = installedAtEpochMs,
            updatedAtEpochMs = updatedAtEpochMs,
            lastUpdateCheckEpochMs = lastUpdateCheckEpochMs,
            approvedVersion = approvedVersion,
            approvedAtEpochMs = approvedAtEpochMs,
            updateUrl = updateUrl,
            downloadUrl = downloadUrl,
            // A corrupt baseline decodes to an empty snapshot, so any update is classified as
            // WIDER_ACCESS (fail closed) instead of silently comparing against nothing.
            approvedSnapshot = snapshot ?: ScriptPermissionSnapshot(),
            approvedSnapshotCorrupt = snapshot == null,
            pendingUpdate = pending,
        )
    }

    private fun UserscriptRecord.toEntity(): UserscriptEntity = UserscriptEntity(
        id = id,
        name = name,
        namespace = namespace,
        version = version,
        description = description,
        author = author,
        source = source,
        runAt = runAt.id,
        noFrames = noFrames,
        enabled = enabled,
        installedAtEpochMs = installedAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
        lastUpdateCheckEpochMs = lastUpdateCheckEpochMs,
        approvedVersion = approvedVersion,
        approvedAtEpochMs = approvedAtEpochMs,
        updateUrl = updateUrl,
        downloadUrl = downloadUrl,
        approvedSnapshotJson = UserscriptSnapshotCodec.encode(approvedSnapshot),
        pendingUpdateJson = pendingUpdate?.let(UserscriptPendingUpdateCodec::encode),
    )

}

/** Convenience: records in [UserscriptUpdateScheduler] order, most overdue first (never forced). */
suspend fun UserscriptStore.dueForUpdate(
    nowEpochMs: Long,
    force: Boolean = false,
    limit: Int = UserscriptUpdateScheduler.MAX_SCRIPTS_PER_RUN,
): List<UserscriptRecord> = UserscriptUpdateScheduler.dueScripts(list(), nowEpochMs, force, limit)
