package com.hyperdm.browser.userscript

/** Severity of a userscript log line as forwarded by the host runtime. */
enum class UserscriptLogLevel(val wireName: String, val weight: Int) {
    DEBUG("debug", 0),
    INFO("info", 1),
    LOG("log", 2),
    WARN("warn", 3),
    ERROR("error", 4),
    ;

    companion object {
        /** Parses a wire level; unknown names fall back to [LOG]. */
        fun fromWireName(raw: String?): UserscriptLogLevel {
            val value = raw?.trim()?.lowercase() ?: return LOG
            return entries.firstOrNull { it.wireName == value } ?: LOG
        }
    }
}

/**
 * One redacted, bounded script log line attributed to a single script.
 *
 * [message] has already been passed through [UserscriptRedactor]; [truncated] is true when the
 * source line was longer than the buffer's per-line cap. [seq] is a monotonic per-buffer
 * sequence number so the app can order lines without a wall clock in this pure module.
 */
data class UserscriptLogEntry(
    val seq: Long,
    val scriptId: String,
    val level: UserscriptLogLevel,
    val message: String,
    val truncated: Boolean,
)

/**
 * Redacts sensitive tokens from userscript log text before it is stored or shown.
 *
 * Rules, applied in order:
 * 1. Control characters are replaced with spaces.
 * 2. `scheme://userinfo@host/path?query#fragment` URLs lose userinfo, query and fragment
 *    (`?…` / `#…`), keeping only scheme, host and path so page URLs with query secrets are
 *    never persisted.
 * 3. `Bearer <token>` and JWT-shaped strings become fixed placeholders.
 * 4. `key=value` / `key: value` pairs whose key names a credential become `key=[redacted]`.
 * 5. Long opaque hex/base64url runs (≥ 32 chars) become `[token]`.
 * 6. `user@example.com` email addresses become `[email]`.
 *
 * The redactor is intentionally conservative and idempotent: running it twice yields the same
 * text.
 */
object UserscriptRedactor {
    private val CONTROL = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]+")
    private val URL = Regex("(?i)\\b([a-z][a-z0-9+.-]{1,15})://[^\\s\"'<>\\[\\]{}|\\\\^`]+")
    private val BEARER = Regex("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]+")
    private val JWT = Regex("\\beyJ[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]*")
    private val SECRET_PAIR = Regex(
        "(?i)\\b(access[_-]?token|refresh[_-]?token|id[_-]?token|token|api[_-]?key|apikey|secret|password|passwd|pwd|authorization|cookie|session[_-]?id|sessionid|sig|signature|auth)\\s*([:=])(\\s*)(?:Bearer\\s+\\[token\\]|[^\\s&;,\"']+)",
    )
    private val LONG_TOKEN = Regex("\\b[A-Fa-f0-9]{32,}\\b|\\b[A-Za-z0-9_\\-]{32,}={0,2}\\b")
    private val EMAIL = Regex("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b")

    /** Returns [text] with sensitive spans replaced by fixed placeholders. */
    fun redact(text: String): String {
        if (text.isEmpty()) return text
        var out = CONTROL.replace(text, " ")
        out = URL.replace(out) { match -> redactUrlMatch(match.value) }
        out = JWT.replace(out, "[jwt]")
        out = BEARER.replace(out, "Bearer [token]")
        out = SECRET_PAIR.replace(out) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}${match.groupValues[3]}[redacted]"
        }
        out = EMAIL.replace(out, "[email]")
        out = LONG_TOKEN.replace(out, "[token]")
        return out
    }

    private fun redactUrlMatch(raw: String): String {
        val separator = raw.indexOf("://")
        if (separator <= 0) return "[url]"
        val scheme = raw.substring(0, separator).lowercase()
        val rest = raw.substring(separator + 3)
        val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) rest.length else it }
        var authority = rest.substring(0, authorityEnd)
        val atIndex = authority.lastIndexOf('@')
        if (atIndex >= 0) authority = authority.substring(atIndex + 1)
        if (authority.isEmpty()) return "[url]"
        val remainder = rest.substring(authorityEnd)
        val hashIndex = remainder.indexOf('#')
        val beforeFragment = if (hashIndex >= 0) remainder.substring(0, hashIndex) else remainder
        val queryIndex = beforeFragment.indexOf('?')
        val path = if (queryIndex >= 0) beforeFragment.substring(0, queryIndex) else beforeFragment
        return buildString {
            append(scheme)
            append("://")
            append(authority)
            if (path.isNotEmpty()) append(path)
            if (queryIndex >= 0) append("?…")
            if (hashIndex >= 0) append("#…")
        }
    }
}

/**
 * Bounded, redacted, per-script attributed log ring buffer.
 *
 * Caps:
 * - [maxEntries]: total retained entries across all scripts; the oldest entry is dropped first.
 * - [maxLineChars]: per-entry cap after redaction; longer lines are cut and flagged `truncated`.
 * - [maxTotalChars]: total retained characters; oldest entries are dropped until it fits.
 * - [maxEntriesPerScript]: per-script cap; the script's oldest entry is dropped first.
 *
 * The buffer never touches a clock, network or Android API.
 */
class UserscriptLogBuffer(
    val maxEntries: Int = 400,
    val maxLineChars: Int = 512,
    val maxTotalChars: Int = 64 * 1024,
    val maxEntriesPerScript: Int = 200,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
        require(maxLineChars > 0) { "maxLineChars must be positive" }
        require(maxTotalChars > 0) { "maxTotalChars must be positive" }
        require(maxEntriesPerScript > 0) { "maxEntriesPerScript must be positive" }
    }

    private val entries = ArrayDeque<UserscriptLogEntry>()
    private var seq = 0L
    private var totalChars = 0
    private var droppedCount = 0L

    /** Number of retained entries. */
    val size: Int
        @Synchronized get() = entries.size

    /** Retained character total. */
    val retainedChars: Int
        @Synchronized get() = totalChars

    /** Number of entries evicted because of the caps. */
    val dropped: Long
        @Synchronized get() = droppedCount

    /**
     * Appends one line for [scriptId]. The message is redacted, control characters are removed,
     * the line is truncated to [maxLineChars], and the caps are enforced. Returns the retained
     * entry, or `null` when the line was empty after cleaning or the script id is invalid.
     */
    @Synchronized
    fun append(
        scriptId: String,
        level: UserscriptLogLevel,
        message: String,
    ): UserscriptLogEntry? {
        if (!UserscriptRuntimeLimits.isValidId(scriptId)) return null
        val cleaned = UserscriptRedactor.redact(message).trim()
        if (cleaned.isEmpty()) return null
        val truncated = cleaned.length > maxLineChars
        val body = if (truncated) cleaned.substring(0, maxLineChars - 1).trimEnd() + "…" else cleaned
        if (body.isEmpty()) return null
        val entry = UserscriptLogEntry(seq++, scriptId, level, body, truncated)
        entries.addLast(entry)
        totalChars += body.length
        enforceCaps(keep = entry)
        return if (entry in entries) entry else null
    }

    /** All retained entries, oldest first. */
    @Synchronized
    fun entries(): List<UserscriptLogEntry> = entries.toList()

    /** Retained entries for one script, oldest first. */
    @Synchronized
    fun entriesFor(scriptId: String): List<UserscriptLogEntry> =
        entries.filter { it.scriptId == scriptId }

    /** Number of retained entries for one script. */
    @Synchronized
    fun countFor(scriptId: String): Int = entries.count { it.scriptId == scriptId }

    /** Removes every entry for [scriptId] and returns how many were dropped. */
    @Synchronized
    fun clearFor(scriptId: String): Int {
        val before = entries.size
        val kept = entries.filter { it.scriptId != scriptId }
        if (kept.size == before) return 0
        entries.clear()
        // Recompute the character total; the retained list is already bounded.
        totalChars = 0
        for (entry in kept) {
            entries.addLast(entry)
            totalChars += entry.message.length
        }
        return before - kept.size
    }

    /** Removes every entry (clear-with-data) and returns how many were dropped. */
    @Synchronized
    fun clear(): Int {
        val removed = entries.size
        entries.clear()
        totalChars = 0
        return removed
    }

    private fun enforceCaps(keep: UserscriptLogEntry) {
        // Per-script cap: drop this script's oldest lines first.
        while (entries.count { it.scriptId == keep.scriptId } > maxEntriesPerScript) {
            val oldest = entries.firstOrNull { it.scriptId == keep.scriptId } ?: break
            if (oldest === keep) break
            removeEntry(oldest)
        }
        while (entries.size > maxEntries) {
            val oldest = entries.firstOrNull() ?: break
            if (oldest === keep) break
            removeEntry(oldest)
        }
        while (totalChars > maxTotalChars && entries.size > 1) {
            val oldest = entries.firstOrNull() ?: break
            if (oldest === keep) break
            removeEntry(oldest)
        }
    }

    private fun removeEntry(entry: UserscriptLogEntry) {
        if (entries.remove(entry)) {
            totalChars -= entry.message.length
            droppedCount++
        }
    }
}
