package com.hyperdm.app.browser

import com.hyperdm.downloads.sheet.MediaCaptureSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCaptureSettingsTest {
    @Test
    fun `defaults enable capture and keep paused hosts empty`() {
        val defaults = MediaCaptureSettings()
        assertTrue(defaults.captureEnabled)
        assertTrue(defaults.pausedCaptureHosts.isEmpty())
        assertTrue(defaults.showPageTitle)
    }

    @Test
    fun `normalizeCaptureSettings cleans extensions and content types while preserving captureEnabled`() {
        val initial = MediaCaptureSettings(
            captureEnabled = false,
            pausedCaptureHosts = setOf("audio.example"),
        )
        val normalized = normalizeCaptureSettings(
            settings = initial,
            extensions = ".MKV, mp4 , .ts/",
            contentTypes = "video/x-matroska, audio/*, ",
        )
        assertFalse(normalized.captureEnabled)
        assertEquals(setOf("audio.example"), normalized.pausedCaptureHosts)
        assertEquals(setOf("mkv", "mp4"), normalized.skippedExtensions)
        assertEquals(setOf("video/x-matroska", "audio"), normalized.skippedContentTypes)
        val skip = normalized.snifferSkip()
        assertEquals(normalized.skippedExtensions, skip.skippedExtensions)
        assertEquals(normalized.skippedContentTypes, skip.skippedContentTypes)
    }
}
