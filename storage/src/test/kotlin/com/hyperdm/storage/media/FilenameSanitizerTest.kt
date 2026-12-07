package com.hyperdm.storage.media

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FilenameSanitizerTest {

    @Test
    fun `control characters are removed`() {
        assertThat(FilenameSanitizer.sanitize("video\u0000\u0001name.mp4")).isEqualTo("video name.mp4")
    }

    @Test
    fun `forbidden path characters are replaced`() {
        assertThat(FilenameSanitizer.sanitize("a/b\\c:d*e?f\"g<h>i|j.mp4"))
            .isEqualTo("a b c d e f g h i j.mp4")
    }

    @Test
    fun `whitespace runs collapse and edges are trimmed`() {
        assertThat(FilenameSanitizer.sanitize("  episode    one  .mp4 ")).isEqualTo("episode one .mp4")
    }

    @Test
    fun `trailing dots are removed`() {
        assertThat(FilenameSanitizer.sanitize("video.mp4....")).isEqualTo("video.mp4")
    }

    @Test
    fun `dot and dotdot names fall back`() {
        assertThat(FilenameSanitizer.sanitize(".")).isEqualTo("video.mp4")
        assertThat(FilenameSanitizer.sanitize("..")).isEqualTo("video.mp4")
    }

    @Test
    fun `blank input falls back`() {
        assertThat(FilenameSanitizer.sanitize("")).isEqualTo("video.mp4")
        assertThat(FilenameSanitizer.sanitize("   ")).isEqualTo("video.mp4")
        assertThat(FilenameSanitizer.sanitize("///***???")).isEqualTo("video.mp4")
    }

    @Test
    fun `long names are truncated to 255 bytes preserving the extension`() {
        val base = "x".repeat(250)
        val sanitized = FilenameSanitizer.sanitize("$base.mp4")
        assertThat(sanitized.toByteArray(Charsets.UTF_8).size).isAtMost(255)
        assertThat(sanitized).endsWith(".mp4")
    }

    @Test
    fun `multibyte characters are never split across the byte limit`() {
        val stem = "视频".repeat(60) // each char is 3 bytes; 120 chars = 360 bytes
        val sanitized = FilenameSanitizer.sanitize("$stem.mp4")
        val bytes = sanitized.toByteArray(Charsets.UTF_8)
        assertThat(bytes.size).isAtMost(255)
        // Decoding the truncated bytes must not produce a replacement character.
        assertThat(String(bytes, Charsets.UTF_8)).doesNotContain("\uFFFD")
        assertThat(sanitized).endsWith(".mp4")
    }

    @Test
    fun `uniqueness appends an incrementing suffix`() {
        val taken = listOf("video.mp4", "video (2).mp4")
        assertThat(FilenameSanitizer.unique("video.mp4", taken)).isEqualTo("video (3).mp4")
        assertThat(FilenameSanitizer.unique("movie.mkv", emptyList())).isEqualTo("movie.mkv")
    }

    @Test
    fun `fallback is sanitized when the requested name is unusable`() {
        assertThat(FilenameSanitizer.sanitize("\u0000", "..")).isEqualTo("video.mp4")
    }

    @Test
    fun `hash is a legal filename character`() {
        assertThat(FilenameSanitizer.sanitize("###")).isEqualTo("###")
    }
}
