package com.hyperdm.downloads

/**
 * Duplicate filename handling (1DM 2.8.8). Pure, JVM-testable.
 * Auto-rename with " (n)" suffix, or keep original name on overwrite.
 */
object DuplicateFilename {
    fun resolve(requested: String, existing: Collection<String>, overwrite: Boolean): String {
        if (overwrite) return requested
        if (requested !in existing) return requested
        val (stem, ext) = split(requested)
        val suffix = if (ext.isEmpty()) "" else ".$ext"
        var n = 2
        while (true) {
            val candidate = "$stem ($n)$suffix"
            if (candidate !in existing) return candidate
            n++
        }
    }

    private fun split(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) name to "" else name.substring(0, dot) to name.substring(dot + 1)
    }
}
