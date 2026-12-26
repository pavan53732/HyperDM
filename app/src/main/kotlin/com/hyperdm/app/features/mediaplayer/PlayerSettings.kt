package com.hyperdm.app.features.mediaplayer

/**
 * Pure player settings mappings and playback policies (2.12.2–2.12.5, 2.12.8).
 * Every constant here is a plain JVM value so unit tests never load Android/Media3 classes.
 */
enum class AspectRatioMode(val code: String, val resizeMode: Int, val forcedAspectRatio: Float?) {
    FIT("fit", 0, null),          // AspectRatioFrameLayout.RESIZE_MODE_FIT
    FILL("fill", 3, null),        // RESIZE_MODE_FILL
    ZOOM("zoom", 4, null),        // RESIZE_MODE_ZOOM
    FIXED_16_9("16_9", 0, 16f / 9f),
    FIXED_4_3("4_3", 0, 4f / 3f),
    ;

    companion object {
        fun fromCode(code: String?): AspectRatioMode = entries.firstOrNull { it.code == code } ?: FIT
    }
}

enum class PlaybackFailureKind { NONE, NETWORK, HTTP_SOURCE, PARSING, DECODING, AUDIO_TRACK, DRM, IO_LOCAL, UNKNOWN }

enum class GestureZone { BRIGHTNESS, SEEK, VOLUME }

enum class HoldAction { BOOST_SPEED, FAST_SEEK }

data class RefreshModeOption(val modeId: Int, val refreshRateHz: Float)

object PlayerSettingsLogic {
    val SUPPORTED_SPEEDS: List<Float> = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 3f, 4f)
    val DOUBLE_TAP_SEEK_OPTIONS: List<Int> = listOf(5, 10, 15, 30, 60)
    val ASPECT_CYCLE: List<AspectRatioMode> = AspectRatioMode.entries
    const val MIN_ZOOM = 1f
    const val MAX_ZOOM = 3f
    const val MIN_VOLUME_BOOST = 1f
    const val MAX_VOLUME_BOOST = 3f
    const val REPEAT_MODE_OFF = 0
    const val REPEAT_MODE_ONE = 1

    fun sanitizeSpeed(speed: Float): Float =
        if (!speed.isFinite()) 1f else speed.coerceIn(0.25f, 4f)

    /** Steps to next/previous supported speed, wrapping around. */
    fun nextSpeed(current: Float, forward: Boolean = true): Float {
        val clean = sanitizeSpeed(current)
        val exactIndex = SUPPORTED_SPEEDS.indexOfFirst { kotlin.math.abs(it - clean) < 0.001f }
        if (exactIndex >= 0) {
            val size = SUPPORTED_SPEEDS.size
            return SUPPORTED_SPEEDS[(exactIndex + (if (forward) 1 else -1)).floorMod(size)]
        }
        return if (forward) {
            SUPPORTED_SPEEDS.firstOrNull { it > clean + 0.001f } ?: SUPPORTED_SPEEDS.first()
        } else {
            SUPPORTED_SPEEDS.lastOrNull { it < clean - 0.001f } ?: SUPPORTED_SPEEDS.last()
        }
    }

    private fun Int.floorMod(mod: Int): Int = ((this % mod) + mod) % mod

    fun repeatModeFor(loop: Boolean): Int = if (loop) REPEAT_MODE_ONE else REPEAT_MODE_OFF

    fun sanitizeZoom(zoom: Float): Float = if (!zoom.isFinite()) 1f else zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)

    fun sanitizeVolumeBoost(boost: Float): Float =
        if (!boost.isFinite()) 1f else boost.coerceIn(MIN_VOLUME_BOOST, MAX_VOLUME_BOOST)

    /** Maps volume boost multiplier (1.0..3.0x) to LoudnessEnhancer target gain in millibels (0..2000 mB). */
    fun volumeBoostToGainMillibels(boost: Float): Int {
        val clean = sanitizeVolumeBoost(boost)
        return kotlin.math.round((clean - 1f) * 1000f).toInt().coerceIn(0, 2000)
    }

    fun sanitizeDoubleTapSeekSeconds(seconds: Int): Int = seconds.coerceIn(5, 120)

    fun sanitizeTouchHoldSpeed(speed: Float): Float = if (!speed.isFinite()) 2f else speed.coerceIn(1.25f, 4f)

    /** Left 30% = brightness, center 40% = seek, right 30% = volume (2.12.4). */
    fun gestureZoneForHorizontalFraction(fraction: Float): GestureZone = when {
        fraction < 0.30f -> GestureZone.BRIGHTNESS
        fraction < 0.70f -> GestureZone.SEEK
        else -> GestureZone.VOLUME
    }

    /** Double-tap on left half seeks backward; right half seeks forward (2.12.4). */
    fun doubleTapSeekDeltaMs(tapHorizontalFraction: Float, seekSeconds: Int): Long {
        val seconds = sanitizeDoubleTapSeekSeconds(seekSeconds).toLong()
        return if (tapHorizontalFraction < 0.5f) -seconds * 1000L else seconds * 1000L
    }

    fun clampSeekMs(targetMs: Long, durationMs: Long): Long {
        val safeTarget = targetMs.coerceAtLeast(0L)
        // Media3 C.TIME_UNSET is Long.MIN_VALUE + 1, so guard non-positive duration.
        return if (durationMs <= 0L) safeTarget else safeTarget.coerceAtMost(durationMs)
    }

    /** Brightness in window stays within valid device window range [0.02, 1.0] (2.12.4). */
    fun clampWindowBrightness(brightness: Float): Float =
        if (!brightness.isFinite()) 0.5f else brightness.coerceIn(0.02f, 1.0f)

    /**
     * Chooses a display mode to match the video frame rate (2.12.2, off by default).
     * Returns null when matching is disabled, fps is unknown, or current mode is already suitable.
     */
    fun chooseRefreshRateMode(
        currentModeId: Int,
        currentRefreshHz: Float,
        candidates: List<RefreshModeOption>,
        videoFps: Float,
        matchEnabled: Boolean,
    ): Int? {
        if (!matchEnabled || candidates.isEmpty() || !videoFps.isFinite() || videoFps <= 1f) return null
        fun score(refreshHz: Float): Float {
            // A mode whose refresh rate is an exact multiple of fps (e.g. 120Hz for 24fps) matches cleanly.
            val ratio = refreshHz / videoFps
            val nearestMultiple = kotlin.math.round(ratio).toInt().coerceAtLeast(1)
            val multipleError = kotlin.math.abs(refreshHz - nearestMultiple * videoFps)
            return if (multipleError < 0.5f) multipleError * 0.1f else kotlin.math.abs(refreshHz - videoFps) + 10f
        }
        val currentScore = score(currentRefreshHz)
        val best = candidates.minByOrNull { score(it.refreshRateHz) } ?: return null
        return if (score(best.refreshRateHz) + 0.5f < currentScore || best.modeId == currentModeId && kotlin.math.abs(currentRefreshHz - best.refreshRateHz) < 0.01f) {
            null // Already matching or no better candidate; never loop mode changes.
        } else best.modeId
    }

    /** Maps Media3 PlaybackException.errorCode to a failure category (2.12.8). */
    fun mapPlaybackExceptionKind(errorCode: Int): PlaybackFailureKind = when (errorCode) {
        2001, 2002, 2007 -> PlaybackFailureKind.NETWORK
        2003, 2004 -> PlaybackFailureKind.HTTP_SOURCE
        2005, 2006 -> PlaybackFailureKind.IO_LOCAL
        in 2000..2099 -> PlaybackFailureKind.IO_LOCAL
        in 3001..3099 -> PlaybackFailureKind.PARSING
        in 4001..4099 -> PlaybackFailureKind.DECODING
        in 5001..5099 -> PlaybackFailureKind.AUDIO_TRACK
        in 6000..6099 -> PlaybackFailureKind.DRM
        else -> PlaybackFailureKind.UNKNOWN
    }

    /**
     * "Force fullscreen" is genuinely appropriate only for local/IO or transient surface/display
     * glitches where changing the video surface can help — never for network/HTTP/auth, DRM, or
     * unsupported codec errors (2.12.8).
     */
    fun shouldOfferForceFullscreen(kind: PlaybackFailureKind, html5ContainerFailed: Boolean = false): Boolean {
        if (kind == PlaybackFailureKind.NETWORK || kind == PlaybackFailureKind.HTTP_SOURCE ||
            kind == PlaybackFailureKind.DECODING || kind == PlaybackFailureKind.DRM ||
            kind == PlaybackFailureKind.PARSING || kind == PlaybackFailureKind.AUDIO_TRACK
        ) return false
        return html5ContainerFailed || kind == PlaybackFailureKind.IO_LOCAL || kind == PlaybackFailureKind.UNKNOWN
    }

    /** Equalizer band level slider maps a 0..1 fraction to device min..max millibels. */
    fun mapEqualizerFractionToLevel(fraction: Float, minLevel: Int, maxLevel: Int): Int {
        val f = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0.5f
        return (minLevel + (maxLevel - minLevel) * f).toInt()
    }

    fun mapEqualizerLevelToFraction(level: Int, minLevel: Int, maxLevel: Int): Float =
        if (maxLevel <= minLevel) 0f else ((level - minLevel).toFloat() / (maxLevel - minLevel)).coerceIn(0f, 1f)
}

data class EqualizerBandInfo(
    val bandIndex: Int,
    val minLevel: Int,
    val maxLevel: Int,
    val level: Int,
)
