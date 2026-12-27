package com.hyperdm.app.features.userscripts

import com.hyperdm.browser.userscript.ScriptPermissionSnapshot
import com.hyperdm.browser.userscript.UserscriptLogLevel as RuntimeLogLevel
import com.hyperdm.browser.userscript.UserscriptRedactor
import com.hyperdm.core.userscript.UserscriptManifest
import com.hyperdm.storage.userscript.UserscriptRecord
import java.security.MessageDigest
import java.util.Locale

/**
 * Pure presentation mapping between W14-01/02/03/04 models and the manager UI models.
 *
 * All permission tokens shown to the user pass through [UserscriptRedactor.redact], so URL
 * queries, fragments and long opaque tokens never reach the install review state.
 */
internal object UserscriptPresentation {

    private val RUNTIME_ID = Regex("^[A-Za-z0-9._-]{1,64}$")

    /**
     * Derives a stable, runtime-compatible script id from the manifest's namespace and name.
     *
     * The id matches `UserscriptRuntimeLimits.SCRIPT_ID_REGEX` (used by W14-03) and
     * `UserscriptStorageLimits.MAX_SCRIPT_ID_LENGTH` (W14-04): deterministic for the same
     * namespace+name so a duplicate install is detected, and independent of the source body.
     */
    fun deriveScriptId(manifest: UserscriptManifest): String {
        val key = buildString {
            manifest.namespace?.let { append(it) }
            append('\u0000')
            append(manifest.name)
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val hex = digest.take(6).joinToString("") { byte ->
            String.format(Locale.ROOT, "%02x", byte.toInt() and 0xFF)
        }
        val slug = manifest.name.lowercase(Locale.ROOT)
            .map { ch -> if (ch in 'a'..'z' || ch in '0'..'9') ch else '-' }
            .joinToString("")
            .trim('-')
            .replace(Regex("-+"), "-")
            .take(40)
            .trim('-')
        val id = if (slug.isEmpty()) "us-$hex" else "us-$slug-$hex"
        val bounded = id.take(64)
        require(RUNTIME_ID.matches(bounded)) { "derived userscript id is not runtime-compatible" }
        return bounded
    }

    /** Redacts a permission token for display (URL query/fragment, tokens, e-mails). */
    fun displayToken(raw: String): String = UserscriptRedactor.redact(raw)

    /** Parsed-manifest permission listing in a fixed, user-friendly category order. */
    fun permissionGroups(manifest: UserscriptManifest): List<UserscriptPermissionGroup> =
        permissionGroupsFromSnapshot(ScriptPermissionSnapshot.from(manifest))

    /** Permission listing for an already-canonical snapshot. */
    fun permissionGroupsFromSnapshot(snapshot: ScriptPermissionSnapshot): List<UserscriptPermissionGroup> {
        val groups = ArrayList<UserscriptPermissionGroup>()
        fun add(kind: UserscriptPermissionGroupKind, values: List<String>) {
            if (values.isNotEmpty()) {
                groups += UserscriptPermissionGroup(kind, values.map(::displayToken))
            }
        }
        add(UserscriptPermissionGroupKind.GRANTS, snapshot.grants)
        add(UserscriptPermissionGroupKind.MATCHES, snapshot.matches)
        add(UserscriptPermissionGroupKind.EXCLUDES_MATCH, snapshot.excludeMatches)
        add(UserscriptPermissionGroupKind.INCLUDES, snapshot.includes)
        add(UserscriptPermissionGroupKind.EXCLUDES, snapshot.excludes)
        add(UserscriptPermissionGroupKind.CONNECTS, snapshot.connects)
        add(UserscriptPermissionGroupKind.REQUIRES, snapshot.requires)
        add(UserscriptPermissionGroupKind.RESOURCES, snapshot.resources)
        return groups
    }

    fun installReview(manifest: UserscriptManifest, scriptId: String): UserscriptInstallReview =
        UserscriptInstallReview(
            scriptId = scriptId,
            name = manifest.name,
            namespace = manifest.namespace,
            version = manifest.version,
            description = manifest.description,
            author = manifest.author,
            runAt = manifest.runAt,
            noFrames = manifest.noFrames,
            grantMode = manifest.grants.mode,
            permissionGroups = permissionGroups(manifest),
            hasUpdateUrl = manifest.updateUrl != null,
            hasDownloadUrl = manifest.downloadUrl != null,
        )

    fun summary(record: UserscriptRecord): UserscriptSummary = UserscriptSummary(
        id = record.id,
        name = record.name,
        version = record.version,
        description = record.description,
        author = record.author,
        runAt = record.runAt,
        enabled = record.enabled,
        approvedVersion = record.approvedVersion,
        approvedAtEpochMs = record.approvedAtEpochMs,
        installedAtEpochMs = record.installedAtEpochMs,
        updatedAtEpochMs = record.updatedAtEpochMs,
        lastUpdateCheckEpochMs = record.lastUpdateCheckEpochMs,
        hasUpdateSource = record.hasUpdateSource,
        hasPendingUpdate = record.hasPendingUpdate,
        pendingUpdateVersion = record.pendingUpdate?.availableVersion,
        pendingUpdateDetectedAtEpochMs = record.pendingUpdate?.detectedAtEpochMs,
        pendingApprovalRequired = record.pendingUpdate?.approvalRequired == true,
        pendingChanges = record.pendingUpdate?.changes ?: emptyList(),
    )

    /** Builds the wider-access review from a list summary carrying a pending update. */
    fun updateReview(summary: UserscriptSummary): UserscriptUpdateReview = UserscriptUpdateReview(
        scriptId = summary.id,
        name = summary.name,
        approvedVersion = summary.approvedVersion ?: summary.version,
        availableVersion = summary.pendingUpdateVersion,
        approvedAtEpochMs = summary.approvedAtEpochMs,
        detectedAtEpochMs = summary.pendingUpdateDetectedAtEpochMs ?: 0L,
        approvalRequired = summary.pendingApprovalRequired,
        changes = summary.pendingChanges,
    )

    /** Builds the wider-access review from a record's stored pending update, or null. */
    fun updateReview(record: UserscriptRecord): UserscriptUpdateReview? {
        val pending = record.pendingUpdate ?: return null
        return UserscriptUpdateReview(
            scriptId = record.id,
            name = record.name,
            approvedVersion = record.approvedVersion ?: record.version,
            availableVersion = pending.availableVersion,
            approvedAtEpochMs = record.approvedAtEpochMs,
            detectedAtEpochMs = pending.detectedAtEpochMs,
            approvalRequired = pending.approvalRequired,
            changes = pending.changes,
        )
    }

    /** Maps one W14-03 log entry (already redacted by the buffer) to a display line. */
    fun logLine(entry: com.hyperdm.browser.userscript.UserscriptLogEntry): UserscriptLogLine =
        UserscriptLogLine(
            sequence = entry.seq,
            level = entry.level.toUiLogLevel(),
            message = entry.message,
            truncated = entry.truncated,
        )

    fun RuntimeLogLevel.toUiLogLevel(): UserscriptUiLogLevel = when (this) {
        RuntimeLogLevel.DEBUG -> UserscriptUiLogLevel.DEBUG
        RuntimeLogLevel.INFO, RuntimeLogLevel.LOG -> UserscriptUiLogLevel.INFO
        RuntimeLogLevel.WARN -> UserscriptUiLogLevel.WARN
        RuntimeLogLevel.ERROR -> UserscriptUiLogLevel.ERROR
    }
}
