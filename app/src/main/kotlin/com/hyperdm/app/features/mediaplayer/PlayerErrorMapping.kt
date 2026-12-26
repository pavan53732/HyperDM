package com.hyperdm.app.features.mediaplayer

import androidx.annotation.StringRes
import com.hyperdm.app.R

/**
 * Maps a playback failure to a user-facing string resource (2.12.8).
 *
 * Media3's `PlaybackException.message` routinely embeds the media URL — including signed query
 * parameters — so it must never be rendered or logged. Only the numeric `errorCode` is consulted
 * here, and every branch returns a fixed resource id.
 *
 * Pure (no Android runtime needed beyond the generated `R` constants), so it is unit-tested.
 */
object PlayerErrorMapping {

    @StringRes
    fun messageResFor(kind: PlaybackFailureKind): Int = when (kind) {
        PlaybackFailureKind.NETWORK -> R.string.wave9_player_error_network
        PlaybackFailureKind.HTTP_SOURCE -> R.string.wave9_player_error_http
        PlaybackFailureKind.PARSING -> R.string.wave9_player_error_parsing
        PlaybackFailureKind.DECODING -> R.string.wave9_player_error_decoding
        PlaybackFailureKind.AUDIO_TRACK -> R.string.wave9_player_error_audio_track
        PlaybackFailureKind.DRM -> R.string.wave9_player_error_drm
        PlaybackFailureKind.IO_LOCAL -> R.string.wave9_player_error_io_local
        PlaybackFailureKind.NONE, PlaybackFailureKind.UNKNOWN -> R.string.wave9_player_error_unknown
    }

    /** Convenience for the controller: raw Media3 error code straight to a label. */
    @StringRes
    fun messageResForErrorCode(errorCode: Int): Int =
        messageResFor(PlayerSettingsLogic.mapPlaybackExceptionKind(errorCode))
}
