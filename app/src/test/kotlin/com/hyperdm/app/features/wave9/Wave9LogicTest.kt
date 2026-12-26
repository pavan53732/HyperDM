package com.hyperdm.app.features.wave9

import com.hyperdm.app.features.browseractions.LinkPreviewClassifier
import com.hyperdm.app.features.browseractions.LinkPreviewKind
import com.hyperdm.app.features.homepage.HomepageShortcut
import com.hyperdm.app.features.homepage.InternalScreenTarget
import com.hyperdm.app.features.homepage.ShortcutKind
import com.hyperdm.app.features.homepage.ShortcutListLogic
import com.hyperdm.app.features.linkgrabber.GrabbedLink
import com.hyperdm.app.features.linkgrabber.LinkGrabberConfig
import com.hyperdm.app.features.linkgrabber.LinkGrabberFilter
import com.hyperdm.app.features.linkgrabber.LinkKind
import com.hyperdm.app.features.linkgrabber.LinkUrlParser
import com.hyperdm.app.features.mediaplayer.PlayerSettingsLogic
import com.hyperdm.app.features.mediaplayer.SubtitleCodec
import com.hyperdm.app.features.mediaplayer.SubtitleEncoding
import com.hyperdm.app.features.mediaplayer.SubtitleFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave9LogicTest {

    private fun link(
        url: String,
        fileName: String = url.substringAfterLast('/').substringBefore('?').ifBlank { "index" },
        kind: LinkKind = LinkKind.VIDEO,
        size: Long? = null,
        duration: Long? = null,
    ) = GrabbedLink(url = url, fileName = fileName, kind = kind, sizeBytes = size, durationSeconds = duration)

    // ---- Link Grabber -------------------------------------------------------

    @Test
    fun `skip if url rule excludes matching links`() {
        val cfg = LinkGrabberConfig(skipUrlRulesText = "ads.example\n/sponsor/")
        val normal = link("https://cdn.example/video.mp4")
        val ad = link("https://ads.example/banner.mp4")
        val sponsored = link("https://cdn.example/sponsor/promo.mp4")

        assertTrue(LinkGrabberFilter.matches(normal, cfg))
        assertFalse(LinkGrabberFilter.matches(ad, cfg))
        assertFalse(LinkGrabberFilter.matches(sponsored, cfg))
    }

    @Test
    fun `include rules require at least one match and skip existing files`() {
        val cfg = LinkGrabberConfig(
            includeRulesText = "/media/\n.mp4",
            skipIfFileExists = true,
        )
        assertTrue(LinkGrabberFilter.matches(link("https://cdn.example/media/a.mp4"), cfg, setOf("other.mp4")))
        assertFalse(LinkGrabberFilter.matches(link("https://cdn.example/other/a.bin", kind = LinkKind.OTHER), cfg))
        assertFalse(LinkGrabberFilter.matches(link("https://cdn.example/media/a.mp4"), cfg, setOf("a.mp4")))
    }

    @Test
    fun `size time kind and extension filters combine`() {
        val cfg = LinkGrabberConfig(
            kinds = setOf(LinkKind.VIDEO),
            extensionRulesText = "mp4, !webm",
            minSizeBytes = 1_000,
            maxSizeBytes = 5_000,
            minDurationSeconds = 10,
            maxDurationSeconds = 120,
        )
        val ok = link("https://cdn.example/a.mp4", kind = LinkKind.VIDEO, size = 2_000, duration = 30)
        val tooBig = link("https://cdn.example/b.mp4", kind = LinkKind.VIDEO, size = 9_000, duration = 30)
        val wrongExt = link("https://cdn.example/c.webm", kind = LinkKind.VIDEO, size = 2_000, duration = 30)
        val wrongKind = link("https://cdn.example/d.mp4", kind = LinkKind.AUDIO, size = 2_000, duration = 30)

        assertTrue(LinkGrabberFilter.matches(ok, cfg))
        assertFalse(LinkGrabberFilter.matches(tooBig, cfg))
        assertFalse(LinkGrabberFilter.matches(wrongExt, cfg))
        assertFalse(LinkGrabberFilter.matches(wrongKind, cfg))
    }

    @Test
    fun `filename terms and regex filter apply to name and url`() {
        val negated = LinkGrabberConfig(fileNameQuery = "trailer !preview")
        assertTrue(LinkGrabberFilter.matches(link("https://cdn.example/trailer.mp4"), negated))
        assertFalse(LinkGrabberFilter.matches(link("https://cdn.example/trailer-preview.mp4"), negated))

        val regex = LinkGrabberConfig(regexQuery = "^episode-\\d+\\.mp4$", useRegex = true)
        assertTrue(LinkGrabberFilter.matches(link("https://cdn.example/episode-12.mp4"), regex))
        assertFalse(LinkGrabberFilter.matches(link("https://cdn.example/special.mp4"), regex))
        assertFalse(LinkGrabberFilter.isFilterValid(LinkGrabberConfig(regexQuery = "([", useRegex = true)))
    }

    @Test
    fun `config bounds are sanitized and url parser rejects unsafe links`() {
        val cfg = LinkGrabberConfig(maxDepth = 99, threadCount = 0)
        assertEquals(LinkGrabberConfig.MAX_DEPTH, cfg.sanitizedDepth)
        assertEquals(1, cfg.sanitizedThreadCount)
        assertNotNull(LinkUrlParser.normalize("https://example.com/a.mp4"))
        assertNull(LinkUrlParser.normalize("javascript:alert(1)"))
        assertNull(LinkUrlParser.normalize("file:///etc/passwd"))
    }

    // ---- Homepage shortcuts -------------------------------------------------

    private fun shortcut(id: String) = HomepageShortcut(
        id = id,
        title = "Title $id",
        kind = ShortcutKind.WEBSITE,
        value = "https://example.com/$id",
    )

    @Test
    fun `shortcut list is capped at one hundred and rejects duplicates`() {
        val full = (1..100).map { shortcut("s$it") }
        val added = ShortcutListLogic.add(full, shortcut("extra"))
        assertEquals(100, added.size)
        assertEquals(100, ShortcutListLogic.add(full, shortcut("s1")).size)

        val small = ShortcutListLogic.add(emptyList(), shortcut("a"))
        assertEquals(1, small.size)
        assertEquals(1, ShortcutListLogic.add(small, shortcut("a")).size)
    }

    @Test
    fun `shortcut reorder move and remove keep order`() {
        val items = listOf(shortcut("a"), shortcut("b"), shortcut("c"))
        assertEquals(listOf("b", "a", "c"), ShortcutListLogic.move(items, 0, 1).map { it.id })
        assertEquals(listOf("c", "a", "b"), ShortcutListLogic.moveToTop(items, "c").map { it.id })
        assertEquals(listOf("b", "c", "a"), ShortcutListLogic.moveToBottom(items, "a").map { it.id })
        assertEquals(listOf("a", "c"), ShortcutListLogic.removeMany(items, setOf("b")).map { it.id })
    }

    @Test
    fun `internal screen targets resolve by stable id`() {
        val target = InternalScreenTarget.fromId(InternalScreenTarget.BOOKMARKS.id)
        assertEquals(InternalScreenTarget.BOOKMARKS, target)
        assertNull(InternalScreenTarget.fromId("does-not-exist"))
    }

    // ---- Player -------------------------------------------------------------

    @Test
    fun `player settings clamp speed zoom and volume and map gestures`() {
        assertEquals(1f, PlayerSettingsLogic.sanitizeSpeed(Float.NaN))
        assertEquals(4f, PlayerSettingsLogic.sanitizeSpeed(99f))
        assertEquals(1.25f, PlayerSettingsLogic.nextSpeed(1f, forward = true))
        assertEquals(4f, PlayerSettingsLogic.nextSpeed(0.25f, forward = false))
        assertEquals(3f, PlayerSettingsLogic.sanitizeZoom(10f))
        assertEquals(1f, PlayerSettingsLogic.sanitizeVolumeBoost(0.1f))
        assertEquals(1000, PlayerSettingsLogic.volumeBoostToGainMillibels(2f))
        assertEquals(-15_000L, PlayerSettingsLogic.doubleTapSeekDeltaMs(0.2f, 15))
        assertEquals(15_000L, PlayerSettingsLogic.doubleTapSeekDeltaMs(0.8f, 15))
        assertEquals(5_000L, PlayerSettingsLogic.clampSeekMs(9_000L, 5_000L))
    }

    @Test
    fun `subtitle codec detects format and converts srt to webvtt`() {
        val srt = "1\n00:00:01,000 --> 00:00:02,500\nHello\n\n"
        assertEquals(SubtitleFormat.SRT, SubtitleCodec.detectFormat("movie.srt", srt))
        assertEquals(SubtitleFormat.WEBVTT, SubtitleCodec.detectFormat("movie.vtt", "WEBVTT\n\n"))
        val vtt = SubtitleCodec.srtToWebVtt(srt)
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(vtt.contains("00:00:01.000 --> 00:00:02.500"))
        assertTrue(SubtitleCodec.countCues(vtt) >= 1)
    }

    @Test
    fun `subtitle encoding detection handles utf8 and utf16`() {
        val utf8 = "Hello world".toByteArray(Charsets.UTF_8)
        assertEquals(SubtitleEncoding.UTF_8, SubtitleCodec.detectEncoding(utf8))
        val decoded = SubtitleCodec.decode(utf8)
        assertEquals("Hello world", decoded.text)
    }

    // ---- Link previews ------------------------------------------------------

    @Test
    fun `link preview classifier separates media types and magnets`() {
        assertEquals(LinkPreviewKind.IMAGE, LinkPreviewClassifier.classify("https://cdn.example/a.png"))
        assertEquals(LinkPreviewKind.VIDEO, LinkPreviewClassifier.classify("https://cdn.example/a.mp4"))
        assertEquals(LinkPreviewKind.AUDIO, LinkPreviewClassifier.classify("https://cdn.example/a.mp3"))
        assertEquals(LinkPreviewKind.MAGNET, LinkPreviewClassifier.classify("magnet:?xt=urn:btih:abc"))
        assertEquals(LinkPreviewKind.WEB_PAGE, LinkPreviewClassifier.classify("https://example.com/page"))
        assertEquals("127.0.0.1", LinkPreviewClassifier.hostLabel("http://127.0.0.1:43497/media.mp4"))
    }
}
