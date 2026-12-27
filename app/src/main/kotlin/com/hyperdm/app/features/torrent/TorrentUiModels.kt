package com.hyperdm.app.features.torrent

import android.content.Context
import androidx.annotation.StringRes
import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TorrentFileEntry
import com.hyperdm.downloads.torrent.TorrentJobState
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TorrentPriority
import java.io.ByteArrayOutputStream

/**
 * Wave 11 torrent UI models (2.10.4, 2.10.5, 2.10.10).
 *
 * Everything here is pure Kotlin plus resource ids: the ViewModel and the projection helpers are
 * unit-tested on the JVM, and every user-visible string is resolved from `strings_wave11.xml`
 * by the Compose layer (or by [resolveFor] for one-shot snackbar text).
 */

/** How the job list is presented: grouped by save folder (default) or one flat list. */
enum class TorrentListLayout { FOLDERS, FLAT }

/** Sort keys offered for the torrent list. */
enum class TorrentSortOption(@param:StringRes val labelRes: Int) {
    NAME(R.string.w11_sort_name),
    STATUS(R.string.w11_sort_status),
    PROGRESS(R.string.w11_sort_progress),
    SIZE(R.string.w11_sort_size),
    ADDED(R.string.w11_sort_added),
    ;

    /** The direction a user expects when first choosing this key. */
    val naturalDirection: TorrentSortDirection
        get() = if (this == ADDED) TorrentSortDirection.DESCENDING else TorrentSortDirection.ASCENDING
}

enum class TorrentSortDirection { ASCENDING, DESCENDING }

/** Status filter chips above the list. */
enum class TorrentStatusFilter(@param:StringRes val labelRes: Int) {
    ALL(R.string.w11_filter_all),
    ACTIVE(R.string.w11_filter_active),
    PAUSED(R.string.w11_filter_paused),
    COMPLETED(R.string.w11_filter_completed),
    FAILED(R.string.w11_filter_failed),
}

/** Top-level state of the list area, so the screen renders one explicit branch. */
enum class TorrentListState { LOADING, ERROR, EMPTY, NO_MATCHES, CONTENT }

/** One job as rendered in the list, with UI-only selection and busy flags. */
data class TorrentJobRow(
    val job: TorrentJobState,
    val isSelected: Boolean,
    val isBusy: Boolean,
)

/** Folder view section: the jobs stored under one save folder (null = default folder). */
data class TorrentFolderGroup(
    val folderUri: String?,
    val rows: List<TorrentJobRow>,
) {
    val key: String get() = "folder:${folderUri.orEmpty()}"

    /** Redacted text form (W11-10 F-01/F-02): the raw SAF folder URI is never printed. */
    override fun toString(): String =
        "TorrentFolderGroup(folderUri=${if (folderUri != null) REDACTED_URI else "null"}, " +
            "rows=${rows.size})"
}

/** Placeholder printed by redacted `toString()` overrides of privacy-bearing UI state. */
internal const val REDACTED_URI = "<redacted>"

/** Per-job file tree section: all files sharing one relative directory ("" = top level). */
data class TorrentFileFolder(
    val folderPath: String,
    val files: List<TorrentFileEntry>,
)

/** Pending removal confirmation; [jobIds] is the exact set the user confirmed. */
data class TorrentRemovalRequest(
    val jobIds: List<String>,
)

/** One-shot UI events (snackbars); consumed once by the screen. */
sealed interface TorrentUiEvent {
    data class Notice(val text: UiText) : TorrentUiEvent
}

/** Resolves [StringRes] label of a torrent lifecycle state. */
@get:StringRes
val TorrentJobStatus.labelRes: Int
    get() = when (this) {
        TorrentJobStatus.QUEUED -> R.string.w11_status_queued
        TorrentJobStatus.FETCHING_METADATA -> R.string.w11_status_fetching_metadata
        TorrentJobStatus.CHECKING -> R.string.w11_status_checking
        TorrentJobStatus.DOWNLOADING -> R.string.w11_status_downloading
        TorrentJobStatus.PAUSED -> R.string.w11_status_paused
        TorrentJobStatus.COMPLETED -> R.string.w11_status_completed
        TorrentJobStatus.FAILED -> R.string.w11_status_failed
    }

/** Resolves [StringRes] label of a per-file priority. */
@get:StringRes
val TorrentPriority.labelRes: Int
    get() = when (this) {
        TorrentPriority.SKIP -> R.string.w11_priority_skip
        TorrentPriority.LOW -> R.string.w11_priority_low
        TorrentPriority.NORMAL -> R.string.w11_priority_normal
        TorrentPriority.HIGH -> R.string.w11_priority_high
        TorrentPriority.MAXIMUM -> R.string.w11_priority_maximum
    }

/**
 * Maps a typed torrent error to the localized, user-safe message shown in the UI.
 *
 * The contract's [TorrentError.message] is short English text meant for diagnostics; the screen
 * shows a resource string chosen by [TorrentError.code] so every message is translatable and no
 * raw magnet URI, tracker URL or credential can ever reach the screen through an error.
 */
fun TorrentError.toUiText(): UiText = UiText.of(
    when (code) {
        TorrentErrorCode.NOT_A_MAGNET_URI -> R.string.w11_error_not_a_magnet
        TorrentErrorCode.MALFORMED_MAGNET_URI -> R.string.w11_error_malformed_magnet
        TorrentErrorCode.MISSING_INFO_HASH -> R.string.w11_error_missing_info_hash
        TorrentErrorCode.UNSUPPORTED_MAGNET_TOPIC -> R.string.w11_error_unsupported_magnet_topic
        TorrentErrorCode.INVALID_V1_INFO_HASH -> R.string.w11_error_invalid_v1_hash
        TorrentErrorCode.INVALID_V2_INFO_HASH -> R.string.w11_error_invalid_v2_hash
        TorrentErrorCode.INVALID_INFO_HASH_INPUT -> R.string.w11_error_invalid_info_hash
        TorrentErrorCode.INVALID_TORRENT_FILE -> R.string.w11_error_invalid_torrent_file
        TorrentErrorCode.INVALID_TRACKER_URL -> R.string.w11_error_invalid_tracker_url
        TorrentErrorCode.UNSUPPORTED_HASH_VERSION -> R.string.w11_error_unsupported_hash_version
        TorrentErrorCode.DUPLICATE_TORRENT -> R.string.w11_error_duplicate
        TorrentErrorCode.ENGINE_UNAVAILABLE -> R.string.w11_error_engine_unavailable
        TorrentErrorCode.ENGINE_ERROR -> R.string.w11_error_engine
        TorrentErrorCode.JOB_NOT_FOUND -> R.string.w11_error_job_not_found
        TorrentErrorCode.INVALID_STATE -> R.string.w11_error_invalid_state
        TorrentErrorCode.INVALID_FILE_INDEX -> R.string.w11_error_invalid_file_index
        TorrentErrorCode.STORAGE_ERROR -> R.string.w11_error_storage
        TorrentErrorCode.PERMISSION_DENIED -> R.string.w11_error_permission_denied
        TorrentErrorCode.NETWORK_UNAVAILABLE -> R.string.w11_error_network
    },
)

/** Non-composable resolution for one-shot snackbar text (mirrors `UiText.resolve`). */
fun UiText.resolveFor(context: Context): String {
    val resolvedArgs = args.map { arg -> if (arg is UiText) arg.resolveFor(context) else arg }
    val quantity = quantity
    return if (quantity != null) {
        context.resources.getQuantityString(res, quantity, *resolvedArgs.toTypedArray())
    } else {
        context.getString(res, *resolvedArgs.toTypedArray())
    }
}

/**
 * Pure list projection: filtering (2.10.4 search), sorting, folder grouping and the per-job file
 * tree. The ViewModel exposes derived views through these functions so the screen holds no logic.
 */
object TorrentListProjection {

    fun matchesStatus(job: TorrentJobState, filter: TorrentStatusFilter): Boolean = when (filter) {
        TorrentStatusFilter.ALL -> true
        TorrentStatusFilter.ACTIVE -> job.isActive
        TorrentStatusFilter.PAUSED -> job.status == TorrentJobStatus.PAUSED
        TorrentStatusFilter.COMPLETED -> job.status == TorrentJobStatus.COMPLETED
        TorrentStatusFilter.FAILED -> job.status == TorrentJobStatus.FAILED
    }

    /** Case-insensitive match on the torrent name or any file path inside it. */
    fun matchesQuery(job: TorrentJobState, query: String): Boolean {
        val needle = query.trim()
        if (needle.isEmpty()) return true
        if (job.displayName.contains(needle, ignoreCase = true)) return true
        return job.files.any { it.path.contains(needle, ignoreCase = true) }
    }

    fun filter(
        jobs: List<TorrentJobState>,
        query: String,
        statusFilter: TorrentStatusFilter,
    ): List<TorrentJobState> = jobs.filter { matchesQuery(it, query) && matchesStatus(it, statusFilter) }

    fun sort(
        jobs: List<TorrentJobState>,
        option: TorrentSortOption,
        direction: TorrentSortDirection,
    ): List<TorrentJobState> {
        val primary: Comparator<TorrentJobState> = when (option) {
            TorrentSortOption.NAME ->
                compareBy<TorrentJobState, String>(String.CASE_INSENSITIVE_ORDER) { it.displayName }
            TorrentSortOption.STATUS -> compareBy<TorrentJobState> { it.status.ordinal }
            TorrentSortOption.PROGRESS -> compareBy<TorrentJobState> { it.progress }
            TorrentSortOption.SIZE -> compareBy<TorrentJobState> { it.totalBytes }
            TorrentSortOption.ADDED -> compareBy<TorrentJobState> { it.addedAt }
        }
        // Stable tie-break on the job id keeps recompositions deterministic.
        val ordered = primary.thenBy { it.id }
        return jobs.sortedWith(
            if (direction == TorrentSortDirection.DESCENDING) ordered.reversed() else ordered,
        )
    }

    /**
     * Groups rows by save folder. The default folder (null) comes first, then folders in
     * case-insensitive order; the order inside each group is preserved from [rows].
     */
    fun groupByFolder(rows: List<TorrentJobRow>): List<TorrentFolderGroup> {
        val grouped = LinkedHashMap<String?, MutableList<TorrentJobRow>>()
        for (row in rows) {
            grouped.getOrPut(row.job.saveDirectory) { mutableListOf() }.add(row)
        }
        return grouped
            .map { (folderUri, list) -> TorrentFolderGroup(folderUri, list.toList()) }
            .sortedWith(
                compareBy<TorrentFolderGroup> { it.folderUri != null }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.folderUri.orEmpty() },
            )
    }

    /** Groups a job's files by their relative directory, top-level files first. */
    fun fileFolders(files: List<TorrentFileEntry>): List<TorrentFileFolder> {
        val grouped = LinkedHashMap<String, MutableList<TorrentFileEntry>>()
        for (file in files) {
            val folder = file.path.substringBeforeLast('/', missingDelimiterValue = "")
            grouped.getOrPut(folder) { mutableListOf() }.add(file)
        }
        return grouped
            .map { (folder, list) -> TorrentFileFolder(folder, list.sortedBy { it.index }) }
            .sortedWith(
                compareBy<TorrentFileFolder> { it.folderPath.isNotEmpty() }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.folderPath },
            )
    }

    /** File name shown in a file row (last path segment). */
    fun fileName(file: TorrentFileEntry): String = file.path.substringAfterLast('/')
}

/**
 * Human label for a save-folder identifier or SAF tree URI, e.g.
 * `content://…/tree/primary%3ADownload%2FTorrents` becomes `Download/Torrents`.
 * Pure Kotlin so it runs in JVM tests; returns null for the default folder (null) and for any
 * identifier with no user-meaningful folder path. It never falls back to the raw URI or
 * provider authority (W11-10 F-03): callers show a generic folder label instead.
 */
fun torrentFolderDisplayName(folderUri: String?): String? {
    if (folderUri == null) return null
    val trimmed = folderUri.trim()
    if (trimmed.isEmpty()) return null
    // A content:// identifier without a SAF `/tree/` path carries only a provider authority;
    // there is no folder name to show, so the generic label is used by the caller.
    if (trimmed.contains("://") && "/tree/" !in trimmed) return null
    val lastSegment = trimmed.trimEnd('/').substringAfterLast('/')
    val decoded = decodePercentLoose(lastSegment).trim()
    val withoutVolume = if (':' in decoded) decoded.substringAfter(':') else decoded
    return withoutVolume.trim().trim('/').ifBlank { null }
}

private fun decodePercentLoose(input: String): String {
    if ('%' !in input) return input
    val out = ByteArrayOutputStream(input.length)
    var index = 0
    while (index < input.length) {
        val ch = input[index]
        if (ch == '%' && index + 2 < input.length) {
            val hex = input.substring(index + 1, index + 3).toIntOrNull(16)
            if (hex != null) {
                out.write(hex)
                index += 3
                continue
            }
        }
        out.write(ch.toString().toByteArray(Charsets.UTF_8))
        index++
    }
    return String(out.toByteArray(), Charsets.UTF_8)
}
