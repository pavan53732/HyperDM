package com.hyperdm.app.features.mediaplayer

/**
 * Pure gesture-to-action maths for the overlay player (2.12.4).
 *
 * Kept out of the Compose gesture lambda so the arithmetic — which zone a touch landed in, how
 * far a swipe should seek, how much a vertical drag changes brightness or volume — can be
 * unit-tested without a device.
 */
object PlayerGestureMath {

    /** Fraction of the surface width treated as the double-tap backward / forward target. */
    const val DOUBLE_TAP_EDGE_FRACTION = 0.5f

    /** Vertical swipe progress needed to traverse the full brightness or volume range. */
    const val VERTICAL_SWIPE_DISTANCE_PX = 600f

    /** Horizontal swipe progress needed to seek across the whole duration. */
    const val HORIZONTAL_SEEK_DISTANCE_PX = 900f

    /**
     * Which side a horizontal tap landed on. Left half seeks back, right half seeks forward —
     * the convention every mobile player uses, and the one 2.12.4 describes.
     */
    fun doubleTapIsBackward(tapFraction: Float): Boolean = tapFraction < DOUBLE_TAP_EDGE_FRACTION

    /**
     * The seek delta for a double tap. Returns 0 when gestures are disabled so the caller can
     * treat "no movement" as "do nothing" without a second branch.
     */
    fun doubleTapSeekDeltaMs(
        tapFraction: Float,
        seekSeconds: Int,
        gesturesEnabled: Boolean,
    ): Long {
        if (!gesturesEnabled) return 0L
        val clampedSeconds = PlayerSettingsLogic.sanitizeDoubleTapSeekSeconds(seekSeconds)
        val magnitude = clampedSeconds * 1000L
        return if (doubleTapIsBackward(tapFraction)) -magnitude else magnitude
    }

    /**
     * Brightness after a vertical drag over the left zone, expressed as an absolute window
     * brightness so the caller writes it straight to the window attributes.
     *
     * Total drag distance maps onto the full 0.02–1.0 range, so a half-screen swipe is a
     * noticeable but not violent change.
     */
    fun brightnessAfterDrag(
        startBrightness: Float,
        dragDyTotal: Float,
        gesturesEnabled: Boolean,
    ): Float {
        if (!gesturesEnabled) return PlayerSettingsLogic.clampWindowBrightness(startBrightness)
        // Dragging up increases brightness, so the sign is inverted against screen coordinates.
        val delta = -(dragDyTotal / VERTICAL_SWIPE_DISTANCE_PX)
        return PlayerSettingsLogic.clampWindowBrightness(startBrightness + delta)
    }

    /**
     * Volume multiplier after a vertical drag over the right zone, returned as a 0..1 fraction of
     * the stream's maximum so the caller maps it to a device index itself.
     */
    fun volumeFractionAfterDrag(
        startFraction: Float,
        dragDyTotal: Float,
        gesturesEnabled: Boolean,
    ): Float {
        val safeStart = if (startFraction.isFinite()) startFraction.coerceIn(0f, 1f) else 0.5f
        if (!gesturesEnabled) return safeStart
        val delta = -(dragDyTotal / VERTICAL_SWIPE_DISTANCE_PX)
        return (safeStart + delta).coerceIn(0f, 1f)
    }

    /**
     * Target position for a horizontal drag across the whole player, clamped to the media.
     *
     * The delta is proportional to the drag so a small movement seeks a small distance, which is
     * what makes scrub-by-swipe usable on a long video.
     */
    fun seekTargetAfterDrag(
        startPositionMs: Long,
        dragDxTotal: Float,
        durationMs: Long,
        gesturesEnabled: Boolean,
    ): Long {
        if (!gesturesEnabled) return startPositionMs
        if (durationMs <= 0L) return startPositionMs
        val deltaMs = (dragDxTotal / HORIZONTAL_SEEK_DISTANCE_PX) * durationMs
        return PlayerSettingsLogic.clampSeekMs(startPositionMs + deltaMs.toLong(), durationMs)
    }
}
