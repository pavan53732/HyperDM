package com.hyperdm.app.downloads

import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.features.downloadeditor.FilenameExtensionEditor
import org.junit.Test

/** HEAD `Content-Type` ranking for the 2.9.4 extension picker (no network or URL logging). */
class DownloadViewModelProbeTest {

    @Test
    fun `probed mimeType flows into FilenameExtensionEditor resolve`() {
        val probe = LinkProbe(contentLength = 1024L, suggestedFileName = null, mimeType = "video/mp4")
        val edit = FilenameExtensionEditor.resolve(
            typedName = "captured",
            suggestedName = probe.suggestedFileName,
            link = "https://example.invalid/watch",
            suggestedMimeType = probe.mimeType,
        )
        assertThat(edit.fileName).isEqualTo("captured.mp4")
        assertThat(edit.requiresChoice).isTrue()
        assertThat(edit.choices).contains(".mp4")
    }

    @Test
    fun `apk mime ranks apk first`() {
        val edit = FilenameExtensionEditor.resolve(
            typedName = "app",
            suggestedName = null,
            link = "https://example.invalid/download",
            suggestedMimeType = "application/vnd.android.package-archive",
        )
        assertThat(edit.choices.first()).isEqualTo(".apk")
        assertThat(edit.fileName).isEqualTo("app.apk")
    }

    @Test
    fun `video mp4 mime ranks mp4 first`() {
        val edit = FilenameExtensionEditor.resolve(
            typedName = "movie",
            suggestedName = null,
            link = "https://example.invalid/stream",
            suggestedMimeType = "video/mp4; charset=binary",
        )
        assertThat(edit.choices.first()).isEqualTo(".mp4")
        assertThat(edit.fileName).isEqualTo("movie.mp4")
    }

    @Test
    fun `unknown mime keeps extension picker without a ranked guess`() {
        assertThat(FilenameExtensionEditor.extensionForMime("application/octet-stream")).isNull()
        val edit = FilenameExtensionEditor.resolve("mystery", null, "https://example.invalid/x", "application/octet-stream")
        assertThat(edit.fileName).isEqualTo("mystery.mp4")
        assertThat(edit.choices).contains(".mp4")
    }

    @Test
    fun `explicit supported extension in typed name needs no picker`() {
        val edit = FilenameExtensionEditor.resolve("clip.mkv", null, "https://example.invalid/x", "video/mp4")
        assertThat(edit.fileName).isEqualTo("clip.mkv")
        assertThat(edit.requiresChoice).isFalse()
        assertThat(edit.choices).isEmpty()
    }
}
