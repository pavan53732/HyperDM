package com.hyperdm.app.features.downloadeditor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilenameExtensionEditorTest {
    @Test
    fun `offers a known container when the website returns a script extension`() {
        val edit = FilenameExtensionEditor.resolve(
            typedName = "video.php",
            suggestedName = null,
            link = "https://example.com/watch.php?id=42",
            suggestedMimeType = "video/mp4",
        )

        assertEquals("video.mp4", edit.fileName)
        assertTrue(edit.requiresChoice)
        assertTrue(edit.choices.contains(".mp4"))
    }

    @Test
    fun `keeps an explicit supported app package and modern image extension`() {
        val apk = FilenameExtensionEditor.resolve("app.xapk", null, "https://example.com/get", null)
        val image = FilenameExtensionEditor.resolve("picture.jxl", null, "https://example.com/image", null)

        assertEquals("app.xapk", apk.fileName)
        assertFalse(apk.requiresChoice)
        assertEquals("picture.jxl", image.fileName)
        assertFalse(image.requiresChoice)
    }

    @Test
    fun `can replace only the invalid extension without changing the stem`() {
        val edit = FilenameExtensionEditor.resolve(
            typedName = "clip.download",
            suggestedName = null,
            link = "https://example.com/video",
            suggestedMimeType = "video/webm",
        )

        assertEquals("clip.mkv", edit.withExtension(".mkv").fileName)
    }
}
