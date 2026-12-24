package com.hyperdm.downloads

/**
 * File-name rules for post-completion automation (2.19.5): rename with an optional prefix while
 * keeping the extension, and map a custom extension. Pure and JVM-testable.
 */
object AutomationNaming {

    /**
     * Applies [prefix] to [original] and keeps its extension. A blank prefix returns the
     * original name. Unsafe path separators in the prefix are replaced with a dash.
     */
    fun rename(original: String, prefix: String): String {
        val cleanPrefix = prefix.trim().replace('/', '-').replace('\\', '-')
        if (cleanPrefix.isEmpty()) return original
        return cleanPrefix + original
    }

    /** Renames with [prefix], then maps [extension] when it is plausible. */
    fun finalName(original: String, prefix: String, extension: String): String {
        val renamed = rename(original, prefix)
        return if (extension.isBlank()) renamed else remapExtension(renamed, extension)
    }

    /**
     * Replaces the extension of [original] with [newExtension] when it is plausible; otherwise
     * returns the name unchanged.
     */
    fun remapExtension(original: String, newExtension: String): String {
        if (!DownloadFileTypes.isPlausible(newExtension)) return original
        val current = DownloadFileTypes.extensionFrom(original)
        val base = if (current != null) original.dropLast(current.length) else original
        if (base.isBlank()) return original
        return base + "." + newExtension.trim().removePrefix(".").lowercase()
    }
}
