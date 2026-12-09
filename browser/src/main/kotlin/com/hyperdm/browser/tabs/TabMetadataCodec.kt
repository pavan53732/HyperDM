package com.hyperdm.browser.tabs

import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.session.TabMetadata
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Bounded, line-based codec for durable [TabMetadata].
 *
 * Format (UTF-8, LF line endings):
 *
 * ```
 * hyperdm-tabs v1
 * <tabId>\t<documentId>\t<url>\t<title>\t<lastActivityAtEpochMs>\t<privacyMode>
 * ...
 * ```
 *
 * Every field is percent-encoded with [URLEncoder] so a URL or title containing a tab,
 * newline, pipe, or any other separator round-trips exactly. Only ordinary tabs are encoded;
 * private metadata never reaches the output. Decoding is defensive: a malformed line is
 * skipped instead of failing the whole file, and the output is always bounded.
 *
 * Deterministic limits:
 * - at most [MAX_ENTRIES] tabs, in input order;
 * - [MAX_URL_CHARS] for the URL and [MAX_TITLE_CHARS] for the title, truncated without
 *   splitting a surrogate pair;
 * - [MAX_ID_CHARS] for `tabId` and `documentId`; an entry whose id exceeds it is skipped
 *   (identity must stay exact) and does not consume an entry slot;
 * - at most [MAX_ENCODED_CHARS] characters in total; encoding stops at the first entry
 *   that would cross the budget, and decoding ignores anything past it.
 *
 * A decoded entry is always [PrivacyMode.NORMAL]: lines marked `PRIVATE` (or with an
 * unknown mode) are dropped so private metadata can never be restored from disk.
 */
object TabMetadataCodec {

    /** Version header of the current format; an unknown version decodes to an empty list. */
    const val HEADER: String = "hyperdm-tabs v1"

    /** Maximum number of tab entries kept by either direction. */
    const val MAX_ENTRIES: Int = 1000

    /** Maximum URL length in characters. */
    const val MAX_URL_CHARS: Int = 8192

    /** Maximum title length in characters. */
    const val MAX_TITLE_CHARS: Int = 512

    /** Maximum `tabId` or `documentId` length in characters. */
    const val MAX_ID_CHARS: Int = 256

    /** Maximum encoded size in characters; the encoding is ASCII-only, so also bytes. */
    const val MAX_ENCODED_CHARS: Int = 8 * 1024 * 1024

    private const val CHARSET = "UTF-8"
    private const val FIELD_SEPARATOR = "\t"
    private const val FIELD_COUNT = 6

    /**
     * Encodes ordinary tabs into the durable text form.
     *
     * Private entries are filtered out, entries are capped at [MAX_ENTRIES] in input order,
     * and the result never exceeds [MAX_ENCODED_CHARS]. An entry with an oversized id is
     * skipped; oversized URL/title values are truncated.
     */
    fun encode(tabs: List<TabMetadata>): String {
        val builder = StringBuilder(HEADER).append('\n')
        var count = 0
        for (tab in tabs) {
            if (tab.isPrivate) continue
            if (count >= MAX_ENTRIES) break
            if (tab.tabId.isBlank() || tab.tabId.length > MAX_ID_CHARS) continue
            if (tab.documentId.length > MAX_ID_CHARS) continue

            val line = encodeLine(tab)
            if (builder.length + line.length + 1 > MAX_ENCODED_CHARS) break
            builder.append(line).append('\n')
            count++
        }
        return builder.toString()
    }

    /**
     * Decodes tabs from [encoded].
     *
     * Returns an empty list for empty input, a missing/unknown [HEADER], or unreadable
     * content. Malformed lines, private lines, entries past [MAX_ENTRIES], and bytes past
     * [MAX_ENCODED_CHARS] are skipped; the surviving entries keep their input order.
     */
    fun decode(encoded: String): List<TabMetadata> {
        if (encoded.isEmpty()) return emptyList()

        var sawHeader = false
        var consumed = 0
        val result = ArrayList<TabMetadata>()

        for (rawLine in encoded.lineSequence()) {
            // Never process a line that would push us past the total budget.
            val remaining = MAX_ENCODED_CHARS - consumed
            if (remaining <= 0 || rawLine.length + 1 > remaining) break
            consumed += rawLine.length + 1

            val line = rawLine.trimEnd('\r')
            if (line.isBlank()) continue

            if (!sawHeader) {
                if (line != HEADER) return emptyList()
                sawHeader = true
                continue
            }
            if (result.size >= MAX_ENTRIES) break

            decodeLine(line)?.let(result::add)
        }
        return if (sawHeader) result else emptyList()
    }

    private fun encodeLine(tab: TabMetadata): String = listOf(
        tab.tabId,
        tab.documentId,
        truncate(tab.url, MAX_URL_CHARS),
        truncate(tab.title, MAX_TITLE_CHARS),
        tab.lastActivityAtEpochMs.toString(),
        tab.privacyMode.name,
    ).joinToString(FIELD_SEPARATOR) { URLEncoder.encode(it, CHARSET) }

    private fun decodeLine(line: String): TabMetadata? {
        val parts = line.split(FIELD_SEPARATOR)
        if (parts.size != FIELD_COUNT) return null

        val fields = parts.map { decodeField(it) ?: return null }
        val tabId = fields[0]
        val documentId = fields[1]
        if (tabId.isBlank() || tabId.length > MAX_ID_CHARS) return null
        if (documentId.length > MAX_ID_CHARS) return null

        val lastActivityAtEpochMs = fields[4].toLongOrNull() ?: return null
        // Only ordinary tabs are restorable; PRIVATE or an unknown mode is treated as corrupt.
        if (fields[5] != PrivacyMode.NORMAL.name) return null

        return TabMetadata(
            tabId = tabId,
            documentId = documentId,
            url = truncate(fields[2], MAX_URL_CHARS),
            title = truncate(fields[3], MAX_TITLE_CHARS),
            privacyMode = PrivacyMode.NORMAL,
            lastActivityAtEpochMs = lastActivityAtEpochMs,
        )
    }

    private fun decodeField(value: String): String? = try {
        URLDecoder.decode(value, CHARSET)
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Cuts [value] to [maxChars] without splitting a surrogate pair. */
    private fun truncate(value: String, maxChars: Int): String {
        if (value.length <= maxChars) return value
        var end = maxChars
        if (end > 0 && value[end - 1].isHighSurrogate()) end--
        return value.substring(0, end)
    }
}
