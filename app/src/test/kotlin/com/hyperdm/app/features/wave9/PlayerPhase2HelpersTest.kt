package com.hyperdm.app.features.wave9

import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.R
import com.hyperdm.app.features.mediaplayer.PlayerErrorMapping
import com.hyperdm.app.features.mediaplayer.PlayerGestureMath
import com.hyperdm.app.features.mediaplayer.SubtitleFileLoader
import com.hyperdm.app.features.mediaplayer.SubtitleFormat
import org.junit.Test

class PlayerPhase2HelpersTest {

    @Test
    fun `double tap seeks backward on left and forward on right`() {
        assertThat(PlayerGestureMath.doubleTapSeekDeltaMs(0.2f, 10, gesturesEnabled = true))
            .isEqualTo(-10_000L)
        assertThat(PlayerGestureMath.doubleTapSeekDeltaMs(0.8f, 15, gesturesEnabled = true))
            .isEqualTo(15_000L)
        assertThat(PlayerGestureMath.doubleTapSeekDeltaMs(0.2f, 10, gesturesEnabled = false))
            .isEqualTo(0L)
    }

    @Test
    fun `brightness and volume drags invert screen dy and clamp bounds`() {
        assertThat(PlayerGestureMath.brightnessAfterDrag(0.5f, -600f, gesturesEnabled = true))
            .isEqualTo(1.0f)
        assertThat(PlayerGestureMath.brightnessAfterDrag(0.5f, 600f, gesturesEnabled = true))
            .isEqualTo(0.02f)
        assertThat(PlayerGestureMath.brightnessAfterDrag(0.5f, -600f, gesturesEnabled = false))
            .isEqualTo(0.5f)

        assertThat(PlayerGestureMath.volumeFractionAfterDrag(0.5f, -600f, gesturesEnabled = true))
            .isEqualTo(1.0f)
        assertThat(PlayerGestureMath.volumeFractionAfterDrag(0.5f, 600f, gesturesEnabled = true))
            .isEqualTo(0.0f)
    }

    @Test
    fun `horizontal seek drag scales proportionally and clamps to duration`() {
        assertThat(PlayerGestureMath.seekTargetAfterDrag(10_000L, 450f, 100_000L, gesturesEnabled = true))
            .isEqualTo(60_000L)
        assertThat(PlayerGestureMath.seekTargetAfterDrag(90_000L, 900f, 100_000L, gesturesEnabled = true))
            .isEqualTo(100_000L)
        assertThat(PlayerGestureMath.seekTargetAfterDrag(10_000L, 450f, 100_000L, gesturesEnabled = false))
            .isEqualTo(10_000L)
        assertThat(PlayerGestureMath.seekTargetAfterDrag(10_000L, 450f, 0L, gesturesEnabled = true))
            .isEqualTo(10_000L)
    }

    @Test
    fun `subtitle loader converts valid srt to webvtt and rejects empty content`() {
        val srt = """
            1
            00:00:01,000 --> 00:00:03,000
            Hello world
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val result = SubtitleFileLoader.toWebVtt(srt, "clip.srt")
        assertThat(result).isNotNull()
        assertThat(result!!.format).isEqualTo(SubtitleFormat.SRT)
        assertThat(result.passThrough).isFalse()
        assertThat(result.webVtt).contains("WEBVTT")
        assertThat(result.webVtt).contains("Hello world")

        assertThat(SubtitleFileLoader.toWebVtt(ByteArray(0), "empty.srt")).isNull()
        assertThat(SubtitleFileLoader.toWebVtt("not a subtitle".toByteArray(), "bad.txt")).isNull()
    }

    @Test
    fun `error mapping returns fixed resources instead of raw messages`() {
        assertThat(PlayerErrorMapping.messageResForErrorCode(2001))
            .isEqualTo(R.string.wave9_player_error_network)
        assertThat(PlayerErrorMapping.messageResForErrorCode(2004))
            .isEqualTo(R.string.wave9_player_error_http)
        assertThat(PlayerErrorMapping.messageResForErrorCode(6002))
            .isEqualTo(R.string.wave9_player_error_drm)
    }
}
