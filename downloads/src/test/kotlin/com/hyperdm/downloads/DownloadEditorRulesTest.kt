package com.hyperdm.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure rules behind the download editor, properties sheet and scheduler automation (2.9). */
class DownloadEditorRulesTest {

    @Test
    fun `batch parser extracts distinct links in order and strips trailing punctuation`() {
        val text = "First: <https://a.test/one.mp4>, then https://b.test/two.zip. " +
            "Again https://a.test/one.mp4 and (http://c.test/three?x=1#frag)"
        assertEquals(
            listOf("https://a.test/one.mp4", "https://b.test/two.zip", "http://c.test/three?x=1"),
            LinkBatchParser.parse(text),
        )
    }

    @Test
    fun `batch parser ignores non-http and hostless tokens`() {
        assertTrue(LinkBatchParser.parse("ftp://a.test/x javascript:alert(1) https:///path").isEmpty())
        assertEquals(1, LinkBatchParser.parse("https://a.test/x").size)
    }

    @Test
    fun `extension detection prefers name then suggestion then url and rejects invalid tokens`() {
        assertEquals(".mkv", DownloadFileTypes.detectExtension("movie.mkv", "other.mp4", "https://a.test/x.bin"))
        assertEquals(".mp4", DownloadFileTypes.detectExtension("", "clip.mp4", "https://a.test/x.bin"))
        assertEquals(".avif", DownloadFileTypes.detectExtension(null, null, "https://a.test/img.avif?x=1"))
        assertNull(DownloadFileTypes.detectExtension(null, null, "https://a.test/file.thisisaverylongextension"))
        assertNull(DownloadFileTypes.detectExtension(null, null, "https://a.test/page"))
    }

    @Test
    fun `invalid website extension needs the picker while known types do not`() {
        assertTrue(DownloadFileTypes.needsExtensionPicker("https://a.test/video", null))
        assertTrue(DownloadFileTypes.needsExtensionPicker("https://a.test/file.unknownext", null))
        assertFalse(DownloadFileTypes.needsExtensionPicker("https://a.test/video.mp4", null))
        assertFalse(DownloadFileTypes.needsExtensionPicker("https://a.test/v.xyz", "clip.heic"))
    }

    @Test
    fun `applyExtension replaces an invalid extension and appends when missing`() {
        assertEquals("clip.mp4", DownloadFileTypes.applyExtension("clip", ".mp4"))
        assertEquals("clip.mp4", DownloadFileTypes.applyExtension("clip.webm2", "mp4"))
        assertEquals("clip.mp4", DownloadFileTypes.applyExtension("clip.mp4", ".MP4"))
    }

    @Test
    fun `known file types cover bundles and modern image formats`() {
        assertEquals("Android app bundle", DownloadFileTypes.describe("app.apkm"))
        assertEquals("Android app bundle", DownloadFileTypes.describe("app.xapk"))
        assertEquals("JPEG XL image", DownloadFileTypes.describe("photo.jxl"))
        assertEquals("HEIC image", DownloadFileTypes.describe("photo.heic"))
        assertNull(DownloadFileTypes.describe("file.unknown"))
    }

    @Test
    fun `average speed and active time derive from the job timestamps`() {
        val running = DownloadJob(
            id = "1", url = "https://a.test/x", hostLabel = "a.test", fileName = "x.bin",
            state = DownloadState.RUNNING, totalBytes = 1000, downloadedBytes = 500,
            tempPath = null, publishedUri = null, destination = null, errorReason = null,
            createdAt = 1_000, updatedAt = 3_000,
        )
        assertEquals(4_000, DownloadMetrics.activeMillis(running, now = 5_000))
        assertEquals(125L, DownloadMetrics.averageBytesPerSecond(running, now = 5_000))

        val done = running.copy(state = DownloadState.COMPLETED, downloadedBytes = 1000, updatedAt = 5_000)
        assertEquals(4_000, DownloadMetrics.activeMillis(done, now = 99_000))
        assertEquals(250L, DownloadMetrics.averageBytesPerSecond(done, now = 99_000))
    }

    @Test
    fun `skip policy follows the matching option and silent mode only applies when skipping`() {
        val prefs = TransferPreferencesModel(
            skipEditorWebsite = true,
            skipEditorImage = false,
            skipEditorCaptured = true,
            skipEditorSilent = true,
        )
        assertTrue(EditorSkipPolicy.shouldSkip(prefs, EditorLaunch.WEBSITE))
        assertFalse(EditorSkipPolicy.shouldSkip(prefs, EditorLaunch.IMAGE))
        assertTrue(EditorSkipPolicy.shouldSkip(prefs, EditorLaunch.CAPTURED_LIST))
        assertTrue(EditorSkipPolicy.isSilent(prefs, EditorLaunch.WEBSITE))
        assertFalse(EditorSkipPolicy.isSilent(prefs, EditorLaunch.IMAGE))
        assertFalse(EditorSkipPolicy.isSilent(prefs.copy(skipEditorSilent = false), EditorLaunch.WEBSITE))
    }

    @Test
    fun `automation naming adds a prefix and remaps only plausible extensions`() {
        assertEquals("moved-clip.mp4", AutomationNaming.finalName("clip.mp4", "moved-", ""))
        assertEquals("clip.mkv", AutomationNaming.finalName("clip.mp4", "", "mkv"))
        assertEquals("a-bclip.mp4", AutomationNaming.rename("clip.mp4", "a/b"))
        assertEquals("clip.mp4", AutomationNaming.remapExtension("clip.mp4", "bad/ext"))
        assertEquals("clip", AutomationNaming.finalName("clip", "  ", ""))
    }

    @Test
    fun `sha256 stream overload hashes the same bytes as the file overload`() {
        val file = java.io.File.createTempFile("hash", ".bin")
        try {
            file.writeBytes("hyperdm".toByteArray())
            val fromFile = HashComparison.sha256(file)
            val fromStream = file.inputStream().use { HashComparison.sha256(it) }
            assertEquals(fromFile, fromStream)
            assertEquals(64, fromFile?.length)
        } finally {
            file.delete()
        }
    }
}
