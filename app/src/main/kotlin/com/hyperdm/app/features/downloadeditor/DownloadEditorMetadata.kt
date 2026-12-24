package com.hyperdm.app.features.downloadeditor



/** Validation shared by the editor and the head-probed save-as choice. */
object EditorFileName {
    fun safe(name: String): Boolean = name.isNotBlank() && name.length <= 255 &&
        !name.any { it in "/\\<>:\"|?*" || it.code < 32 } &&
        name !in setOf(".", "..") && !name.endsWith(' ') &&
        name.substringBefore('.').trimEnd(' ', '.').uppercase().let { stem ->
            stem.isNotEmpty() && stem !in setOf("CON", "PRN", "AUX", "NUL", "CLOCK$") &&
                !(stem.length == 4 && (stem.startsWith("COM") || stem.startsWith("LPT")) && stem[3].isDigit())
        }

    fun sanitized(value: String): String = value.replace(Regex("[/\\\\<>:\"|?*\\p{Cntrl}]"), "_")
        .trim().trimEnd('.', ' ').take(255).ifBlank { "download" }
}

