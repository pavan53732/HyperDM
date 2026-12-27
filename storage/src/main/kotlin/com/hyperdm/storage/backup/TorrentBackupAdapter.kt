package com.hyperdm.storage.backup

import com.hyperdm.downloads.torrent.TorrentAutoSavePolicy
import com.hyperdm.downloads.torrent.TorrentBoundaryPriorityPolicy
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TorrentFileEntry
import com.hyperdm.downloads.torrent.TorrentInfoHash
import com.hyperdm.downloads.torrent.TorrentJobState
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TorrentPathPolicy
import com.hyperdm.downloads.torrent.TorrentPriority
import com.hyperdm.downloads.torrent.TrackerConfig
import com.hyperdm.downloads.torrent.TrackerSource
import com.hyperdm.storage.torrent.TorrentJobPolicy
import com.hyperdm.storage.torrent.TorrentJobRepository
import java.util.Base64

/**
 * Deterministic, versioned export and import of torrent jobs for HyperDM backups
 * (catalog 2.10.2 export torrents in backup + duplicate detection on import, 2.18.6 backup
 * contents include torrent exports).
 *
 * Pure Kotlin/JVM: no Android class, no Room entity and no database write happens inside the
 * codec. The adapter serialises [TorrentJobState], [TorrentJobPolicy] and the raw `.torrent`
 * bytes (base64 with size and SHA-256 content hash) with [BackupJson]; on restore it
 * validates every entry, decodes the `.torrent` bytes with [TorrentMetainfoDecoder], proves
 * the torrent's own info hash matches the entry, checks file sizes/piece geometry against
 * the decoded metainfo, plans a merge against existing jobs using
 * [TorrentInfoHash.overlaps] (v1 / v2 / hybrid), and applies the plan through
 * [TorrentJobRepository].
 *
 * Secret hygiene: tracker URLs and torrent bytes are persisted in the payload because a
 * restored job must re-announce and a restore consumer may re-save the `.torrent` file, but
 * they are never logged, never put into error messages, and every payload / plan / item /
 * error `toString()` prints only counts and canonical info hashes.
 */
object TorrentBackupFormat {
    const val SCHEMA = "hyperdm.torrent-backup"
    const val FORMAT_VERSION = 1

    /** Upper bound for one `.torrent` file stored in a backup (8 MiB). */
    const val MAX_TORRENT_FILE_BYTES = 8 * 1024 * 1024

    /** Upper bound for the number of job entries in a backup payload. */
    const val MAX_ENTRIES = 5_000

    const val MAX_FILES_PER_ENTRY = 100_000
    const val MAX_TRACKERS_PER_ENTRY = 4_096

    internal const val MAX_TORRENT_BASE64_LENGTH: Long =
        ((MAX_TORRENT_FILE_BYTES.toLong() + 2L) / 3L) * 4L
}

/** Typed failure reasons. None of their names or messages ever carry raw bytes or URLs. */
enum class TorrentBackupErrorCode {
    MALFORMED_JSON,
    UNSUPPORTED_VERSION,
    TOO_MANY_ENTRIES,
    MALFORMED_ENTRY,
    INVALID_INFO_HASH,
    INVALID_FIELD,
    INVALID_POLICY,
    INVALID_TORRENT_BASE64,
    TORRENT_TOO_LARGE,
    TORRENT_SIZE_MISMATCH,
    TORRENT_HASH_MISMATCH,
    TORRENT_DECODE_FAILED,
    INFO_HASH_MISMATCH,
    TORRENT_METADATA_MISMATCH,
    DUPLICATE_IN_BACKUP,
    ALREADY_EXISTS,
    CONFLICT_EXISTING,
}

/**
 * Typed format/validation exception. [message] is always a fixed description (field name,
 * limit or rule) and never embeds input values, tracker URLs or torrent bytes.
 */
class TorrentBackupFormatException(
    val code: TorrentBackupErrorCode,
    message: String,
) : IllegalArgumentException(message) {
    override fun toString(): String = "TorrentBackupFormatException(code=${code.name}, message=$message)"
}

/** One serialised torrent job: full state, per-job policy and optional raw `.torrent` bytes. */
data class TorrentBackupEntry(
    /** Position in the original backup entries array; derived, never a JSON field. */
    val entryIndex: Int = 0,
    val state: TorrentJobState,
    val policy: TorrentJobPolicy = TorrentJobPolicy.DEFAULT,
    val torrentFileBase64: String? = null,
    val torrentFileSizeBytes: Long? = null,
    val torrentFileSha256: String? = null,
) {
    /** Strict base64 decode of [torrentFileBase64]; null when the entry carries no `.torrent` bytes. */
    fun decodeTorrentFile(): ByteArray? {
        val encoded = torrentFileBase64 ?: return null
        return try {
            Base64.getDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            throw TorrentBackupFormatException(
                TorrentBackupErrorCode.INVALID_TORRENT_BASE64,
                "Torrent file is not valid base64.",
            )
        }
    }

    override fun toString(): String =
        "TorrentBackupEntry(entryIndex=$entryIndex, infoHash=${state.infoHash.canonicalKey}, " +
            "status=${state.status.name}, files=${state.files.size}, trackers=${state.trackers.size}, " +
            "hasTorrentFile=${torrentFileBase64 != null})"
}

/** An entry the decoder rejected structurally; carries no raw values. */
data class TorrentBackupRejectedEntry(
    val entryIndex: Int,
    val code: TorrentBackupErrorCode,
    val detail: String,
) {
    override fun toString(): String =
        "TorrentBackupRejectedEntry(entryIndex=$entryIndex, code=${code.name}, detail=$detail)"
}

/** Versioned torrent backup document. */
data class TorrentBackupPayload(
    val formatVersion: Int = TorrentBackupFormat.FORMAT_VERSION,
    val exportedAtEpochMs: Long,
    val entries: List<TorrentBackupEntry>,
    /** Entries rejected while decoding; they are reported on restore and never re-exported. */
    val rejectedEntries: List<TorrentBackupRejectedEntry> = emptyList(),
) {
    fun toJsonString(): String = TorrentBackupAdapter.encodeJson(this)

    override fun toString(): String =
        "TorrentBackupPayload(formatVersion=$formatVersion, exportedAtEpochMs=$exportedAtEpochMs, " +
            "entries=${entries.size}, rejectedEntries=${rejectedEntries.size})"
}

/** Input for export: one job snapshot, its policy and optional raw `.torrent` bytes. */
class TorrentBackupSource(
    val state: TorrentJobState,
    val policy: TorrentJobPolicy = TorrentJobPolicy.DEFAULT,
    val torrentBytes: ByteArray? = null,
) {
    override fun toString(): String =
        "TorrentBackupSource(infoHash=${state.infoHash.canonicalKey}, hasTorrentBytes=${torrentBytes != null})"
}

/** How restore treats an incoming entry that overlaps an existing job by v1/v2 info hash. */
enum class TorrentBackupMergeMode {
    /** Add entries whose info hash does not overlap any existing job; skip overlaps. */
    SKIP_EXISTING,

    /** Import overlaps, replacing the existing overlapping job(s). */
    REPLACE_EXISTING,

    /** Report overlaps as typed conflicts and apply nothing at all. */
    FAIL_ON_CONFLICT,
}

enum class TorrentBackupItemOutcome {
    /** Valid and planned/applied for upsert through [TorrentJobRepository.upsert]. */
    IMPORTED,

    /** Overlaps an existing job and [TorrentBackupMergeMode.SKIP_EXISTING] was selected. */
    SKIPPED_EXISTING,

    /** Overlaps an earlier entry in the same backup (2.10.2 duplicate detection). */
    SKIPPED_DUPLICATE_IN_BACKUP,

    /** Overlaps an existing job in [TorrentBackupMergeMode.FAIL_ON_CONFLICT]. */
    CONFLICT_EXISTING,

    /** Malformed, oversized, tampered or metadata-inconsistent entry. */
    REJECTED,
}

/**
 * Validated job ready to upsert. [equals]/[hashCode] compare [torrentBytes] by content so
 * restores in tests and callers can compare decoded bytes directly.
 */
data class TorrentBackupImport(
    val state: TorrentJobState,
    val policy: TorrentJobPolicy,
    val torrentBytes: ByteArray?,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TorrentBackupImport) return false
        return state == other.state &&
            policy == other.policy &&
            torrentBytes.contentEquals(other.torrentBytes)
    }

    override fun hashCode(): Int {
        var result = state.hashCode()
        result = 31 * result + policy.hashCode()
        result = 31 * result + torrentBytes.contentHashCode()
        return result
    }

    override fun toString(): String =
        "TorrentBackupImport(infoHash=${state.infoHash.canonicalKey}, hasTorrentBytes=${torrentBytes != null})"
}

data class TorrentBackupRestoreItem(
    val entryIndex: Int,
    val outcome: TorrentBackupItemOutcome,
    val reason: TorrentBackupErrorCode? = null,
    val detail: String? = null,
    val infoHash: TorrentInfoHash? = null,
    val jobId: String? = null,
    val imported: TorrentBackupImport? = null,
    /** Existing overlapping jobs to delete before upserting, for REPLACE_EXISTING. */
    val replacesExisting: List<TorrentInfoHash> = emptyList(),
) {
    override fun toString(): String =
        "TorrentBackupRestoreItem(entryIndex=$entryIndex, outcome=${outcome.name}, " +
            "reason=${reason?.name}, infoHash=${infoHash?.canonicalKey}, replacesExisting=${replacesExisting.size})"
}

/** Pure merge plan computed from a payload and the current repository snapshot. */
data class TorrentBackupRestorePlan(
    val mode: TorrentBackupMergeMode,
    val exportedAtEpochMs: Long,
    val items: List<TorrentBackupRestoreItem>,
) {
    val imports: List<TorrentBackupImport> get() = items.mapNotNull { it.imported }

    val totalCount: Int get() = items.size
    val importedCount: Int get() = items.count { it.outcome == TorrentBackupItemOutcome.IMPORTED }
    val replacedCount: Int
        get() = items.count {
            it.outcome == TorrentBackupItemOutcome.IMPORTED && it.replacesExisting.isNotEmpty()
        }
    val alreadyExistingCount: Int
        get() = items.count { it.outcome == TorrentBackupItemOutcome.SKIPPED_EXISTING }
    val duplicateInBackupCount: Int
        get() = items.count { it.outcome == TorrentBackupItemOutcome.SKIPPED_DUPLICATE_IN_BACKUP }
    val skippedCount: Int get() = alreadyExistingCount + duplicateInBackupCount
    val rejectedCount: Int get() = items.count { it.outcome == TorrentBackupItemOutcome.REJECTED }
    val conflictCount: Int get() = items.count { it.outcome == TorrentBackupItemOutcome.CONFLICT_EXISTING }
    val hasConflicts: Boolean get() = conflictCount > 0

    /** False when applying the plan would violate FAIL_ON_CONFLICT; nothing must be written. */
    val isApplicable: Boolean get() = !hasConflicts

    /** True only when every entry was imported without skips, rejections or conflicts (2.18.12). */
    val isFullSuccess: Boolean get() = isApplicable && rejectedCount == 0 && skippedCount == 0
    val incomplete: Boolean get() = !isFullSuccess

    override fun toString(): String =
        "TorrentBackupRestorePlan(mode=${mode.name}, total=$totalCount, imported=$importedCount, " +
            "replaced=$replacedCount, skipped=$skippedCount, rejected=$rejectedCount, conflicts=$conflictCount)"
}

data class TorrentBackupRestoreResult(
    val plan: TorrentBackupRestorePlan,
    val applied: Boolean,
) {
    val isFullSuccess: Boolean get() = applied && plan.isFullSuccess
    val incomplete: Boolean get() = !isFullSuccess

    override fun toString(): String =
        "TorrentBackupRestoreResult(applied=$applied, plan=$plan)"
}

object TorrentBackupAdapter {

    private val TOP_LEVEL_KEYS = setOf("schema", "formatVersion", "exportedAtEpochMs", "entries")
    private val ENTRY_KEYS = setOf(
        "jobId", "infoHash", "displayName", "status", "saveDirectory",
        "totalBytes", "downloadedBytes", "uploadedBytes", "pieceCount", "pieceSizeBytes",
        "downloadRateBytesPerSec", "uploadRateBytesPerSec", "peerCount", "seedCount",
        "error", "addedAt", "updatedAt", "policy", "files", "trackers", "torrentFile",
    )
    private val INFO_HASH_KEYS = setOf("v1", "v2")
    private val ERROR_KEYS = setOf("code", "message", "retryable")
    private val POLICY_KEYS = setOf("boundaryPriority", "autoSave")
    private val BOUNDARY_KEYS = setOf(
        "prioritizeFirstPiece", "prioritizeLastPiece", "boundaryPieceCount", "priority",
    )
    private val AUTO_SAVE_KEYS = setOf("enabled", "folderUri")
    private val FILE_KEYS = setOf("index", "path", "sizeBytes", "downloadedBytes", "priority")
    private val TRACKER_KEYS = setOf("url", "tier", "enabled", "source")
    private val TORRENT_FILE_KEYS = setOf("encoding", "sizeBytes", "sha256", "base64")

    private val SHA256_HEX = Regex("^[0-9a-f]{64}$")

    // ---------------------------------------------------------------- export

    /**
     * Builds a deterministic payload from [sources]: entries are ordered by canonical info
     * hash and job id, files by index, trackers in stored order and JSON keys in a fixed
     * order. Sources whose info hashes overlap each other are rejected with
     * [TorrentBackupErrorCode.DUPLICATE_IN_BACKUP] because 2.10.2 forbids duplicate jobs.
     */
    fun export(sources: List<TorrentBackupSource>, exportedAtEpochMs: Long): TorrentBackupPayload {
        if (sources.size > TorrentBackupFormat.MAX_ENTRIES) {
            throw TorrentBackupFormatException(
                TorrentBackupErrorCode.TOO_MANY_ENTRIES,
                "Torrent backup has more than ${TorrentBackupFormat.MAX_ENTRIES} entries.",
            )
        }
        val sorted = sources.sortedWith(
            compareBy<TorrentBackupSource>({ it.state.infoHash.canonicalKey }, { it.state.id }),
        )
        val acceptedHashes = ArrayList<TorrentInfoHash>(sorted.size)
        val entries = sorted.mapIndexed { index, source ->
            val infoHash = source.state.infoHash
            if (acceptedHashes.any { it.overlaps(infoHash) }) {
                throw TorrentBackupFormatException(
                    TorrentBackupErrorCode.DUPLICATE_IN_BACKUP,
                    "Torrent backup contains entries with overlapping info hashes.",
                )
            }
            acceptedHashes += infoHash
            val bytes = source.torrentBytes
            if (bytes == null) {
                TorrentBackupEntry(
                    entryIndex = index,
                    state = source.state,
                    policy = source.policy,
                )
            } else {
                if (bytes.size > TorrentBackupFormat.MAX_TORRENT_FILE_BYTES) {
                    throw TorrentBackupFormatException(
                        TorrentBackupErrorCode.TORRENT_TOO_LARGE,
                        "Torrent file is larger than the backup limit.",
                    )
                }
                verifyTorrentBytes(source.state, bytes)
                TorrentBackupEntry(
                    entryIndex = index,
                    state = source.state,
                    policy = source.policy,
                    torrentFileBase64 = Base64.getEncoder().encodeToString(bytes),
                    torrentFileSizeBytes = bytes.size.toLong(),
                    torrentFileSha256 = sha256Hex(bytes),
                )
            }
        }
        return TorrentBackupPayload(
            formatVersion = TorrentBackupFormat.FORMAT_VERSION,
            exportedAtEpochMs = exportedAtEpochMs,
            entries = entries,
        )
    }

    /** Export guard: provided `.torrent` bytes must decode and carry the job's info hash. */
    private fun verifyTorrentBytes(state: TorrentJobState, bytes: ByteArray) {
        val metainfo = try {
            TorrentMetainfoDecoder.decode(bytes)
        } catch (failure: TorrentMetainfoException) {
            throw TorrentBackupFormatException(
                failure.reason,
                failure.message ?: "Torrent metainfo could not be decoded.",
            )
        }
        val infoHash = state.infoHash
        val matchesV1 = infoHash.v1 == null || infoHash.v1 == metainfo.infoHash.v1
        val matchesV2 = infoHash.v2 == null || infoHash.v2 == metainfo.infoHash.v2
        if (!matchesV1 || !matchesV2) {
            throw TorrentBackupFormatException(
                TorrentBackupErrorCode.INFO_HASH_MISMATCH,
                "Torrent file info hash does not match the job.",
            )
        }
    }

    fun exportJson(sources: List<TorrentBackupSource>, exportedAtEpochMs: Long): String =
        export(sources, exportedAtEpochMs).toJsonString()

    /**
     * Reads every job and its policy from [repository] and builds a payload. [torrentBytesProvider]
     * supplies the raw `.torrent` bytes per job (e.g. from auto-saved files or the engine); it runs
     * outside the codec so no platform file API is needed here.
     */
    suspend fun exportFromRepository(
        repository: TorrentJobRepository,
        exportedAtEpochMs: Long,
        torrentBytesProvider: suspend (TorrentJobState) -> ByteArray? = { null },
    ): TorrentBackupPayload {
        val states = repository.getAll()
        val sources = states.map { state ->
            val policy = repository.getPolicy(state.infoHash) ?: TorrentJobPolicy.DEFAULT
            TorrentBackupSource(state, policy, torrentBytesProvider(state))
        }
        return export(sources, exportedAtEpochMs)
    }

    // ---------------------------------------------------------------- decode

    internal fun encodeJson(payload: TorrentBackupPayload): String {
        val root = linkedMapOf<String, Any?>(
            "schema" to TorrentBackupFormat.SCHEMA,
            "formatVersion" to payload.formatVersion,
            "exportedAtEpochMs" to payload.exportedAtEpochMs,
            "entries" to payload.entries
                .sortedBy { it.entryIndex }
                .map { entry -> encodeEntry(entry) },
        )
        return BackupJson.stringify(root)
    }

    private fun encodeEntry(entry: TorrentBackupEntry): Map<String, Any?> {
        val state = entry.state
        val policy = entry.policy
        return linkedMapOf(
            "jobId" to state.id,
            "infoHash" to linkedMapOf("v1" to state.infoHash.v1, "v2" to state.infoHash.v2),
            "displayName" to state.displayName,
            "status" to state.status.name,
            "saveDirectory" to state.saveDirectory,
            "totalBytes" to state.totalBytes,
            "downloadedBytes" to state.downloadedBytes,
            "uploadedBytes" to state.uploadedBytes,
            "pieceCount" to state.pieceCount,
            "pieceSizeBytes" to state.pieceSizeBytes,
            "downloadRateBytesPerSec" to state.downloadRateBytesPerSec,
            "uploadRateBytesPerSec" to state.uploadRateBytesPerSec,
            "peerCount" to state.peerCount,
            "seedCount" to state.seedCount,
            "error" to state.error?.let { error ->
                linkedMapOf(
                    "code" to error.code.name,
                    "message" to error.message,
                    "retryable" to error.retryable,
                )
            },
            "addedAt" to state.addedAt,
            "updatedAt" to state.updatedAt,
            "policy" to linkedMapOf(
                "boundaryPriority" to linkedMapOf(
                    "prioritizeFirstPiece" to policy.boundaryPriority.prioritizeFirstPiece,
                    "prioritizeLastPiece" to policy.boundaryPriority.prioritizeLastPiece,
                    "boundaryPieceCount" to policy.boundaryPriority.boundaryPieceCount,
                    "priority" to policy.boundaryPriority.priority.name,
                ),
                "autoSave" to linkedMapOf(
                    "enabled" to policy.autoSave.enabled,
                    "folderUri" to policy.autoSave.folderUri,
                ),
            ),
            "files" to state.files.sortedBy { it.index }.map { file ->
                linkedMapOf(
                    "index" to file.index,
                    "path" to file.path,
                    "sizeBytes" to file.sizeBytes,
                    "downloadedBytes" to file.downloadedBytes,
                    "priority" to file.priority.name,
                )
            },
            "trackers" to state.trackers.map { tracker ->
                linkedMapOf(
                    "url" to tracker.url,
                    "tier" to tracker.tier,
                    "enabled" to tracker.enabled,
                    "source" to tracker.source.name,
                )
            },
            "torrentFile" to if (entry.torrentFileBase64 == null) {
                null
            } else {
                linkedMapOf(
                    "encoding" to "base64",
                    "sizeBytes" to entry.torrentFileSizeBytes,
                    "sha256" to entry.torrentFileSha256,
                    "base64" to entry.torrentFileBase64,
                )
            },
        )
    }

    /**
     * Strictly parses a torrent backup document. Document-level problems throw
     * [TorrentBackupFormatException]; problems confined to one entry are recorded in
     * [TorrentBackupPayload.rejectedEntries] so valid entries still restore (2.18.12) and
     * surface as typed [TorrentBackupItemOutcome.REJECTED] items in [planRestore].
     */
    fun decode(json: String): TorrentBackupPayload {
        val parsed = try {
            BackupJson.parse(json)
        } catch (_: BackupJson.ParseException) {
            throw TorrentBackupFormatException(TorrentBackupErrorCode.MALFORMED_JSON, "Torrent backup is not valid JSON.")
        }
        val root = asJsonObject(parsed)
            ?: throw TorrentBackupFormatException(TorrentBackupErrorCode.MALFORMED_JSON, "Torrent backup root must be an object.")
        if (root.keys != TOP_LEVEL_KEYS) {
            throw TorrentBackupFormatException(
                TorrentBackupErrorCode.MALFORMED_JSON,
                "Torrent backup has missing or unexpected top-level fields.",
            )
        }
        val schema = root["schema"] as? String
            ?: throw TorrentBackupFormatException(TorrentBackupErrorCode.MALFORMED_JSON, "Torrent backup schema is missing.")
        if (schema != TorrentBackupFormat.SCHEMA) {
            throw TorrentBackupFormatException(
                TorrentBackupErrorCode.UNSUPPORTED_VERSION,
                "Unsupported torrent backup schema.",
            )
        }
        val versionValue = root["formatVersion"] as? Long
            ?: throw TorrentBackupFormatException(
                TorrentBackupErrorCode.MALFORMED_JSON,
                "Torrent backup formatVersion is missing.",
            )
        if (versionValue != TorrentBackupFormat.FORMAT_VERSION.toLong()) {
            throw TorrentBackupFormatException(
                TorrentBackupErrorCode.UNSUPPORTED_VERSION,
                "Unsupported torrent backup version.",
            )
        }
        val exportedAt = root["exportedAtEpochMs"] as? Long
            ?: throw TorrentBackupFormatException(
                TorrentBackupErrorCode.MALFORMED_JSON,
                "Torrent backup exportedAtEpochMs is missing.",
            )
        if (exportedAt < 0L) {
            throw TorrentBackupFormatException(
                TorrentBackupErrorCode.MALFORMED_JSON,
                "Torrent backup exportedAtEpochMs must not be negative.",
            )
        }
        val rawEntries = root["entries"] as? List<*>
            ?: throw TorrentBackupFormatException(
                TorrentBackupErrorCode.MALFORMED_JSON,
                "Torrent backup entries must be an array.",
            )
        if (rawEntries.size > TorrentBackupFormat.MAX_ENTRIES) {
            throw TorrentBackupFormatException(
                TorrentBackupErrorCode.TOO_MANY_ENTRIES,
                "Torrent backup has more than ${TorrentBackupFormat.MAX_ENTRIES} entries.",
            )
        }

        val entries = ArrayList<TorrentBackupEntry>(rawEntries.size)
        val rejected = ArrayList<TorrentBackupRejectedEntry>()
        rawEntries.forEachIndexed { index, raw ->
            val map = asJsonObject(raw)
                ?: throw TorrentBackupFormatException(
                    TorrentBackupErrorCode.MALFORMED_JSON,
                    "Torrent backup entry must be an object.",
                )
            when (val result = parseEntry(index, map)) {
                is EntryParseResult.Parsed -> entries += result.entry
                is EntryParseResult.Rejected -> rejected += result.rejected
            }
        }
        return TorrentBackupPayload(
            formatVersion = TorrentBackupFormat.FORMAT_VERSION,
            exportedAtEpochMs = exportedAt,
            entries = entries,
            rejectedEntries = rejected,
        )
    }

    // ---------------------------------------------------------------- restore planning

    fun planRestore(
        json: String,
        existingJobs: List<TorrentJobState>,
        mode: TorrentBackupMergeMode = TorrentBackupMergeMode.SKIP_EXISTING,
    ): TorrentBackupRestorePlan = planRestore(decode(json), existingJobs, mode)

    /**
     * Validates every entry and plans the merge against [existingJobs] without touching any
     * repository. Overlap follows [TorrentInfoHash.overlaps] so a hybrid entry conflicts with
     * both v1-only and v2-only existing jobs (2.10.2). A second entry overlapping an earlier
     * valid entry in the same backup is skipped as [TorrentBackupItemOutcome.SKIPPED_DUPLICATE_IN_BACKUP].
     */
    fun planRestore(
        payload: TorrentBackupPayload,
        existingJobs: List<TorrentJobState>,
        mode: TorrentBackupMergeMode = TorrentBackupMergeMode.SKIP_EXISTING,
    ): TorrentBackupRestorePlan {
        val items = ArrayList<TorrentBackupRestoreItem>(
            payload.entries.size + payload.rejectedEntries.size,
        )
        for (rejected in payload.rejectedEntries) {
            items += TorrentBackupRestoreItem(
                entryIndex = rejected.entryIndex,
                outcome = TorrentBackupItemOutcome.REJECTED,
                reason = rejected.code,
                detail = rejected.detail,
            )
        }
        val acceptedHashes = ArrayList<TorrentInfoHash>(payload.entries.size)
        for (entry in payload.entries) {
            val infoHash = entry.state.infoHash
            when (val validation = validateEntry(entry)) {
                is EntryValidation.Invalid -> {
                    items += TorrentBackupRestoreItem(
                        entryIndex = entry.entryIndex,
                        outcome = TorrentBackupItemOutcome.REJECTED,
                        reason = validation.code,
                        detail = validation.detail,
                        infoHash = infoHash,
                        jobId = entry.state.id,
                    )
                }
                is EntryValidation.Valid -> {
                    if (acceptedHashes.any { it.overlaps(infoHash) }) {
                        items += TorrentBackupRestoreItem(
                            entryIndex = entry.entryIndex,
                            outcome = TorrentBackupItemOutcome.SKIPPED_DUPLICATE_IN_BACKUP,
                            reason = TorrentBackupErrorCode.DUPLICATE_IN_BACKUP,
                            detail = "Another entry in this backup has an overlapping info hash.",
                            infoHash = infoHash,
                            jobId = entry.state.id,
                        )
                        continue
                    }
                    val overlapping = existingJobs.filter { it.infoHash.overlaps(infoHash) }
                    val imported = TorrentBackupImport(
                        state = validation.state,
                        policy = validation.policy,
                        torrentBytes = validation.torrentBytes,
                    )
                    when {
                        overlapping.isEmpty() -> {
                            acceptedHashes += infoHash
                            items += TorrentBackupRestoreItem(
                                entryIndex = entry.entryIndex,
                                outcome = TorrentBackupItemOutcome.IMPORTED,
                                infoHash = infoHash,
                                jobId = entry.state.id,
                                imported = imported,
                            )
                        }
                        mode == TorrentBackupMergeMode.SKIP_EXISTING -> {
                            items += TorrentBackupRestoreItem(
                                entryIndex = entry.entryIndex,
                                outcome = TorrentBackupItemOutcome.SKIPPED_EXISTING,
                                reason = TorrentBackupErrorCode.ALREADY_EXISTS,
                                detail = "A job with an overlapping info hash already exists.",
                                infoHash = infoHash,
                                jobId = overlapping.first().id,
                            )
                        }
                        mode == TorrentBackupMergeMode.FAIL_ON_CONFLICT -> {
                            items += TorrentBackupRestoreItem(
                                entryIndex = entry.entryIndex,
                                outcome = TorrentBackupItemOutcome.CONFLICT_EXISTING,
                                reason = TorrentBackupErrorCode.CONFLICT_EXISTING,
                                detail = "A job with an overlapping info hash already exists.",
                                infoHash = infoHash,
                                jobId = overlapping.first().id,
                            )
                        }
                        mode == TorrentBackupMergeMode.REPLACE_EXISTING -> {
                            acceptedHashes += infoHash
                            items += TorrentBackupRestoreItem(
                                entryIndex = entry.entryIndex,
                                outcome = TorrentBackupItemOutcome.IMPORTED,
                                infoHash = infoHash,
                                jobId = entry.state.id,
                                imported = imported,
                                replacesExisting = overlapping.map { it.infoHash },
                            )
                        }
                    }
                }
            }
        }
        return TorrentBackupRestorePlan(
            mode = mode,
            exportedAtEpochMs = payload.exportedAtEpochMs,
            items = items.sortedBy { it.entryIndex },
        )
    }

    // ---------------------------------------------------------------- restore apply

    /**
     * Applies [plan] through [repository]: overlapping jobs replaced by REPLACE_EXISTING are
     * deleted first, then every imported entry is upserted with its policy. Returns false
     * without writing anything when the plan is not applicable (FAIL_ON_CONFLICT overlaps).
     */
    suspend fun applyRestore(
        plan: TorrentBackupRestorePlan,
        repository: TorrentJobRepository,
    ): Boolean {
        if (!plan.isApplicable) return false
        for (item in plan.items) {
            val imported = item.imported ?: continue
            if (item.outcome != TorrentBackupItemOutcome.IMPORTED) continue
            for (hash in item.replacesExisting) repository.delete(hash)
            repository.upsert(imported.state, imported.policy)
        }
        return true
    }

    /** Reads existing jobs, plans the merge and applies it through [repository]. */
    suspend fun restore(
        payload: TorrentBackupPayload,
        repository: TorrentJobRepository,
        mode: TorrentBackupMergeMode = TorrentBackupMergeMode.SKIP_EXISTING,
    ): TorrentBackupRestoreResult {
        val plan = planRestore(payload, repository.getAll(), mode)
        val applied = applyRestore(plan, repository)
        return TorrentBackupRestoreResult(plan = plan, applied = applied)
    }

    suspend fun restoreFromJson(
        json: String,
        repository: TorrentJobRepository,
        mode: TorrentBackupMergeMode = TorrentBackupMergeMode.SKIP_EXISTING,
    ): TorrentBackupRestoreResult = restore(decode(json), repository, mode)

    // ---------------------------------------------------------------- entry parsing

    private sealed interface EntryParseResult {
        class Parsed(val entry: TorrentBackupEntry) : EntryParseResult
        class Rejected(val rejected: TorrentBackupRejectedEntry) : EntryParseResult
    }

    private class EntryReject(
        val code: TorrentBackupErrorCode,
        val detail: String,
    ) : Exception(detail)

    private fun reject(code: TorrentBackupErrorCode, detail: String): Nothing =
        throw EntryReject(code, detail)

    private fun parseEntry(index: Int, map: Map<String, Any?>): EntryParseResult {
        return try {
            EntryParseResult.Parsed(parseEntryOrThrow(index, map))
        } catch (reject: EntryReject) {
            EntryParseResult.Rejected(TorrentBackupRejectedEntry(index, reject.code, reject.detail))
        }
    }

    private fun parseEntryOrThrow(index: Int, map: Map<String, Any?>): TorrentBackupEntry {
        if (map.keys != ENTRY_KEYS) {
            reject(TorrentBackupErrorCode.MALFORMED_ENTRY, "Torrent entry has missing or unexpected fields.")
        }

        val jobId = (map["jobId"] as? String)?.takeIf { it.isNotBlank() }
            ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'jobId' must be a non-blank string.")

        val infoHash = parseInfoHash(map["infoHash"])

        val displayName = (map["displayName"] as? String)?.takeIf { it.isNotBlank() }
            ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'displayName' must be a non-blank string.")

        val statusName = map["status"] as? String
            ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'status' must be a string.")
        val status = try {
            TorrentJobStatus.valueOf(statusName)
        } catch (_: IllegalArgumentException) {
            reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'status' is not a known torrent status.")
        }

        val saveDirectory = when (val raw = map["saveDirectory"]) {
            null -> null
            is String -> {
                if (raw.isBlank()) {
                    reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'saveDirectory' must not be blank.")
                }
                raw
            }
            else -> reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'saveDirectory' must be a string or null.")
        }

        val totalBytes = requireNonNegativeLong(map, "totalBytes")
        val downloadedBytes = requireNonNegativeLong(map, "downloadedBytes")
        val uploadedBytes = requireNonNegativeLong(map, "uploadedBytes")
        val pieceCount = requireNonNegativeInt(map, "pieceCount")
        val pieceSizeBytes = requireNonNegativeLong(map, "pieceSizeBytes")
        val downloadRate = requireNonNegativeLong(map, "downloadRateBytesPerSec")
        val uploadRate = requireNonNegativeLong(map, "uploadRateBytesPerSec")
        val peerCount = requireNonNegativeInt(map, "peerCount")
        val seedCount = requireNonNegativeInt(map, "seedCount")
        val addedAt = requireLong(map, "addedAt")
        val updatedAt = requireLong(map, "updatedAt")

        val error = parseError(map["error"])
        val policy = parsePolicy(map["policy"])
        val files = parseFiles(map["files"])
        val trackers = parseTrackers(map["trackers"])
        val torrentFile = parseTorrentFile(map["torrentFile"])

        val state = try {
            TorrentJobState(
                id = jobId,
                infoHash = infoHash,
                displayName = displayName,
                status = status,
                saveDirectory = saveDirectory,
                totalBytes = totalBytes,
                downloadedBytes = downloadedBytes,
                uploadedBytes = uploadedBytes,
                pieceCount = pieceCount,
                pieceSizeBytes = pieceSizeBytes,
                files = files,
                trackers = trackers,
                downloadRateBytesPerSec = downloadRate,
                uploadRateBytesPerSec = uploadRate,
                peerCount = peerCount,
                seedCount = seedCount,
                error = error,
                addedAt = addedAt,
                updatedAt = updatedAt,
            )
        } catch (_: IllegalArgumentException) {
            reject(TorrentBackupErrorCode.INVALID_FIELD, "Torrent entry fields are inconsistent.")
        }

        return TorrentBackupEntry(
            entryIndex = index,
            state = state,
            policy = policy,
            torrentFileBase64 = torrentFile?.base64,
            torrentFileSizeBytes = torrentFile?.sizeBytes,
            torrentFileSha256 = torrentFile?.sha256,
        )
    }

    private class ParsedTorrentFile(
        val sizeBytes: Long,
        val sha256: String,
        val base64: String,
    )

    private fun parseInfoHash(value: Any?): TorrentInfoHash {
        val obj = asJsonObject(value)
            ?: reject(TorrentBackupErrorCode.INVALID_INFO_HASH, "Field 'infoHash' must be an object.")
        if (obj.keys != INFO_HASH_KEYS) {
            reject(TorrentBackupErrorCode.INVALID_INFO_HASH, "Field 'infoHash' has missing or unexpected fields.")
        }
        val v1 = when (val raw = obj["v1"]) {
            null -> null
            is String -> raw
            else -> reject(TorrentBackupErrorCode.INVALID_INFO_HASH, "Field 'infoHash.v1' must be a string or null.")
        }
        val v2 = when (val raw = obj["v2"]) {
            null -> null
            is String -> raw
            else -> reject(TorrentBackupErrorCode.INVALID_INFO_HASH, "Field 'infoHash.v2' must be a string or null.")
        }
        if (v1 == null && v2 == null) {
            reject(TorrentBackupErrorCode.INVALID_INFO_HASH, "Field 'infoHash' must carry a v1 or v2 hash.")
        }
        return TorrentInfoHash.of(v1, v2)
            ?: reject(TorrentBackupErrorCode.INVALID_INFO_HASH, "Field 'infoHash' is not a canonical info hash.")
    }

    private fun parseError(value: Any?): TorrentError? {
        if (value == null) return null
        val obj = asJsonObject(value)
            ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'error' must be an object or null.")
        if (obj.keys != ERROR_KEYS) {
            reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'error' has missing or unexpected fields.")
        }
        val codeName = obj["code"] as? String
            ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'error.code' must be a string.")
        val code = try {
            TorrentErrorCode.valueOf(codeName)
        } catch (_: IllegalArgumentException) {
            reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'error.code' is not a known torrent error.")
        }
        val message = (obj["message"] as? String)?.takeIf { it.isNotBlank() }
            ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'error.message' must be a non-blank string.")
        val retryable = obj["retryable"] as? Boolean
            ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'error.retryable' must be a boolean.")
        return TorrentError(code = code, message = message, retryable = retryable)
    }

    private fun parsePolicy(value: Any?): TorrentJobPolicy {
        val obj = asJsonObject(value)
            ?: reject(TorrentBackupErrorCode.INVALID_POLICY, "Field 'policy' must be an object.")
        if (obj.keys != POLICY_KEYS) {
            reject(TorrentBackupErrorCode.INVALID_POLICY, "Field 'policy' has missing or unexpected fields.")
        }
        val boundary = asJsonObject(obj["boundaryPriority"])
            ?: reject(TorrentBackupErrorCode.INVALID_POLICY, "Field 'policy.boundaryPriority' must be an object.")
        if (boundary.keys != BOUNDARY_KEYS) {
            reject(
                TorrentBackupErrorCode.INVALID_POLICY,
                "Field 'policy.boundaryPriority' has missing or unexpected fields.",
            )
        }
        val first = boundary["prioritizeFirstPiece"] as? Boolean
            ?: reject(TorrentBackupErrorCode.INVALID_POLICY, "Field 'boundaryPriority.prioritizeFirstPiece' must be a boolean.")
        val last = boundary["prioritizeLastPiece"] as? Boolean
            ?: reject(TorrentBackupErrorCode.INVALID_POLICY, "Field 'boundaryPriority.prioritizeLastPiece' must be a boolean.")
        val count = requireNonNegativeInt(boundary, "boundaryPieceCount")
        val priorityName = boundary["priority"] as? String
            ?: reject(TorrentBackupErrorCode.INVALID_POLICY, "Field 'boundaryPriority.priority' must be a string.")
        val priority = try {
            TorrentPriority.valueOf(priorityName)
        } catch (_: IllegalArgumentException) {
            reject(TorrentBackupErrorCode.INVALID_POLICY, "Field 'boundaryPriority.priority' is not a known priority.")
        }
        val boundaryPolicy = try {
            TorrentBoundaryPriorityPolicy(
                prioritizeFirstPiece = first,
                prioritizeLastPiece = last,
                boundaryPieceCount = count,
                priority = priority,
            )
        } catch (_: IllegalArgumentException) {
            reject(TorrentBackupErrorCode.INVALID_POLICY, "Boundary priority policy is not valid.")
        }

        val autoSaveObj = asJsonObject(obj["autoSave"])
            ?: reject(TorrentBackupErrorCode.INVALID_POLICY, "Field 'policy.autoSave' must be an object.")
        if (autoSaveObj.keys != AUTO_SAVE_KEYS) {
            reject(TorrentBackupErrorCode.INVALID_POLICY, "Field 'policy.autoSave' has missing or unexpected fields.")
        }
        val enabled = autoSaveObj["enabled"] as? Boolean
            ?: reject(TorrentBackupErrorCode.INVALID_POLICY, "Field 'autoSave.enabled' must be a boolean.")
        val folderUri = when (val raw = autoSaveObj["folderUri"]) {
            null -> null
            is String -> raw
            else -> reject(TorrentBackupErrorCode.INVALID_POLICY, "Field 'autoSave.folderUri' must be a string or null.")
        }
        val autoSave = try {
            TorrentAutoSavePolicy(enabled = enabled, folderUri = folderUri)
        } catch (_: IllegalArgumentException) {
            reject(TorrentBackupErrorCode.INVALID_POLICY, "Auto-save policy is not valid.")
        }
        return TorrentJobPolicy(boundaryPriority = boundaryPolicy, autoSave = autoSave)
    }

    private fun parseFiles(value: Any?): List<TorrentFileEntry> {
        val list = value as? List<*>
            ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'files' must be an array.")
        if (list.size > TorrentBackupFormat.MAX_FILES_PER_ENTRY) {
            reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'files' has too many entries.")
        }
        return list.map { raw ->
            val obj = asJsonObject(raw)
                ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Each file entry must be an object.")
            if (obj.keys != FILE_KEYS) {
                reject(TorrentBackupErrorCode.INVALID_FIELD, "A file entry has missing or unexpected fields.")
            }
            val fileIndex = requireNonNegativeInt(obj, "index")
            val path = obj["path"] as? String
                ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'path' must be a string.")
            if (!TorrentPathPolicy.isSafeRelative(path)) {
                reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'path' is not a safe relative torrent path.")
            }
            val sizeBytes = requireNonNegativeLong(obj, "sizeBytes")
            val downloadedBytes = requireNonNegativeLong(obj, "downloadedBytes")
            val priorityName = obj["priority"] as? String
                ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'priority' must be a string.")
            val priority = try {
                TorrentPriority.valueOf(priorityName)
            } catch (_: IllegalArgumentException) {
                reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'priority' is not a known priority.")
            }
            try {
                TorrentFileEntry(
                    index = fileIndex,
                    path = path,
                    sizeBytes = sizeBytes,
                    downloadedBytes = downloadedBytes,
                    priority = priority,
                )
            } catch (_: IllegalArgumentException) {
                reject(TorrentBackupErrorCode.INVALID_FIELD, "A file entry is not valid.")
            }
        }
    }

    private fun parseTrackers(value: Any?): List<TrackerConfig> {
        val list = value as? List<*>
            ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'trackers' must be an array.")
        if (list.size > TorrentBackupFormat.MAX_TRACKERS_PER_ENTRY) {
            reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'trackers' has too many entries.")
        }
        return list.map { raw ->
            val obj = asJsonObject(raw)
                ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Each tracker entry must be an object.")
            if (obj.keys != TRACKER_KEYS) {
                reject(TorrentBackupErrorCode.INVALID_FIELD, "A tracker entry has missing or unexpected fields.")
            }
            val url = obj["url"] as? String
                ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'url' must be a string.")
            if (url.isBlank() || url != url.trim()) {
                reject(TorrentBackupErrorCode.INVALID_FIELD, "A tracker URL is not valid.")
            }
            val tier = requireNonNegativeInt(obj, "tier")
            val enabled = obj["enabled"] as? Boolean
                ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'enabled' must be a boolean.")
            val sourceName = obj["source"] as? String
                ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'source' must be a string.")
            val source = try {
                TrackerSource.valueOf(sourceName)
            } catch (_: IllegalArgumentException) {
                reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'source' is not a known tracker source.")
            }
            try {
                TrackerConfig(url = url, tier = tier, enabled = enabled, source = source)
            } catch (_: IllegalArgumentException) {
                reject(TorrentBackupErrorCode.INVALID_FIELD, "A tracker URL is not supported.")
            }
        }
    }

    private fun parseTorrentFile(value: Any?): ParsedTorrentFile? {
        if (value == null) return null
        val obj = asJsonObject(value)
            ?: reject(TorrentBackupErrorCode.MALFORMED_ENTRY, "Field 'torrentFile' must be an object or null.")
        if (obj.keys != TORRENT_FILE_KEYS) {
            reject(TorrentBackupErrorCode.MALFORMED_ENTRY, "Field 'torrentFile' has missing or unexpected fields.")
        }
        val encoding = obj["encoding"] as? String
            ?: reject(TorrentBackupErrorCode.MALFORMED_ENTRY, "Field 'torrentFile.encoding' must be a string.")
        if (encoding != "base64") {
            reject(TorrentBackupErrorCode.MALFORMED_ENTRY, "Field 'torrentFile.encoding' must be base64.")
        }
        val sizeBytes = (obj["sizeBytes"] as? Long)
            ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'torrentFile.sizeBytes' must be an integer.")
        if (sizeBytes < 0L) {
            reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'torrentFile.sizeBytes' must not be negative.")
        }
        val sha256 = obj["sha256"] as? String
            ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'torrentFile.sha256' must be a string.")
        if (!SHA256_HEX.matches(sha256)) {
            reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'torrentFile.sha256' is not a lowercase SHA-256 hex digest.")
        }
        val base64 = obj["base64"] as? String
            ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field 'torrentFile.base64' must be a string.")
        if (sizeBytes > TorrentBackupFormat.MAX_TORRENT_FILE_BYTES ||
            base64.length.toLong() > TorrentBackupFormat.MAX_TORRENT_BASE64_LENGTH
        ) {
            reject(TorrentBackupErrorCode.TORRENT_TOO_LARGE, "Torrent file exceeds the backup size limit.")
        }
        return ParsedTorrentFile(sizeBytes = sizeBytes, sha256 = sha256, base64 = base64)
    }

    private fun requireLong(obj: Map<String, Any?>, key: String): Long =
        obj[key] as? Long
            ?: reject(TorrentBackupErrorCode.INVALID_FIELD, "Field '$key' must be an integer.")

    private fun requireNonNegativeLong(obj: Map<String, Any?>, key: String): Long {
        val value = requireLong(obj, key)
        if (value < 0L) {
            reject(TorrentBackupErrorCode.INVALID_FIELD, "Field '$key' must not be negative.")
        }
        return value
    }

    private fun requireNonNegativeInt(obj: Map<String, Any?>, key: String): Int {
        val value = requireLong(obj, key)
        if (value < 0L || value > Int.MAX_VALUE.toLong()) {
            reject(TorrentBackupErrorCode.INVALID_FIELD, "Field '$key' must be a non-negative 32-bit integer.")
        }
        return value.toInt()
    }

    private fun asJsonObject(value: Any?): Map<String, Any?>? {
        val map = value as? Map<*, *> ?: return null
        val result = LinkedHashMap<String, Any?>(map.size)
        for ((key, item) in map) {
            if (key !is String) return null
            result[key] = item
        }
        return result
    }

    // ---------------------------------------------------------------- entry validation

    private sealed interface EntryValidation {
        class Valid(
            val state: TorrentJobState,
            val policy: TorrentJobPolicy,
            val torrentBytes: ByteArray?,
        ) : EntryValidation

        class Invalid(
            val code: TorrentBackupErrorCode,
            val detail: String,
        ) : EntryValidation
    }

    /**
     * Verifies the optional `.torrent` bytes of an entry: base64 decodes strictly, size and
     * SHA-256 match the declared values, the torrent's own info hash matches the job's info
     * hash, piece geometry matches and every file path/size matches the decoded metainfo.
     * Entries without `.torrent` bytes (e.g. a magnet job whose metadata was never fetched)
     * are accepted as metadata-only imports.
     */
    private fun validateEntry(entry: TorrentBackupEntry): EntryValidation {
        val encoded = entry.torrentFileBase64
        if (encoded == null) {
            if (entry.torrentFileSizeBytes != null || entry.torrentFileSha256 != null) {
                return EntryValidation.Invalid(
                    TorrentBackupErrorCode.INVALID_FIELD,
                    "Torrent file metadata is incomplete.",
                )
            }
            return EntryValidation.Valid(entry.state, entry.policy, torrentBytes = null)
        }
        val declaredSize = entry.torrentFileSizeBytes
            ?: return EntryValidation.Invalid(
                TorrentBackupErrorCode.INVALID_FIELD,
                "Torrent file metadata is incomplete.",
            )
        val declaredSha = entry.torrentFileSha256
            ?: return EntryValidation.Invalid(
                TorrentBackupErrorCode.INVALID_FIELD,
                "Torrent file metadata is incomplete.",
            )
        if (declaredSize < 0L || declaredSize > TorrentBackupFormat.MAX_TORRENT_FILE_BYTES ||
            encoded.length.toLong() > TorrentBackupFormat.MAX_TORRENT_BASE64_LENGTH
        ) {
            return EntryValidation.Invalid(
                TorrentBackupErrorCode.TORRENT_TOO_LARGE,
                "Torrent file exceeds the backup size limit.",
            )
        }
        val bytes = try {
            Base64.getDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            return EntryValidation.Invalid(
                TorrentBackupErrorCode.INVALID_TORRENT_BASE64,
                "Torrent file is not valid base64.",
            )
        }
        if (bytes.isEmpty()) {
            return EntryValidation.Invalid(
                TorrentBackupErrorCode.TORRENT_DECODE_FAILED,
                "Torrent file is empty.",
            )
        }
        if (bytes.size.toLong() != declaredSize) {
            return EntryValidation.Invalid(
                TorrentBackupErrorCode.TORRENT_SIZE_MISMATCH,
                "Torrent file size does not match its declared size.",
            )
        }
        if (sha256Hex(bytes) != declaredSha) {
            return EntryValidation.Invalid(
                TorrentBackupErrorCode.TORRENT_HASH_MISMATCH,
                "Torrent file content hash does not match.",
            )
        }
        val metainfo = try {
            TorrentMetainfoDecoder.decode(bytes)
        } catch (exception: TorrentMetainfoException) {
            return EntryValidation.Invalid(
                exception.reason,
                exception.message ?: "Torrent metainfo could not be decoded.",
            )
        }

        val infoHash = entry.state.infoHash
        val matchesV1 = infoHash.v1 == null || infoHash.v1 == metainfo.infoHash.v1
        val matchesV2 = infoHash.v2 == null || infoHash.v2 == metainfo.infoHash.v2
        if (!matchesV1 || !matchesV2) {
            return EntryValidation.Invalid(
                TorrentBackupErrorCode.INFO_HASH_MISMATCH,
                "Torrent file info hash does not match the job.",
            )
        }

        if (entry.state.pieceSizeBytes != metainfo.pieceSizeBytes) {
            return EntryValidation.Invalid(
                TorrentBackupErrorCode.TORRENT_METADATA_MISMATCH,
                "Torrent piece size does not match the torrent file.",
            )
        }
        if (entry.state.pieceCount != metainfo.pieceCount) {
            return EntryValidation.Invalid(
                TorrentBackupErrorCode.TORRENT_METADATA_MISMATCH,
                "Torrent piece count does not match the torrent file.",
            )
        }
        if (entry.state.totalBytes > metainfo.totalLengthBytes) {
            return EntryValidation.Invalid(
                TorrentBackupErrorCode.TORRENT_METADATA_MISMATCH,
                "Torrent total size exceeds the decoded torrent length.",
            )
        }
        if (entry.state.files.isNotEmpty()) {
            val decodedByPath = HashMap<String, Long>(metainfo.files.size)
            for (file in metainfo.files) decodedByPath[file.path] = file.sizeBytes
            val entryByPath = HashMap<String, Long>(entry.state.files.size)
            var selectedTotal = 0L
            for (file in entry.state.files) {
                if (entryByPath.put(file.path, file.sizeBytes) != null) {
                    return EntryValidation.Invalid(
                        TorrentBackupErrorCode.TORRENT_METADATA_MISMATCH,
                        "Torrent file list repeats a path.",
                    )
                }
                if (file.isSelected) {
                    selectedTotal = try {
                        Math.addExact(selectedTotal, file.sizeBytes)
                    } catch (_: ArithmeticException) {
                        return EntryValidation.Invalid(
                            TorrentBackupErrorCode.TORRENT_METADATA_MISMATCH,
                            "Torrent selected size overflows.",
                        )
                    }
                }
            }
            if (entryByPath != decodedByPath) {
                return EntryValidation.Invalid(
                    TorrentBackupErrorCode.TORRENT_METADATA_MISMATCH,
                    "Torrent file list does not match the torrent file.",
                )
            }
            if (entry.state.totalBytes != selectedTotal) {
                return EntryValidation.Invalid(
                    TorrentBackupErrorCode.TORRENT_METADATA_MISMATCH,
                    "Torrent total size does not match the selected files.",
                )
            }
        }
        return EntryValidation.Valid(entry.state, entry.policy, bytes)
    }
}
