package com.hyperdm.downloads.transport

/**
 * Overflow-safe byte-range primitives, separated from shared HTTP I/O for isolated JVM testing.
 * Integration may use [lengthOf] after ResumeValidator's existing 206 structural checks.
 */
object HttpTransportScopePolicy {
    /** Returns a total only for a valid bounded 206 representation range, never for `*` or invalid data. */
    fun totalFromContentRange(header: String?): Long? {
        val match = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(header?.trim().orEmpty())
            ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull() ?: return null
        if (end < start || total <= end) return null
        if (lengthOf(start, end) == null) return null
        return total
    }

    /** Null instead of `end - start + 1` when the inclusive length cannot fit in a Long. */
    fun lengthOf(start: Long, end: Long): Long? {
        if (start < 0 || end < start || end - start == Long.MAX_VALUE) return null
        return end - start + 1
    }

    fun rangeHeader(offset: Long, length: Long): String? {
        if (offset < 0 || length <= 0L) return null
        if (length > Long.MAX_VALUE - offset) return null
        return "bytes=$offset-${offset + length - 1}"
    }
}
