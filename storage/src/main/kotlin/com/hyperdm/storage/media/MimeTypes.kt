package com.hyperdm.storage.media

import java.util.Locale

/**
 * MIME inference for published files.
 *
 * The table covers the containers and codecs HyperDM transfers and remuxes today.
 * Unknown extensions fall back to [FALLBACK]. Device callers may supply a platform
 * lookup (e.g. `MimeTypeMap`) for extensions outside the table; that lookup is a
 * device behavior and is not exercised by JVM tests.
 */
object MimeTypes {

    const val FALLBACK: String = "application/octet-stream"

    private val TABLE: Map<String, String> = mapOf(
        // Video containers.
        "mp4" to "video/mp4",
        "m4v" to "video/x-m4v",
        "mkv" to "video/x-matroska",
        "webm" to "video/webm",
        "mov" to "video/quicktime",
        "avi" to "video/x-msvideo",
        "flv" to "video/x-flv",
        "ts" to "video/mp2t",
        "3gp" to "video/3gpp",
        "wmv" to "video/x-ms-wmv",
        // Audio containers.
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "aac" to "audio/aac",
        "ogg" to "audio/ogg",
        "oga" to "audio/ogg",
        "opus" to "audio/opus",
        "flac" to "audio/flac",
        "wav" to "audio/wav",
        "wma" to "audio/x-ms-wma",
        "amr" to "audio/amr",
        // Subtitle and sidecar formats.
        "srt" to "application/x-subrip",
        "vtt" to "text/vtt",
        "ass" to "text/x-ssa",
        "ssa" to "text/x-ssa",
        "txt" to "text/plain",
        "json" to "application/json",
    )

    /**
     * Infers the MIME type for [name] from its extension. [platformLookup] receives the
     * lowercased extension and returns a MIME type or null; it is consulted only when the
     * built-in table has no entry and is meant to wrap `MimeTypeMap` on device.
     */
    fun inferForName(name: String, platformLookup: ((String) -> String?)? = null): String {
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val fromTable = TABLE[extension]
        if (fromTable != null) return fromTable
        if (platformLookup != null) {
            val byPlatform = platformLookup(extension)
            if (!byPlatform.isNullOrBlank()) return byPlatform
        }
        return FALLBACK
    }
}
