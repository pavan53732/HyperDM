package com.hyperdm.storage.media

/**
 * Storage facade over the shared filename policy in `:downloads` (2.8.20, 2.5.15). The policy
 * strips hidden/bidirectional characters that disguise extensions and removes reserved characters.
 */
object FilenameSanitizer {
    private val SPOOFING = Regex("[\\p{Cf}\\p{Cc}\\x{FE00}-\\x{FE0F}\\x{E0000}-\\x{E00FF}]")
    private val ISOLATES = Regex("[\\u2028\\u2029]")

    /** Characters that are unsafe in file names on Android media volumes and Windows-style paths. */
    private val FORBIDDEN_CHARS = charArrayOf('\\', '/', ':', '*', '?', '"', '<', '>', '|')

    /** A file name is limited to 255 bytes on common Android/media filesystems. */
    private const val MAX_NAME_BYTES = 255

    /**
     * Returns a publish-safe name derived from [raw]. Falls back to [fallback] when nothing
     * usable remains. The result is never blank, never `.` or `..`, has no control or
     * forbidden characters, no leading/trailing whitespace or dots, and fits 255 UTF-8
     * bytes while keeping the final extension.
     */
    fun sanitize(raw: String, fallback: String = "video.mp4"): String {
        val valid = raw.withoutUnpairedSurrogates()
        val cleaned = SPOOFING.replace(ISOLATES.replace(valid, ""), "")
            .map { c -> if (c in FORBIDDEN_CHARS || c.isISOControl()) ' ' else c }
            .joinToString("")
            .replace(Regex("[\\s\\p{Z}]+"), " ")
            .trim(' ', '.')
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return sanitize(fallback)
        return enforceByteLimit(cleaned) ?: sanitize(fallback)
    }

    /**
     * Returns [base] when it is not in [taken]; otherwise appends an incrementing
     * " (n)" suffix before the extension so concurrent or repeated publication never
     * collides. Comparison is exact and case-sensitive.
     */
    fun unique(base: String, taken: Collection<String>): String {
        if (base !in taken) return base
        val (stem, extension) = splitStemExtension(base)
        val suffix = if (extension.isEmpty()) "" else "." + extension
        var n = 2
        while (true) {
            val candidate = "$stem ($n)$suffix"
            if (candidate !in taken) return candidate
            n++
        }
    }

    /** Splits a name into its stem and final extension (without the dot). */
    internal fun splitStemExtension(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) name to "" else name.substring(0, dot) to name.substring(dot + 1)
    }

    private fun enforceByteLimit(name: String): String? {
        if (name.toByteArray(Charsets.UTF_8).size <= MAX_NAME_BYTES) return name
        val (stem, extension) = splitStemExtension(name)
        val suffix = if (extension.isEmpty()) "" else "." + extension
        val budget = MAX_NAME_BYTES - suffix.toByteArray(Charsets.UTF_8).size
        if (budget <= 0) return null
        val kept = StringBuilder()
        var used = 0
        var index = 0
        while (index < stem.length) {
            val codePoint = stem.codePointAt(index)
            // A surrogate here can only be unpaired: never copy an invalid code point.
            if (Character.getType(codePoint) == Character.SURROGATE.toInt()) break
            val size = utf8Size(codePoint)
            if (used + size > budget) break
            kept.appendCodePoint(codePoint)
            used += size
            index += Character.charCount(codePoint)
        }
        val trimmed = kept.toString().trimEnd(' ', '.')
        return if (trimmed.isEmpty()) null else trimmed + suffix
    }

    /** UTF-8 length of one valid Unicode code point. */
    private fun utf8Size(codePoint: Int): Int = when {
        codePoint < 0x80 -> 1
        codePoint < 0x800 -> 2
        codePoint < 0x10000 -> 3
        else -> 4
    }

    /** Drops unpaired UTF-16 surrogates so the result is always valid Unicode text. */
    private fun String.withoutUnpairedSurrogates(): String {
        if (none { Character.isSurrogate(it) }) return this
        val out = StringBuilder(length)
        var index = 0
        while (index < length) {
            val c = this[index]
            if (Character.isHighSurrogate(c) && index + 1 < length && Character.isLowSurrogate(this[index + 1])) {
                out.append(c).append(this[index + 1])
                index += 2
            } else if (Character.isSurrogate(c)) {
                index++
            } else {
                out.append(c)
                index++
            }
        }
        return out.toString()
    }
}
