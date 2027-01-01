package com.hyperdm.app.browser

import android.content.Context
import com.hyperdm.downloads.sheet.CaptureListFilter
import com.hyperdm.downloads.sheet.CaptureMediaType
import com.hyperdm.downloads.sheet.MediaCaptureSettings
import com.hyperdm.media.MediaSnifferSkip

/** Non-secret capture preferences. Transient search text is deliberately never persisted. */
class MediaCapturePreferencesStore(context: Context) {
    private val preferences = context.getSharedPreferences("media_capture", Context.MODE_PRIVATE)

    fun read() = MediaCaptureSettings(
        captureEnabled = preferences.getBoolean("capture_enabled", true),
        pausedCaptureHosts = preferences.getStringSet("paused_capture_hosts", emptySet()).orEmpty()
            .mapNotNull(::normalizeHost).toSortedSet(),
        skippedExtensions = preferences.getStringSet("extensions", emptySet()).orEmpty().toSortedSet(),
        skippedContentTypes = preferences.getStringSet("types", emptySet()).orEmpty().toSortedSet(),
        showPageTitle = preferences.getBoolean("title", true),
        filter = CaptureListFilter(
            mediaType = CaptureMediaType.entries.getOrElse(preferences.getInt("media", 0)) { CaptureMediaType.ALL },
            minDurationSeconds = preferences.getInt("min_duration", -1).limit(),
            maxDurationSeconds = preferences.getInt("max_duration", -1).limit(),
            minSizeMiB = preferences.getFloat("min_size", -1f).positiveLimit(),
            maxSizeMiB = preferences.getFloat("max_size", -1f).positiveLimit(),
            useRegex = preferences.getBoolean("regex", false),
        ),
    )

    fun write(settings: MediaCaptureSettings) {
        preferences.edit()
            .putBoolean("capture_enabled", settings.captureEnabled)
            .putStringSet("paused_capture_hosts", settings.pausedCaptureHosts.mapNotNull(::normalizeHost).toSet())
            .putStringSet("extensions", settings.skippedExtensions)
            .putStringSet("types", settings.skippedContentTypes)
            .putInt("media", settings.filter.mediaType.ordinal)
            .putInt("min_duration", settings.filter.minDurationSeconds ?: -1)
            .putInt("max_duration", settings.filter.maxDurationSeconds ?: -1)
            .putFloat("min_size", settings.filter.minSizeMiB?.coerceIn(0.0, 1048576.0)?.toFloat() ?: -1f)
            .putFloat("max_size", settings.filter.maxSizeMiB?.coerceIn(0.0, 1048576.0)?.toFloat() ?: -1f)
            .putBoolean("regex", settings.filter.useRegex)
            .putBoolean("title", settings.showPageTitle)
            .apply()
    }

    private fun normalizeHost(host: String): String? =
        host.trim().lowercase().removeSuffix(".").takeIf { it.isNotEmpty() && it.length <= 253 }

    private fun Int.limit() = takeIf { it in 0..86400 }
    private fun Float.positiveLimit() = if (isFinite() && this >= 0f) toDouble() else null
}

fun MediaCaptureSettings.snifferSkip() = MediaSnifferSkip(skippedExtensions, skippedContentTypes)

internal fun normalizeCaptureSettings(settings: MediaCaptureSettings, extensions: String, contentTypes: String) = settings.copy(
    skippedExtensions = extensions.split(',').mapNotNull(::token).toSortedSet(),
    skippedContentTypes = contentTypes.split(',').mapNotNull(::token).toSortedSet(),
)

private fun token(value: String): String? = value.trim().trimStart('.').lowercase().removeSuffix("*").removeSuffix("/")
    .takeIf { it.length in 1..80 && it.all { c -> c.isLetterOrDigit() || c == '.' || c == '-' || c == '+' || c == '/' } }
