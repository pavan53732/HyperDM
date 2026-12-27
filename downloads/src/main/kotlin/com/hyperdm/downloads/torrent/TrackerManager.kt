package com.hyperdm.downloads.torrent

import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Tracker management and peer-exchange policy for Wave 11 catalog item 2.10.8
 * ("torrent tracker management": always contact all trackers, tracker list fetch from a URL,
 * editing/add/removing tracker entries, default list merge, tiers and enabled state, PeX
 * toggles).
 *
 * Pure Kotlin over the frozen W11-01 models ([TrackerConfig], [TrackerSource],
 * [TrackerUrlPolicy], [TorrentError], [TorrentErrorCode]). No torrent engine or Android type
 * appears in the public API: the engine adapter (W11-02) maps [TrackerAnnouncePolicy] to its
 * settings pack and [TrackerManager.trackers] to its announce list.
 *
 * Privacy: tracker announce URLs can carry passkeys or access tokens. This file never logs or
 * formats a URL into an error message, and [TrackerLineRejection] carries only the line number
 * and a typed [TrackerLineError] - never the offending text.
 */

/**
 * Engine-agnostic tracker announce and peer-exchange settings (2.10.8).
 *
 * Defaults mirror the approved engine's defaults (W11-02 §4): announce to one tracker per tier,
 * and both incoming and outgoing Peer Exchange enabled. The single "always contact all
 * trackers" switch in the UI maps to [withContactAllTrackers], which flips both announce flags.
 */
data class TrackerAnnouncePolicy(
    /** libtorrent `announce_to_all_trackers`: announce to every tracker in the tier. */
    val announceToAllTrackers: Boolean = false,
    /** libtorrent `announce_to_all_tiers`: announce to every tier, not just the first. */
    val announceToAllTiers: Boolean = false,
    /** libtorrent `enable_incoming_pex`: accept peers discovered through PeX. */
    val enableIncomingPex: Boolean = true,
    /** libtorrent `enable_outgoing_pex`: share peers through PeX. */
    val enableOutgoingPex: Boolean = true,
) {
    /** True when both announce-all flags are set ("always contact all trackers"). */
    val contactsAllTrackers: Boolean get() = announceToAllTrackers && announceToAllTiers

    /** True when at least one Peer Exchange direction is enabled. */
    val isPexEnabled: Boolean get() = enableIncomingPex || enableOutgoingPex

    /** Sets both announce-all flags together, as one user-facing toggle. */
    fun withContactAllTrackers(enabled: Boolean): TrackerAnnouncePolicy =
        copy(announceToAllTrackers = enabled, announceToAllTiers = enabled)

    /** Sets both Peer Exchange directions together. */
    fun withPex(enabled: Boolean): TrackerAnnouncePolicy =
        copy(enableIncomingPex = enabled, enableOutgoingPex = enabled)

    /**
     * Setting names verified against the approved engine API (W11-02 §4). The engine adapter
     * applies these boolean `SettingsPack` keys; no engine type appears in this module's API.
     */
    fun engineSettings(): Map<String, Boolean> = linkedMapOf(
        "announce_to_all_trackers" to announceToAllTrackers,
        "announce_to_all_tiers" to announceToAllTiers,
        "enable_incoming_pex" to enableIncomingPex,
        "enable_outgoing_pex" to enableOutgoingPex,
    )

    companion object {
        /** Engine-default policy: one tracker per tier, PeX incoming and outgoing enabled. */
        val DEFAULT = TrackerAnnouncePolicy()

        /** Policy with the "always contact all trackers" switch on. */
        val CONTACT_ALL_TRACKERS: TrackerAnnouncePolicy = TrackerAnnouncePolicy().withContactAllTrackers(true)

        /** Policy with PeX fully disabled (both directions). */
        val PEX_DISABLED: TrackerAnnouncePolicy = TrackerAnnouncePolicy().withPex(false)
    }
}

/** Typed reason a tracker URL or tracker-list line was rejected. Never carries the raw text. */
enum class TrackerLineError {
    /** Nothing left after trimming. */
    EMPTY,

    /** Longer than [MAX_TRACKER_URL_LENGTH] characters. */
    TOO_LONG,

    /** Not a parseable absolute URI, contains whitespace/control characters, or missing scheme. */
    MALFORMED_URL,

    /** Scheme is not udp/http/https (or not http/https for a tracker-list fetch URL). */
    UNSUPPORTED_SCHEME,

    /** No host component. */
    MISSING_HOST,

    /** A tracker-list fetch URL embedded credentials (`user:pass@host`); such URLs are refused. */
    EMBEDDED_CREDENTIALS,

    /** The per-import entry cap was reached; later valid lines are rejected. */
    ENTRY_LIMIT_REACHED,
}

/** Longest accepted tracker or tracker-list URL. */
const val MAX_TRACKER_URL_LENGTH: Int = 2048

/**
 * One rejected line in a tracker list or default list. [lineNumber] is 1-based. The raw line is
 * deliberately not retained because it may contain a passkey or credentials.
 */
data class TrackerLineRejection(
    val lineNumber: Int,
    val reason: TrackerLineError,
) {
    init {
        require(lineNumber >= 1) { "Line number must be 1-based" }
    }
}

/** Outcome of adding one tracker URL to a [TrackerManager]. */
sealed interface TrackerAddResult {
    /** Added as [tracker]; its URL is trimmed and validated. */
    data class Added(val tracker: TrackerConfig) : TrackerAddResult

    /** An equivalent URL already exists; no change was made. */
    data class AlreadyPresent(val existing: TrackerConfig) : TrackerAddResult

    /** The URL is unusable; nothing was added. */
    data class Invalid(val reason: TrackerLineError) : TrackerAddResult
}

/** Outcome of merging a default tracker list into a [TrackerManager]. */
data class TrackerMergeResult(
    val added: List<TrackerConfig>,
    val skippedDuplicates: Int,
    val rejected: List<TrackerLineRejection>,
) {
    init {
        require(skippedDuplicates >= 0) { "skippedDuplicates must not be negative" }
    }
}

/**
 * Port for fetching a tracker list from a user-configured URL. The HTTP implementation belongs
 * to the app/engine adapter layer; unit tests use in-memory fakes or loopback.
 *
 * Contract:
 * - [url] has already been validated as an http/https URL without embedded credentials; it may
 *   still carry a token in its path or query. Implementations must never log it or the body.
 * - Throw on failure (non-2xx status, I/O error); the manager maps the throw to a typed
 *   [TrackerFetchResult.Failure] with a safe message that never contains the URL.
 * - Coroutine cancellation must propagate; the manager rethrows [CancellationException].
 */
fun interface TrackerListFetcher {
    suspend fun fetch(url: String): String
}

/** Outcome of fetching and merging a remote tracker list (2.10.8). */
sealed interface TrackerFetchResult {
    /**
     * The fetch and parse completed; [added] were merged, duplicates were skipped, and
     * [rejectedLines] describe malformed lines without echoing them.
     */
    data class Success(
        val added: List<TrackerConfig>,
        val skippedDuplicates: Int,
        val rejectedLines: List<TrackerLineRejection>,
        val trackers: List<TrackerConfig>,
    ) : TrackerFetchResult {
        init {
            require(skippedDuplicates >= 0) { "skippedDuplicates must not be negative" }
        }
    }

    /** The URL was refused or the fetch failed; the existing tracker list is unchanged. */
    data class Failure(val error: TorrentError) : TrackerFetchResult
}

/** Outcome of parsing a tracker list body (one URL per line). */
data class TrackerListParseResult(
    val accepted: List<TrackerConfig>,
    val rejected: List<TrackerLineRejection>,
    val skippedLines: Int,
    val duplicateLines: Int,
) {
    init {
        require(skippedLines >= 0) { "skippedLines must not be negative" }
        require(duplicateLines >= 0) { "duplicateLines must not be negative" }
    }
}

/**
 * Parses fetched tracker-list text into validated [TrackerConfig] entries.
 *
 * Accepted shape: one tracker URL per line, trimmed. Blank lines and whole-line comments
 * starting with `#` or `//` are skipped. Lines that are not supported tracker URLs are rejected
 * with a typed [TrackerLineError]; duplicates (scheme/host case-insensitive) are counted, not
 * added twice. A trailing newline does not count as a blank line.
 */
object TrackerListParser {
    const val DEFAULT_MAX_ENTRIES: Int = 500

    fun parse(
        body: String,
        tier: Int = 0,
        enabled: Boolean = true,
        source: TrackerSource = TrackerSource.FETCHED,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
    ): TrackerListParseResult {
        require(tier >= 0) { "Tracker tier must not be negative" }
        require(maxEntries >= 0) { "maxEntries must not be negative" }

        val cleaned = body.removePrefix("\uFEFF")
        val split = if (cleaned.isEmpty()) emptyList() else cleaned.split('\n')
        val lines = if (split.isNotEmpty() && split.last().isEmpty()) split.dropLast(1) else split

        val accepted = ArrayList<TrackerConfig>()
        val rejected = ArrayList<TrackerLineRejection>()
        val seen = HashSet<String>()
        var skipped = 0
        var duplicates = 0

        for ((index, rawLine) in lines.withIndex()) {
            val lineNumber = index + 1
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) {
                skipped++
                continue
            }
            val issue = TrackerUrlValidator.issueOf(trimmed)
            if (issue != null) {
                rejected.add(TrackerLineRejection(lineNumber, issue))
                continue
            }
            if (accepted.size >= maxEntries) {
                rejected.add(TrackerLineRejection(lineNumber, TrackerLineError.ENTRY_LIMIT_REACHED))
                continue
            }
            val key = TrackerUrlValidator.dedupeKey(trimmed)
            if (!seen.add(key)) {
                duplicates++
                continue
            }
            val config = TrackerConfig.parse(trimmed, tier = tier, enabled = enabled, source = source)
            if (config == null) {
                rejected.add(TrackerLineRejection(lineNumber, TrackerLineError.MALFORMED_URL))
            } else {
                accepted.add(config)
            }
        }
        return TrackerListParseResult(
            accepted = accepted,
            rejected = rejected,
            skippedLines = skipped,
            duplicateLines = duplicates,
        )
    }
}

/**
 * Mutable, deterministic tracker list with tier ordering. Not intended to be shared across
 * threads without external synchronization; operations are synchronous and O(n) in list size
 * (n is small, capped by [TrackerListParser.DEFAULT_MAX_ENTRIES] per import in practice).
 *
 * Ordering: entries are always sorted by ascending [TrackerConfig.tier], preserving insertion
 * order within a tier. Duplicate detection compares a normalized key that lowercases only the
 * scheme and host, so path/query passkeys stay case-sensitive.
 */
class TrackerManager(
    initialTrackers: List<TrackerConfig> = emptyList(),
    announcePolicy: TrackerAnnouncePolicy = TrackerAnnouncePolicy(),
) {
    private var entries: List<TrackerConfig> = normalize(initialTrackers)
    private var policy: TrackerAnnouncePolicy = announcePolicy

    /** All tracker entries, sorted by tier then insertion order. */
    val trackers: List<TrackerConfig> get() = entries

    /** Entries with [TrackerConfig.enabled] set, in announce order. */
    val enabledTrackers: List<TrackerConfig> get() = entries.filter { it.enabled }

    /** The announce/PeX policy applied to the engine; see [TrackerAnnouncePolicy]. */
    val announcePolicy: TrackerAnnouncePolicy get() = policy

    /** Distinct tiers present, ascending. */
    val tiers: List<Int> get() = entries.map { it.tier }.distinct()

    /** Entries grouped by tier in ascending tier order. */
    val trackersByTier: Map<Int, List<TrackerConfig>> get() = entries.groupBy { it.tier }

    /** Enabled announce URLs in tier order, for the engine adapter's announce list. */
    val enabledAnnounceUrls: List<String> get() = enabledTrackers.map { it.url }

    /** Replaces the whole list (for loading persisted settings); duplicates keep the first. */
    fun replaceAll(trackers: List<TrackerConfig>) {
        entries = normalize(trackers)
    }

    /** Replaces the announce/PeX policy. */
    fun updateAnnouncePolicy(policy: TrackerAnnouncePolicy) {
        this.policy = policy
    }

    /** Toggles the "always contact all trackers" switch (both announce-all flags). */
    fun setContactAllTrackers(enabled: Boolean) {
        policy = policy.withContactAllTrackers(enabled)
    }

    /** Toggles both Peer Exchange directions together. */
    fun setPex(enabled: Boolean) {
        policy = policy.withPex(enabled)
    }

    /**
     * Validates and appends one tracker URL. The URL is trimmed and must pass [TrackerUrlPolicy];
     * [tier] must not be negative. An equivalent existing entry is reported without modifying it.
     */
    fun add(
        rawUrl: String,
        tier: Int = 0,
        enabled: Boolean = true,
        source: TrackerSource = TrackerSource.USER,
    ): TrackerAddResult {
        require(tier >= 0) { "Tracker tier must not be negative" }
        val issue = TrackerUrlValidator.issueOf(rawUrl)
        if (issue != null) return TrackerAddResult.Invalid(issue)
        val config = TrackerConfig.parse(rawUrl, tier = tier, enabled = enabled, source = source)
            ?: return TrackerAddResult.Invalid(TrackerLineError.MALFORMED_URL)
        val existing = findByKey(TrackerUrlValidator.dedupeKey(config.url))
        if (existing != null) return TrackerAddResult.AlreadyPresent(existing)
        entries = sortByTier(entries + config)
        return TrackerAddResult.Added(config)
    }

    /** Removes the entry matching [rawUrl]; true when an entry was removed. */
    fun remove(rawUrl: String): Boolean {
        val key = TrackerUrlValidator.dedupeKey(rawUrl)
        val remaining = entries.filterNot { TrackerUrlValidator.dedupeKey(it.url) == key }
        if (remaining.size == entries.size) return false
        entries = remaining
        return true
    }

    /** Enables or disables the entry matching [rawUrl]; true when the entry exists. */
    fun setEnabled(rawUrl: String, enabled: Boolean): Boolean {
        val key = TrackerUrlValidator.dedupeKey(rawUrl)
        val index = entries.indexOfFirst { TrackerUrlValidator.dedupeKey(it.url) == key }
        if (index < 0) return false
        if (entries[index].enabled != enabled) {
            entries = entries.toMutableList().also { it[index] = it[index].copy(enabled = enabled) }
        }
        return true
    }

    /** Moves the entry matching [rawUrl] to [tier], appended at the end of that tier. */
    fun moveToTier(rawUrl: String, tier: Int): Boolean {
        require(tier >= 0) { "Tracker tier must not be negative" }
        val key = TrackerUrlValidator.dedupeKey(rawUrl)
        val existing = findByKey(key) ?: return false
        val without = entries.filterNot { TrackerUrlValidator.dedupeKey(it.url) == key }
        entries = sortByTier(without + existing.copy(tier = tier))
        return true
    }

    /** Removes every tracker entry; the announce policy is unchanged. */
    fun clear() {
        entries = emptyList()
    }

    /**
     * Merges a default tracker list (one URL per non-blank line, `#`/`//` comments ignored).
     * Only missing URLs are added, with [TrackerSource.DEFAULT_LIST], at [tier]. Existing entries
     * are never overwritten or duplicated. Rejections carry the 1-based position in the input.
     */
    fun mergeDefaults(
        defaultUrls: Iterable<String>,
        tier: Int = 0,
        enabled: Boolean = true,
    ): TrackerMergeResult {
        require(tier >= 0) { "Tracker tier must not be negative" }
        val keys = entries.mapTo(HashSet()) { TrackerUrlValidator.dedupeKey(it.url) }
        val added = ArrayList<TrackerConfig>()
        val rejected = ArrayList<TrackerLineRejection>()
        var duplicates = 0
        var position = 0
        for (raw in defaultUrls) {
            position++
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) continue
            val issue = TrackerUrlValidator.issueOf(trimmed)
            if (issue != null) {
                rejected.add(TrackerLineRejection(position, issue))
                continue
            }
            val key = TrackerUrlValidator.dedupeKey(trimmed)
            if (!keys.add(key)) {
                duplicates++
                continue
            }
            val config = TrackerConfig.parse(trimmed, tier = tier, enabled = enabled, source = TrackerSource.DEFAULT_LIST)
            if (config == null) {
                rejected.add(TrackerLineRejection(position, TrackerLineError.MALFORMED_URL))
            } else {
                added.add(config)
            }
        }
        if (added.isNotEmpty()) entries = sortByTier(entries + added)
        return TrackerMergeResult(added = added, skippedDuplicates = duplicates, rejected = rejected)
    }

    /**
     * Validates [listUrl], fetches its body through [fetcher], parses it with [TrackerListParser]
     * and merges only new entries with [TrackerSource.FETCHED]. Cancellation propagates and
     * leaves the tracker list unchanged. The returned errors never include [listUrl].
     */
    suspend fun fetchAndMerge(
        listUrl: String,
        fetcher: TrackerListFetcher,
        tier: Int = 0,
        enabled: Boolean = true,
        maxEntries: Int = TrackerListParser.DEFAULT_MAX_ENTRIES,
    ): TrackerFetchResult {
        require(tier >= 0) { "Tracker tier must not be negative" }
        require(maxEntries >= 0) { "maxEntries must not be negative" }
        if (TrackerListUrlPolicy.issueOf(listUrl) != null) {
            return TrackerFetchResult.Failure(
                TorrentError(TorrentErrorCode.INVALID_TRACKER_URL, "The tracker list URL is not supported."),
            )
        }
        currentCoroutineContext().ensureActive()
        val body = try {
            fetcher.fetch(listUrl.trim())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return TrackerFetchResult.Failure(
                TorrentError(
                    TorrentErrorCode.NETWORK_UNAVAILABLE,
                    "Could not fetch the tracker list.",
                    retryable = true,
                ),
            )
        }
        currentCoroutineContext().ensureActive()
        if (body.length > MAX_LIST_BODY_CHARS) {
            return TrackerFetchResult.Failure(
                TorrentError(TorrentErrorCode.ENGINE_ERROR, "The tracker list is too large to import."),
            )
        }
        val parsed = TrackerListParser.parse(
            body = body,
            tier = tier,
            enabled = enabled,
            source = TrackerSource.FETCHED,
            maxEntries = maxEntries,
        )
        val keys = entries.mapTo(HashSet()) { TrackerUrlValidator.dedupeKey(it.url) }
        val added = ArrayList<TrackerConfig>()
        var alreadyPresent = 0
        for (config in parsed.accepted) {
            if (keys.add(TrackerUrlValidator.dedupeKey(config.url))) added.add(config) else alreadyPresent++
        }
        if (added.isNotEmpty()) entries = sortByTier(entries + added)
        return TrackerFetchResult.Success(
            added = added,
            skippedDuplicates = parsed.duplicateLines + alreadyPresent,
            rejectedLines = parsed.rejected,
            trackers = entries,
        )
    }

    private fun findByKey(key: String): TrackerConfig? =
        entries.firstOrNull { TrackerUrlValidator.dedupeKey(it.url) == key }

    private fun normalize(configs: List<TrackerConfig>): List<TrackerConfig> {
        val seen = HashSet<String>()
        val unique = ArrayList<TrackerConfig>(configs.size)
        for (config in configs) {
            if (seen.add(TrackerUrlValidator.dedupeKey(config.url))) unique.add(config)
        }
        return sortByTier(unique)
    }

    private fun sortByTier(configs: List<TrackerConfig>): List<TrackerConfig> =
        configs.sortedWith(compareBy { it.tier })

    companion object {
        /** Largest tracker-list response body (characters) accepted from [TrackerListFetcher]. */
        const val MAX_LIST_BODY_CHARS: Int = 512 * 1024
    }
}

/** Validation shared with the frozen [TrackerUrlPolicy], plus a reason per rejection. */
internal object TrackerUrlValidator {
    private val SUPPORTED_SCHEMES = setOf("udp", "http", "https")

    /** Null when [raw] is a supported tracker URL; otherwise the typed rejection reason. */
    fun issueOf(raw: String): TrackerLineError? {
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
        if (scheme !in SUPPORTED_SCHEMES) return TrackerLineError.UNSUPPORTED_SCHEME
        if (uri.host.isNullOrBlank()) return TrackerLineError.MISSING_HOST
        return if (TrackerUrlPolicy.isSupported(trimmed)) null else TrackerLineError.MALFORMED_URL
    }

    /**
     * Comparison key: lowercases scheme and host only; user info, port, path, query and
     * fragment (which may contain case-sensitive passkeys) are preserved verbatim.
     */
    fun dedupeKey(raw: String): String {
        val trimmed = raw.trim()
        val uri = try {
            URI(trimmed)
        } catch (_: URISyntaxException) {
            return trimmed
        }
        val scheme = uri.scheme?.lowercase() ?: return trimmed
        val host = uri.host?.lowercase() ?: return trimmed
        val out = StringBuilder()
        out.append(scheme).append("://")
        uri.rawUserInfo?.let { out.append(it).append('@') }
        out.append(host)
        if (uri.port != -1) out.append(':').append(uri.port)
        uri.rawPath?.let { out.append(it) }
        uri.rawQuery?.let { out.append('?').append(it) }
        uri.rawFragment?.let { out.append('#').append(it) }
        return out.toString()
    }
}

/** Fetch-URL policy for tracker lists: http/https only, host required, no embedded credentials. */
internal object TrackerListUrlPolicy {
    private val FETCHABLE_SCHEMES = setOf("http", "https")

    fun issueOf(raw: String): TrackerLineError? {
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
        if (scheme !in FETCHABLE_SCHEMES) return TrackerLineError.UNSUPPORTED_SCHEME
        if (uri.host.isNullOrBlank()) return TrackerLineError.MISSING_HOST
        if (uri.rawUserInfo != null) return TrackerLineError.EMBEDDED_CREDENTIALS
        return null
    }
}
