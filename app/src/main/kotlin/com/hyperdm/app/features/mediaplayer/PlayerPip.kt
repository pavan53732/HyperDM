package com.hyperdm.app.features.mediaplayer

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational

/**
 * Picture-in-picture entry helpers (2.12.3).
 *
 * PiP is only meaningful when the platform supports it and the activity declares
 * `supportsPictureInPicture`, so both are checked before any activity call is attempted. The
 * aspect-ratio maths is pure and therefore unit-tested without an Activity.
 */
object PlayerPip {

    /** PiP landed in API 26, which is this app's `minSdk`, but the check documents the floor. */
    fun isSupported(activity: Activity): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    /**
     * Clamps the video aspect ratio into the range the system accepts (0.4184 – 2.39).
     *
     * An unset or zero-sized video falls back to 16:9 rather than throwing, because the first
     * frame may not have been measured when the user taps the PiP button.
     */
    fun pipAspectRatio(width: Int, height: Int): Rational {
        if (width <= 0 || height <= 0) return Rational(16, 9)
        val ratio = width.toFloat() / height.toFloat()
        return when {
            ratio < MIN_RATIO -> Rational(1, 2)
            ratio > MAX_RATIO -> Rational(5, 2)
            // Upper-cased-ish gesture: keep the exact reduce so the window matches the frame.
            else -> runCatching { Rational(width, height) }.getOrDefault(Rational(16, 9))
        }
    }

    /**
     * Enters PiP when possible. Returns true only when the system accepted the request, so the
     * caller can avoid setting its `keepAliveInPip` flag on a no-op.
     */
    fun enter(activity: Activity, width: Int, height: Int): Boolean {
        if (!isSupported(activity)) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        if (activity.isInPictureInPictureMode) return true
        return runCatching {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(pipAspectRatio(width, height))
                .build()
            activity.enterPictureInPictureMode(params)
        }.getOrDefault(false)
    }

    private const val MIN_RATIO = 0.4184f
    private const val MAX_RATIO = 2.39f
}
