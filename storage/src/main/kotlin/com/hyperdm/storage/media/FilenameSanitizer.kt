package com.hyperdm.storage.media

/**
 * Best-effort filename normalization applied before publication into any destination.
 *
 * MediaStore, document providers, and the app-private staging directory each enforce
 * different character rules; this sanitizer keeps one contract so a file published
 * through any destination gets a valid, user-recognizable name. Actual filesystem and
 * provider enforcement is device behavior and is not verified here (see
 * [com.hyperdm.storage.background.ApiVerificationMatrix]).
 */
object FilenameSanitizer {

    /** Characters that are unsafe in file names on Android media volumes and Windows-style paths. */
    private val FORBIDDEN_CHARS = charArrayOf('\\', '/', ':', '*', '?', '"', '<', '>', '|')

    /** Invisible / bidirectional-control characters stripped so they cannot disguise an extension. */
    private val HIDDEN_CHARS: Set<Char> = setOf(
        '\u00AD', '\u034F', '\u061C', '\u115F', '\u1160', '\u17B4', '\u17B5',
        '\u180E', '\u200B', '\u200C', '\u200D', '\u200E', '\u200F',
        '\u202A', '\u202B', '\u202C', '\u202D', '\u202E',
        '\u2060', '\u2061', '\u2062', '\u2063', '\u2064', '\u2066', '\u2067', '\u2068', '\u2069',
        '\u206A', '\u206B', '\u206C', '\u206D', '\u206E', '\u206F',
        '\u3164', '\uFEFF', '\uFFA0',
    )

    /** A file name is limited to 255 bytes on common Android/media filesystems. */
    private const val MAX_NAME_BYTES = 255

    /**
     * Returns a publish-safe name derived from [raw]. Falls back to [fallback] when nothing
     * usable remains. The result is never blank, never `.` or `..`, has no control or
     * forbidden characters, no leading/trailing whitespace or dots, and fits 255 UTF-8
     * bytes while keeping the final extension.
     */
    fun sanitize(raw: String, fallback: String = "video.mp4"): String {
        // Strip zero-width / bidirectional / other invisible characters that can disguise
        // a file extension (e.g. "photo\u202Egpj.exe" rendering as "photoexe.jpg").
        val withoutHidden = raw.filterNot { it in HIDDEN_CHARS }
        val cleaned = withoutHidden
            .map { c -> if (c in FORBIDDEN_CHARS || c.isISOControl()) ' ' else c }
            .joinToString("")
            .replace(Regex("\\s+"), " ")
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
        var kept = ""
        for (ch in stem) {
            val candidate = kept + ch
            if (candidate.toByteArray(Charsets.UTF_8).size > budget) break
            kept = candidate
        }
        return if (kept.isEmpty()) null else kept + suffix
    }
}
