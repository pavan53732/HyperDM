package com.hyperdm.downloads

/**
 * Subtitle capture/save (SRT/VTT/ASS) alongside media (1DM 2.7.9). Pure, JVM-testable.
 */
object SubtitleCapture {
    val EXTENSIONS = setOf("srt", "vtt", "ass", "ssa")

    fun isSubtitle(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in EXTENSIONS
    }

    fun companionFileName(mediaFileName: String, subtitleExt: String): String {
        val stem = mediaFileName.substringBeforeLast('.')
        return "$stem.$subtitleExt"
    }
}
