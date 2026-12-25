package com.hyperdm.app.features.downloadeditor

data class ExtensionEdit(
    val fileName: String,
    val choices: List<String>,
    val requiresChoice: Boolean,
) {
    fun withExtension(extension: String): ExtensionEdit = copy(
        fileName = "${fileName.substringBeforeLast('.')}.${extension.removePrefix(".").lowercase()}",
        requiresChoice = false,
    )
}

/** Never guesses a missing extension silently; offers a probed container as the first choice. */
object FilenameExtensionEditor {
    private val supported = setOf("jpg", "jpeg", "png", "gif", "webp", "jxl", "mp4", "m4v", "mkv", "avi", "mov", "xapk", "apk", "mp3", "zip")

    fun resolve(
        typedName: String,
        suggestedName: String?,
        link: String,
        suggestedMimeType: String?,
    ): ExtensionEdit {
        val extension = typedName.substringAfterLast('.', "").lowercase()
        if (typedName.substringBeforeLast('.').isNotEmpty() && extension in supported) {
            return ExtensionEdit(typedName, emptyList(), false)
        }
        val stem = typedName.substringBeforeLast('.').ifBlank {
            suggestedName?.let { EditorFileName.sanitized(it) }?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
                ?: link.substringAfterLast('/').substringBefore('?').substringBeforeLast('.').ifBlank { "download" }
        }
        val preferred = extensionForMime(suggestedMimeType) ?: "mp4"
        val choices = (listOf(preferred, "mkv", "img", "mp3") + supported).distinct().map { ".$it" }
        return ExtensionEdit("$stem.$preferred", choices, true)
    }

    /** Extension ranked from a real HEAD Content-Type, or null when the MIME type is unknown. */
    fun extensionForMime(mimeType: String?): String? = when (mimeType?.substringBefore(';')?.trim()?.lowercase()) {
        "video/mp4" -> "mp4"
        "video/webm" -> "webm"
        "application/vnd.android.package-archive" -> "apk"
        else -> null
    }
}
