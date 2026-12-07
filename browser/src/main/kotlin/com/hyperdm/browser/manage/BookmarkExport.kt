package com.hyperdm.browser.manage

/**
 * A record parsed from a bookmark export. It intentionally carries no URL: exports omit URLs so
 * credential material and signed tokens can never leave the device.
 */
data class ImportedBookmark(
    val urlLabel: String,
    val title: String,
    val savedAtEpochMs: Long,
)

/**
 * Bounded, synthetic-safe bookmark export.
 *
 * Format (one JSON object per line):
 *   {"v":1,"label":"example.com/…","title":"Example","ts":1700000000000}
 *
 * Export invariants:
 * - Labels are redacted `host/…` values; raw URLs are never exported (so signed tokens and
 *   credential material cannot leak).
 * - Titles are sanitized; timestamps are plain numbers.
 * - At most [MAX_ROWS] records export; lines are capped at [MAX_LINE_LENGTH].
 *
 * Import boundary:
 * - Only this closed format is accepted. Lines outside the format, over-length lines, or lines
 *   containing URL/credential-like material ("://", "@") are skipped.
 * - Imported records carry no URL, so they are display/reference records; restoring a bookmark's
 *   source page requires a fresh user-open action.
 */
object BookmarkExport {

    const val FORMAT_VERSION = 1
    const val MAX_ROWS = 1000
    const val MAX_LINE_LENGTH = 512

    fun export(bookmarks: List<Bookmark>): String {
        val sb = StringBuilder()
        for (b in bookmarks.take(MAX_ROWS)) {
            val line = buildString {
                append("{\"v\":").append(FORMAT_VERSION)
                append(",\"label\":\"").append(escape(b.urlLabel)).append('"')
                append(",\"title\":\"").append(escape(b.title)).append('"')
                append(",\"ts\":").append(b.savedAtEpochMs)
                append('}')
            }
            if (line.length > MAX_LINE_LENGTH) continue
            sb.append(line).append('\n')
        }
        return sb.toString()
    }

    fun import(text: String?): List<ImportedBookmark> {
        if (text.isNullOrBlank()) return emptyList()
        val out = mutableListOf<ImportedBookmark>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.length > MAX_LINE_LENGTH) continue
            parseLine(line)?.let { imported ->
                if (out.size < MAX_ROWS) out += imported
            }
        }
        return out
    }

    private fun parseLine(line: String): ImportedBookmark? {
        if (!line.startsWith("{\"v\":1,") || !line.endsWith("}")) return null
        if (line.contains("://") || line.contains("@")) return null
        val label = quotedField(line, "\"label\":") ?: return null
        val title = quotedField(line, "\"title\":") ?: return null
        val ts = longField(line, "\"ts\":") ?: return null
        if (label.isEmpty() || label.contains(' ') || !label.endsWith("/…")) return null
        return ImportedBookmark(label, title, ts)
    }

    private fun quotedField(line: String, prefix: String): String? {
        val start = line.indexOf(prefix) + prefix.length
        if (start < prefix.length || start >= line.length || line[start] != '"') return null
        val sb = StringBuilder()
        var i = start + 1
        while (i < line.length) {
            val c = line[i]
            if (c == '\\') {
                if (i + 1 >= line.length) return null
                val n = line[i + 1]
                when (n) {
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    'u' -> {
                        if (i + 5 >= line.length) return null
                        val hex = line.substring(i + 2, i + 6)
                        i += 4
                        val ch = runCatching { hex.toInt(16).toChar() }.getOrNull() ?: return null
                        sb.append(ch)
                    }
                    else -> return null
                }
                i += 2
            } else if (c == '"') {
                return sb.toString()
            } else {
                sb.append(c)
                i += 1
            }
        }
        return null
    }

    private fun longField(line: String, prefix: String): Long? {
        val start = line.indexOf(prefix) + prefix.length
        if (start < prefix.length) return null
        val comma = line.indexOf(',', start)
        val brace = line.indexOf('}', start)
        val end = when {
            comma >= 0 && brace >= 0 -> minOf(comma, brace)
            comma >= 0 -> comma
            brace >= 0 -> brace
            else -> -1
        }
        if (end < start) return null
        return line.substring(start, end).trim().toLongOrNull()
    }

    private fun escape(s: String): String = buildString {
        for (ch in s) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (Character.isISOControl(ch)) append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
    }
}
