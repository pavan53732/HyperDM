package com.hyperdm.storage.media

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MimeTypesTest {

    @Test
    fun `known video extensions map to video mime types`() {
        assertThat(MimeTypes.inferForName("clip.mp4")).isEqualTo("video/mp4")
        assertThat(MimeTypes.inferForName("movie.mkv")).isEqualTo("video/x-matroska")
        assertThat(MimeTypes.inferForName("anim.webm")).isEqualTo("video/webm")
        assertThat(MimeTypes.inferForName("take.mov")).isEqualTo("video/quicktime")
        assertThat(MimeTypes.inferForName("stream.ts")).isEqualTo("video/mp2t")
        assertThat(MimeTypes.inferForName("old.avi")).isEqualTo("video/x-msvideo")
        assertThat(MimeTypes.inferForName("legacy.flv")).isEqualTo("video/x-flv")
    }

    @Test
    fun `known audio extensions map to audio mime types`() {
        assertThat(MimeTypes.inferForName("song.mp3")).isEqualTo("audio/mpeg")
        assertThat(MimeTypes.inferForName("album.m4a")).isEqualTo("audio/mp4")
        assertThat(MimeTypes.inferForName("voice.opus")).isEqualTo("audio/opus")
        assertThat(MimeTypes.inferForName("tape.flac")).isEqualTo("audio/flac")
        assertThat(MimeTypes.inferForName("podcast.wav")).isEqualTo("audio/wav")
        assertThat(MimeTypes.inferForName("radio.aac")).isEqualTo("audio/aac")
    }

    @Test
    fun `subtitle and sidecar formats are recognized`() {
        assertThat(MimeTypes.inferForName("subs.srt")).isEqualTo("application/x-subrip")
        assertThat(MimeTypes.inferForName("captions.vtt")).isEqualTo("text/vtt")
        assertThat(MimeTypes.inferForName("styles.ass")).isEqualTo("text/x-ssa")
    }

    @Test
    fun `unknown extensions fall back to octet-stream`() {
        assertThat(MimeTypes.inferForName("file.xyz")).isEqualTo(MimeTypes.FALLBACK)
        assertThat(MimeTypes.inferForName("noextension")).isEqualTo(MimeTypes.FALLBACK)
        assertThat(MimeTypes.inferForName("")).isEqualTo(MimeTypes.FALLBACK)
    }

    @Test
    fun `extension matching is case-insensitive`() {
        assertThat(MimeTypes.inferForName("CLIP.MP4")).isEqualTo("video/mp4")
        assertThat(MimeTypes.inferForName("Song.MP3")).isEqualTo("audio/mpeg")
    }

    @Test
    fun `platform lookup fills in extensions outside the table`() {
        val lookup: (String) -> String? = { ext -> if (ext == "mpeg") "video/mpeg" else null }
        assertThat(MimeTypes.inferForName("broadcast.mpeg", lookup)).isEqualTo("video/mpeg")
        assertThat(MimeTypes.inferForName("clip.mp4", lookup)).isEqualTo("video/mp4") // table wins
    }

    @Test
    fun `platform lookup returning blank still falls back`() {
        val lookup: (String) -> String? = { "" }
        assertThat(MimeTypes.inferForName("file.xyz", lookup)).isEqualTo(MimeTypes.FALLBACK)
    }
}
