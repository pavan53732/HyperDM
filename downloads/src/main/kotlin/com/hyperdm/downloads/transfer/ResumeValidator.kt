package com.hyperdm.downloads.transfer

import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * Entity-validator negotiation for byte-range resume (RFC 7232/7233).
 *
 * A resume attempt may use a strong ETag or a Last-Modified date as the validator for
 * `If-Range`. A strong validator is preferred; Last-Modified is used only when no strong ETag
 * exists. If neither is usable the transfer must start from the beginning.
 */
object ResumeValidator {

    /** A strong ETag: a quoted opaque tag without the W/ prefix (RFC 7232 section 2.3.1). */
    private val strongEtagRe = Regex("\"[^\"]*\"")

    /** A weak ETag (W/ prefix); never valid for If-Range. */
    private val weakEtagRe = Regex("W/\"[^\"]*\"")

    /** `bytes start-end/total` or `bytes start-end` plus an asterisk total (RFC 7233 section 4.2). */
    private val contentRangeRe = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+|\\*)")

    /** A persisted entity validator captured from a successful full response. */
    data class EntityValidator(
        val etag: String? = null,
        val lastModified: String? = null,
    ) {
        /** True when at least one validator can be used with `If-Range`. */
        val exists: Boolean get() = isStrongEtag(etag) || isHttpDate(lastModified)

        /** The value to send in `If-Range`: a valid ETag, else the Last-Modified date. */
        val ifRangeValue: String?
            get() = etag?.takeIf { isStrongEtag(it) } ?: lastModified?.takeIf { isHttpDate(it) }
    }

    fun parseEtag(value: String?): String? = value?.trim()?.takeIf { isStrongEtag(it) }

    fun isStrongEtag(value: String?): Boolean = !value.isNullOrEmpty() && strongEtagRe.matches(value)

    fun isWeakEtag(value: String?): Boolean = !value.isNullOrEmpty() && weakEtagRe.matches(value)

    /** RFC 7231 HTTP-date (IMF-fixdate form), e.g. `Sun, 06 Nov 1994 08:49:37 GMT`. */
    fun isHttpDate(value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        return try {
            OffsetDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME)
            true
        } catch (_: DateTimeParseException) {
            false
        }
    }

    /** A parsed `Content-Range` header. [total] is null for the asterisk-total form. */
    data class ContentRange(val start: Long, val end: Long, val total: Long?)

    fun parseContentRange(value: String?): ContentRange? {
        val groups = contentRangeRe.matchEntire(value?.trim().orEmpty())?.groupValues ?: return null
        val start = groups[1].toLongOrNull() ?: return null
        val end = groups[2].toLongOrNull() ?: return null
        val total = groups[3].takeIf { it != "*" }?.toLongOrNull()
        return ContentRange(start, end, total)
    }

    /**
     * Validates a 206 body against the requested offset:
     * - the range must start exactly at [offset];
     * - the range must be well-formed (`end >= start`, and when a total is present it must be
     *   greater than `end`);
     * - the body length must match the advertised range when known.
     *
     * Returns the total size when the partial is usable, else null (caller falls back to a full
     * request, including for malformed `Content-Range`).
     */
    fun validatePartial(
        contentRange: String?,
        offset: Long,
        bodyLength: Long,
    ): Long? {
        val range = parseContentRange(contentRange) ?: return null
        if (range.start != offset) return null
        if (range.end < range.start) return null
        val total = range.total
        if (total != null && total <= range.end) return null
        val expected = range.end - range.start + 1
        if (bodyLength != -1L && bodyLength != expected) return null
        return total ?: (range.end + 1).takeIf { offset > 0 } ?: return null
    }
}
