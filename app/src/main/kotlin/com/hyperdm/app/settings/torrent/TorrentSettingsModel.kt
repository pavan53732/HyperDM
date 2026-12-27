package com.hyperdm.app.settings.torrent

import com.hyperdm.downloads.torrent.IpFilterAction
import com.hyperdm.downloads.torrent.IpFilterLineError
import com.hyperdm.downloads.torrent.IpFilterLineRejection
import com.hyperdm.downloads.torrent.IpFilterParser
import com.hyperdm.downloads.torrent.IpFilterRule
import com.hyperdm.downloads.torrent.MAX_TRACKER_URL_LENGTH
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TrackerAddResult
import com.hyperdm.downloads.torrent.TrackerAnnouncePolicy
import com.hyperdm.downloads.torrent.TrackerConfig
import com.hyperdm.downloads.torrent.TrackerFetchResult
import com.hyperdm.downloads.torrent.TrackerLineError
import com.hyperdm.downloads.torrent.TrackerLineRejection
import com.hyperdm.downloads.torrent.TrackerListFetcher
import com.hyperdm.downloads.torrent.TrackerListParser
import com.hyperdm.downloads.torrent.TrackerManager
import com.hyperdm.downloads.torrent.TrackerSource
import java.net.URI
import java.net.URISyntaxException

/**
 * Pure-Kotlin settings model for the torrent settings screen (catalog 2.10.8, 2.10.10).
 *
 * No Android type appears in this file, so every rule below is JVM-testable. The model reuses
 * the frozen W11-01/W11-03 types (TrackerManager, TrackerAnnouncePolicy, TrackerLineError,
 * IpFilterParser, IpFilterLineError, TrackerConfig) instead of restating their rules:
 * - tracker URL validation and tier ordering come from TrackerManager / TrackerListParser;
 * - IP filter parsing, range merging and rejections come from IpFilterParser;
 * - PeX / contact-all toggles are written straight into TrackerAnnouncePolicy.
 *
 * Privacy: rejected tracker lines and IP filter lines are carried only as a 1-based line
 * number plus a typed reason, never the raw text (tracker URLs may hold passkeys).
 */

/** App-level bounds for the settings screen. */
const val MAX_TRACKER_TIER: Int = 9
const val MAX_TRACKER_ENTRIES: Int = TrackerListParser.DEFAULT_MAX_ENTRIES
const val MAX_PASTED_TRACKER_TEXT_CHARS: Int = TrackerManager.MAX_LIST_BODY_CHARS
const val MAX_PASTED_TRACKER_LINES: Int = 5_000
const val MAX_IP_FILTER_TEXT_CHARS: Int = 2 * 1024 * 1024
const val MAX_MOVE_DESTINATION_LENGTH: Int = 2_048

/**
 * Typed settings-level validation failures. Tracker URLs use the frozen [TrackerLineError]
 * and IP filter lines use the frozen [IpFilterLineError]; this enum covers only the forms the
 * frozen types do not describe (bounds, oversized paste, move destination, store I/O).
 */
enum class TorrentSettingsError {
    /** Tracker tier outside `0..MAX_TRACKER_TIER`. */
    TRACKER_TIER_OUT_OF_RANGE,

    /** The settings tracker list already holds [MAX_TRACKER_ENTRIES] entries. */
    TRACKER_LIMIT_REACHED,

    /** Tracker paste/default list exceeds the character or line budget. */
    TRACKER_TEXT_TOO_LARGE,

    /** The IP filter paste is blank. */
    IP_FILTER_TEXT_BLANK,

    /** The IP filter paste exceeds [MAX_IP_FILTER_TEXT_CHARS]. */
    IP_FILTER_TEXT_TOO_LARGE,

    /** The IP filter paste contains no valid rule (comments only or every line rejected). */
    IP_FILTER_NO_VALID_RULES,

    /** Move-on-complete is enabled but no destination was entered. */
    MOVE_DESTINATION_BLANK,

    /** Move destination is longer than [MAX_MOVE_DESTINATION_LENGTH]. */
    MOVE_DESTINATION_TOO_LONG,

    /** Move destination contains control characters, a backslash or a malformed URI. */
    MOVE_DESTINATION_INVALID,

    /** Move destination contains a `..` parent-traversal segment. */
    MOVE_DESTINATION_TRAVERSAL,

    /** Move destination is a relative path instead of an absolute path or folder URI. */
    MOVE_DESTINATION_NOT_ABSOLUTE,

    /** Move destination URI scheme is not `content` or `file`. */
    MOVE_DESTINATION_UNSUPPORTED_SCHEME,

    /** Move destination URI embedded `user:pass@` credentials. */
    MOVE_DESTINATION_CREDENTIALS,

    /** The built-in default tracker list source failed; nothing was merged. */
    DEFAULT_TRACKERS_UNAVAILABLE,

    /** Saved settings could not be read; the screen shows a retry state. */
    SETTINGS_LOAD_FAILED,

    /** The latest change could not be saved; the screen shows a warning. */
    SETTINGS_SAVE_FAILED,
}

/**
 * Independent move-on-complete policy (2.10.10). Deliberately separate from the general
 * save directory and from the W11-01 [com.hyperdm.downloads.torrent.TorrentAutoSavePolicy]
 * (which only saves the `.torrent` metainfo file). `destination` accepts the same folder
 * shapes the auto-save layer understands: an absolute local path or a `content:`/`file:` URI.
 */
data class TorrentMovePolicy(
    val enabled: Boolean = false,
    val destination: String? = null,
) {
    init {
        require(!enabled || !destination.isNullOrBlank()) { "Move requires a destination when enabled" }
        require(destination == null || destination.isNotBlank()) { "Move destination must not be blank" }
    }

    val isActive: Boolean get() = enabled && !destination.isNullOrBlank()

    companion object {
        val OFF = TorrentMovePolicy()
    }
}

/** The persisted torrent settings, off/empty by default (PeX keeps the engine default). */
data class TorrentSettingsSnapshot(
    val trackers: List<TrackerConfig> = emptyList(),
    val announcePolicy: TrackerAnnouncePolicy = TrackerAnnouncePolicy.DEFAULT,
    val ipFilterEnabled: Boolean = false,
    val ipFilterRules: List<IpFilterRule> = emptyList(),
    val moveOnCompleteEnabled: Boolean = false,
    val moveDestination: String = "",
) {
    companion object {
        val DEFAULT = TorrentSettingsSnapshot()
    }
}

/** Outcome of the single-URL tracker add action. */
sealed interface TrackerAddFeedback {
    data class Added(val tracker: TrackerConfig) : TrackerAddFeedback
    data class AlreadyPresent(val existing: TrackerConfig) : TrackerAddFeedback
    data class Invalid(val reason: TrackerLineError) : TrackerAddFeedback
    data class Rejected(val error: TorrentSettingsError) : TrackerAddFeedback
}

/** Where an imported tracker list came from. */
enum class TrackerImportOrigin { PASTED, DEFAULT_LIST, FETCHED }

/**
 * Summary of a tracker paste, default-list merge or fetched-list merge. Every rejection is a
 * line number plus a typed reason; the raw lines are never retained.
 */
data class TrackerImportSummary(
    val origin: TrackerImportOrigin,
    val added: Int,
    val duplicates: Int,
    val skippedLines: Int,
    val rejected: List<TrackerLineRejection>,
    val error: TorrentSettingsError? = null,
) {
    init {
        require(added >= 0) { "added must not be negative" }
        require(duplicates >= 0) { "duplicates must not be negative" }
        require(skippedLines >= 0) { "skippedLines must not be negative" }
    }
}

/** Result of an IP filter paste/import; carries only line numbers and typed reasons. */
data class IpFilterImportSummary(
    val importedRuleCount: Int,
    val totalRuleCount: Int,
    val mergedRuleCount: Int,
    val skippedLines: Int,
    val rejected: List<IpFilterLineRejection>,
    val error: TorrentSettingsError? = null,
) {
    init {
        require(importedRuleCount >= 0) { "importedRuleCount must not be negative" }
        require(totalRuleCount >= 0) { "totalRuleCount must not be negative" }
        require(mergedRuleCount >= 0) { "mergedRuleCount must not be negative" }
        require(skippedLines >= 0) { "skippedLines must not be negative" }
    }
}

/**
 * Pure validation helpers for the forms that the frozen W11-01/W11-03 types do not cover.
 * Tracker URL validation itself delegates to [TrackerManager.add] / [TrackerListParser]; only
 * the embedded-credential refusal and the tier bound are layered here.
 */
object TorrentSettingsValidator {
    private val TRACKER_SCHEMES = setOf("udp", "http", "https")
    private val MOVE_SCHEMES = setOf("content", "file")

    /** Null when [tier] is inside `0..MAX_TRACKER_TIER`; otherwise the typed error. */
    fun validateTrackerTier(tier: Int): TorrentSettingsError? =
        if (tier in 0..MAX_TRACKER_TIER) null else TorrentSettingsError.TRACKER_TIER_OUT_OF_RANGE

    /**
     * Mirrors the frozen tracker URL checks plus the embedded-credential refusal the settings
     * form requires. Returns null when the URL may be passed to [TrackerManager.add].
     */
    fun trackerCandidateIssue(raw: String): TrackerLineError? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return TrackerLineError.EMPTY
        if (trimmed.length > MAX_TRACKER_URL_LENGTH) return TrackerLineError.TOO_LONG
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return TrackerLineError.MALFORMED_URL
        val uri = try {
            URI(trimmed)
        } catch (_: URISyntaxException) {
            return TrackerLineError.MALFORMED_URL
        }
        val scheme = uri.scheme?.lowercase() ?: return TrackerLineError.MALFORMED_URL
        if (scheme !in TRACKER_SCHEMES) return TrackerLineError.UNSUPPORTED_SCHEME
        if (uri.host.isNullOrBlank()) return TrackerLineError.MISSING_HOST
        if (uri.rawUserInfo != null) return TrackerLineError.EMBEDDED_CREDENTIALS
        return null
    }

    /** True when [raw] embeds `user:pass@` credentials in its authority. */
    fun hasEmbeddedCredentials(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        val uri = try {
            URI(trimmed)
        } catch (_: URISyntaxException) {
            return false
        }
        return uri.rawUserInfo != null
    }

    /**
     * Validates an independent move-on-complete destination. Accepts an absolute local path
     * (`/storage/...`) or a `content:` / `file:` URI, and refuses blank, oversized, control
     * characters, parent traversal (`..` segments, also percent-encoded `%2e%2e`), relative
     * paths, other schemes and embedded credentials.
     */
    fun validateMoveDestination(raw: String): TorrentSettingsError? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return TorrentSettingsError.MOVE_DESTINATION_BLANK
        if (trimmed.length > MAX_MOVE_DESTINATION_LENGTH) return TorrentSettingsError.MOVE_DESTINATION_TOO_LONG
        if (trimmed.any { it.isISOControl() }) return TorrentSettingsError.MOVE_DESTINATION_INVALID
        if (trimmed.split('/', '\\').any { it == ".." } || trimmed.lowercase().contains("%2e%2e")) {
            return TorrentSettingsError.MOVE_DESTINATION_TRAVERSAL
        }
        if (trimmed.contains('\\')) return TorrentSettingsError.MOVE_DESTINATION_INVALID
        if (trimmed.startsWith("/")) return null
        val uri = try {
            URI(trimmed)
        } catch (_: URISyntaxException) {
            return TorrentSettingsError.MOVE_DESTINATION_INVALID
        }
        val scheme = uri.scheme?.lowercase() ?: return TorrentSettingsError.MOVE_DESTINATION_NOT_ABSOLUTE
        if (scheme !in MOVE_SCHEMES) return TorrentSettingsError.MOVE_DESTINATION_UNSUPPORTED_SCHEME
        if (uri.rawUserInfo != null) return TorrentSettingsError.MOVE_DESTINATION_CREDENTIALS
        val path = uri.path
        if (path.isNullOrBlank()) return TorrentSettingsError.MOVE_DESTINATION_INVALID
        return when (scheme) {
            "content" -> if (uri.host.isNullOrBlank()) TorrentSettingsError.MOVE_DESTINATION_INVALID else null
            else -> if (!path.startsWith("/")) TorrentSettingsError.MOVE_DESTINATION_NOT_ABSOLUTE else null
        }
    }
}

/**
 * Mutable session over the frozen [TrackerManager] plus the settings-only fields. The
 * ViewModel owns one instance on the main thread; callers serialize access.
 */
class TorrentSettingsSession(initialSnapshot: TorrentSettingsSnapshot = TorrentSettingsSnapshot.DEFAULT) {
    private val manager = TrackerManager(initialSnapshot.trackers, initialSnapshot.announcePolicy)

    var ipFilterEnabled: Boolean = initialSnapshot.ipFilterEnabled
        private set
    var ipFilterRules: List<IpFilterRule> = initialSnapshot.ipFilterRules
        private set
    var moveOnCompleteEnabled: Boolean = initialSnapshot.moveOnCompleteEnabled
        private set
    var moveDestination: String = initialSnapshot.moveDestination
        private set

    val trackers: List<TrackerConfig> get() = manager.trackers
    val announcePolicy: TrackerAnnouncePolicy get() = manager.announcePolicy
    val enabledTrackerCount: Int get() = manager.enabledTrackers.size

    /** Effective move policy: enabled only while the destination passes validation. */
    fun movePolicy(): TorrentMovePolicy {
        val destination = moveDestination.trim().ifEmpty { null }
        val valid = moveOnCompleteEnabled && moveDestinationError() == null
        return if (valid) TorrentMovePolicy(enabled = true, destination = destination) else TorrentMovePolicy(enabled = false, destination = destination)
    }

    /** Null while the move destination is usable (or blank while the feature is off). */
    fun moveDestinationError(): TorrentSettingsError? {
        val trimmed = moveDestination.trim()
        if (trimmed.isEmpty()) {
            return if (moveOnCompleteEnabled) TorrentSettingsError.MOVE_DESTINATION_BLANK else null
        }
        return TorrentSettingsValidator.validateMoveDestination(trimmed)
    }

    /** Current settings as persisted; an invalid move destination is never saved as enabled. */
    fun snapshot(): TorrentSettingsSnapshot {
        val move = movePolicy()
        return TorrentSettingsSnapshot(
            trackers = manager.trackers,
            announcePolicy = manager.announcePolicy,
            ipFilterEnabled = ipFilterEnabled,
            ipFilterRules = ipFilterRules,
            moveOnCompleteEnabled = move.enabled,
            moveDestination = move.destination ?: "",
        )
    }

    // ---- Trackers -------------------------------------------------------------------------

    /** Replaces the whole tracker list (restore/import path); duplicates keep the first entry. */
    fun replaceTrackers(trackers: List<TrackerConfig>) {
        manager.replaceAll(trackers)
    }

    /** Validates and adds one tracker URL with the typed W11-03 outcome. */
    fun addTracker(
        rawUrl: String,
        tier: Int = 0,
        enabled: Boolean = true,
        source: TrackerSource = TrackerSource.USER,
    ): TrackerAddFeedback {
        TorrentSettingsValidator.validateTrackerTier(tier)?.let { return TrackerAddFeedback.Rejected(it) }
        val candidateIssue = TorrentSettingsValidator.trackerCandidateIssue(rawUrl)
        if (candidateIssue != null) return TrackerAddFeedback.Invalid(candidateIssue)
        if (manager.trackers.size >= MAX_TRACKER_ENTRIES) {
            return TrackerAddFeedback.Rejected(TorrentSettingsError.TRACKER_LIMIT_REACHED)
        }
        return when (val result = manager.add(rawUrl, tier = tier, enabled = enabled, source = source)) {
            is TrackerAddResult.Added -> TrackerAddFeedback.Added(result.tracker)
            is TrackerAddResult.AlreadyPresent -> TrackerAddFeedback.AlreadyPresent(result.existing)
            is TrackerAddResult.Invalid -> TrackerAddFeedback.Invalid(result.reason)
        }
    }

    fun removeTracker(rawUrl: String): Boolean = manager.remove(rawUrl)

    fun setTrackerEnabled(rawUrl: String, enabled: Boolean): Boolean = manager.setEnabled(rawUrl, enabled)

    /** Moves the tracker matching [rawUrl] to [tier]; false when invalid or missing. */
    fun moveTrackerToTier(rawUrl: String, tier: Int): Boolean {
        if (TorrentSettingsValidator.validateTrackerTier(tier) != null) return false
        return manager.moveToTier(rawUrl, tier)
    }

    fun clearTrackers() {
        manager.clear()
    }

    fun setContactAllTrackers(enabled: Boolean) {
        manager.setContactAllTrackers(enabled)
    }

    fun setPexIncoming(enabled: Boolean) {
        manager.updateAnnouncePolicy(manager.announcePolicy.copy(enableIncomingPex = enabled))
    }

    fun setPexOutgoing(enabled: Boolean) {
        manager.updateAnnouncePolicy(manager.announcePolicy.copy(enableOutgoingPex = enabled))
    }

    fun setPex(enabled: Boolean) {
        manager.setPex(enabled)
    }

    /**
     * Parses pasted tracker-list text (one URL per line, `#`/`//` comments skipped) and merges
     * missing entries at [tier]. Each line goes through the frozen [TrackerListParser] so the
     * typed rejections and line numbers match the W11-03 contract; embedded credentials are
     * refused as [TrackerLineError.EMBEDDED_CREDENTIALS] before anything is stored.
     */
    fun importTrackerText(text: String, tier: Int = 0): TrackerImportSummary {
        TorrentSettingsValidator.validateTrackerTier(tier)?.let {
            return TrackerImportSummary(TrackerImportOrigin.PASTED, 0, 0, 0, emptyList(), it)
        }
        if (text.length > MAX_PASTED_TRACKER_TEXT_CHARS) {
            return TrackerImportSummary(
                TrackerImportOrigin.PASTED, 0, 0, 0, emptyList(),
                TorrentSettingsError.TRACKER_TEXT_TOO_LARGE,
            )
        }
        val cleaned = text.removePrefix("\uFEFF")
        val split = if (cleaned.isEmpty()) emptyList() else cleaned.split('\n')
        val lines = if (split.isNotEmpty() && split.last().isEmpty()) split.dropLast(1) else split
        if (lines.size > MAX_PASTED_TRACKER_LINES) {
            return TrackerImportSummary(
                TrackerImportOrigin.PASTED, 0, 0, 0, emptyList(),
                TorrentSettingsError.TRACKER_TEXT_TOO_LARGE,
            )
        }
        var added = 0
        var duplicates = 0
        var skipped = 0
        val rejected = ArrayList<TrackerLineRejection>()
        for ((index, rawLine) in lines.withIndex()) {
            val lineNumber = index + 1
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) {
                skipped++
                continue
            }
            val single = TrackerListParser.parse(
                body = rawLine,
                tier = tier,
                enabled = true,
                source = TrackerSource.USER,
            )
            val lineRejection = single.rejected.firstOrNull()
            if (lineRejection != null) {
                rejected.add(TrackerLineRejection(lineNumber, lineRejection.reason))
                continue
            }
            val candidate = single.accepted.firstOrNull() ?: continue
            if (TorrentSettingsValidator.hasEmbeddedCredentials(candidate.url)) {
                rejected.add(TrackerLineRejection(lineNumber, TrackerLineError.EMBEDDED_CREDENTIALS))
                continue
            }
            if (manager.trackers.size >= MAX_TRACKER_ENTRIES) {
                rejected.add(TrackerLineRejection(lineNumber, TrackerLineError.ENTRY_LIMIT_REACHED))
                continue
            }
            when (val outcome = manager.add(candidate.url, tier = tier, enabled = true, source = TrackerSource.USER)) {
                is TrackerAddResult.Added -> added++
                is TrackerAddResult.AlreadyPresent -> duplicates++
                is TrackerAddResult.Invalid ->
                    rejected.add(TrackerLineRejection(lineNumber, outcome.reason))
            }
        }
        return TrackerImportSummary(
            origin = TrackerImportOrigin.PASTED,
            added = added,
            duplicates = duplicates,
            skippedLines = skipped,
            rejected = rejected.sortedBy { it.lineNumber },
        )
    }

    /**
     * Merges the built-in default tracker list (one URL per line) at [tier] through the frozen
     * [TrackerManager.mergeDefaults]; existing entries are never duplicated or overwritten.
     */
    fun mergeDefaultTrackers(defaultUrls: List<String>, tier: Int = 0): TrackerImportSummary {
        TorrentSettingsValidator.validateTrackerTier(tier)?.let {
            return TrackerImportSummary(TrackerImportOrigin.DEFAULT_LIST, 0, 0, 0, emptyList(), it)
        }
        if (defaultUrls.size > MAX_PASTED_TRACKER_LINES) {
            return TrackerImportSummary(
                TrackerImportOrigin.DEFAULT_LIST, 0, 0, 0, emptyList(),
                TorrentSettingsError.TRACKER_TEXT_TOO_LARGE,
            )
        }
        var added = 0
        var duplicates = 0
        var skipped = 0
        val rejected = ArrayList<TrackerLineRejection>()
        for ((index, raw) in defaultUrls.withIndex()) {
            val lineNumber = index + 1
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) {
                skipped++
                continue
            }
            val candidateIssue = TorrentSettingsValidator.trackerCandidateIssue(trimmed)
            if (candidateIssue == TrackerLineError.EMBEDDED_CREDENTIALS) {
                rejected.add(TrackerLineRejection(lineNumber, candidateIssue))
                continue
            }
            if (manager.trackers.size >= MAX_TRACKER_ENTRIES) {
                rejected.add(TrackerLineRejection(lineNumber, TrackerLineError.ENTRY_LIMIT_REACHED))
                continue
            }
            val merge = manager.mergeDefaults(listOf(raw), tier = tier)
            added += merge.added.size
            duplicates += merge.skippedDuplicates
            for (rejection in merge.rejected) {
                rejected.add(TrackerLineRejection(lineNumber, rejection.reason))
            }
        }
        return TrackerImportSummary(
            origin = TrackerImportOrigin.DEFAULT_LIST,
            added = added,
            duplicates = duplicates,
            skippedLines = skipped,
            rejected = rejected.sortedBy { it.lineNumber },
        )
    }

    /**
     * Fetches a tracker list through the injected W11-03 [TrackerListFetcher] port and merges
     * new entries. URL validation and failure mapping happen inside [TrackerManager.fetchAndMerge].
     */
    suspend fun fetchTrackers(listUrl: String, fetcher: TrackerListFetcher): TrackerFetchResult =
        manager.fetchAndMerge(listUrl, fetcher, tier = 0, enabled = true)

    // ---- IP filter ------------------------------------------------------------------------

    fun setIpFilterEnabled(enabled: Boolean) {
        ipFilterEnabled = enabled
    }

    /**
     * Parses pasted IP blocklist text through the frozen [IpFilterParser] (merging duplicates
     * and overlapping ranges). On a successful import the parsed rules replace the stored set;
     * on a blank/oversized/no-valid-rule paste the stored rules stay unchanged.
     */
    fun importIpFilterText(text: String): IpFilterImportSummary {
        if (text.isBlank()) {
            return IpFilterImportSummary(
                importedRuleCount = 0,
                totalRuleCount = ipFilterRules.size,
                mergedRuleCount = 0,
                skippedLines = 0,
                rejected = emptyList(),
                error = TorrentSettingsError.IP_FILTER_TEXT_BLANK,
            )
        }
        if (text.length > MAX_IP_FILTER_TEXT_CHARS) {
            return IpFilterImportSummary(
                importedRuleCount = 0,
                totalRuleCount = ipFilterRules.size,
                mergedRuleCount = 0,
                skippedLines = 0,
                rejected = emptyList(),
                error = TorrentSettingsError.IP_FILTER_TEXT_TOO_LARGE,
            )
        }
        val parsed = IpFilterParser.parse(text, defaultAction = IpFilterAction.BLOCK, merge = true)
        if (parsed.rules.isEmpty()) {
            return IpFilterImportSummary(
                importedRuleCount = 0,
                totalRuleCount = ipFilterRules.size,
                mergedRuleCount = parsed.mergedRuleCount,
                skippedLines = parsed.skippedLines,
                rejected = parsed.rejected,
                error = TorrentSettingsError.IP_FILTER_NO_VALID_RULES,
            )
        }
        ipFilterRules = parsed.rules
        return IpFilterImportSummary(
            importedRuleCount = parsed.rules.size,
            totalRuleCount = ipFilterRules.size,
            mergedRuleCount = parsed.mergedRuleCount,
            skippedLines = parsed.skippedLines,
            rejected = parsed.rejected,
            error = null,
        )
    }

    /** Clears every stored IP filter rule; true when rules were removed. */
    fun clearIpFilter(): Boolean {
        if (ipFilterRules.isEmpty()) return false
        ipFilterRules = emptyList()
        return true
    }

    // ---- Move on complete ----------------------------------------------------------------

    fun setMoveOnCompleteEnabled(enabled: Boolean) {
        moveOnCompleteEnabled = enabled
    }

    fun setMoveDestination(destination: String) {
        moveDestination = destination
    }
}

/** User-safe fallback error used when an unexpected failure escapes the fetcher port. */
internal fun trackerFetchFallbackError(): TorrentError =
    TorrentError(TorrentErrorCode.NETWORK_UNAVAILABLE, "Could not fetch the tracker list.", retryable = true)
