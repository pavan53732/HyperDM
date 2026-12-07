package com.hyperdm.media.output

import com.hyperdm.media.hls.HlsParser
import com.hyperdm.media.hls.HlsTestFixtures
import com.hyperdm.media.hls.HlsVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackSelectionTest {

    private fun track(
        id: String,
        kind: TrackKind,
        label: String? = null,
        language: String? = null,
        isDefault: Boolean = false,
        autoselect: Boolean = false,
        forced: Boolean = false,
        availability: TrackAvailability = TrackAvailability.OFFERED,
    ) = TrackOption(
        id = id,
        kind = kind,
        label = label,
        language = language,
        uri = "https://cdn.example.com/" + id,
        isDefault = isDefault,
        autoselect = autoselect,
        forced = forced,
        availability = availability,
    )

    private fun plan(
        audio: List<TrackOption> = emptyList(),
        subtitles: List<TrackOption> = emptyList(),
        videoAvailability: TrackAvailability = TrackAvailability.OFFERED,
    ) = TrackPlan(
        video = track("video", TrackKind.VIDEO, availability = videoAvailability),
        audio = audio,
        subtitles = subtitles,
    )

    @Test
    fun `default selection chooses video and default audio without subtitles`() {
        val audio = listOf(
            track("a1", TrackKind.AUDIO, "English", "en"),
            track("a2", TrackKind.AUDIO, "Spanish", "es", isDefault = true),
        )
        val result = TrackSelector.select(plan(audio = audio))
        assertTrue(result is TrackSelectionResult.Selected)
        val selected = result as TrackSelectionResult.Selected
        assertEquals("video", selected.video.id)
        assertEquals("a2", selected.audio?.id)
        assertNull(selected.subtitle)
    }

    @Test
    fun `default audio falls back to the first when none is marked default`() {
        val audio = listOf(
            track("a1", TrackKind.AUDIO, "English", "en"),
            track("a2", TrackKind.AUDIO, "Spanish", "es"),
        )
        val selected = TrackSelector.select(plan(audio = audio)) as TrackSelectionResult.Selected
        assertEquals("a1", selected.audio?.id)
    }

    @Test
    fun `explicit audio and subtitle ids are selected`() {
        val audio = listOf(track("a1", TrackKind.AUDIO, "English", "en"))
        val subs = listOf(track("s1", TrackKind.SUBTITLE, "EN subs", "en"))
        val selected = TrackSelector.select(
            plan(audio = audio, subtitles = subs),
            TrackRequest(audioId = "a1", subtitleId = "s1"),
        ) as TrackSelectionResult.Selected
        assertEquals("a1", selected.audio?.id)
        assertEquals("s1", selected.subtitle?.id)
    }

    @Test
    fun `unknown audio id is an unsupported signal`() {
        val result = TrackSelector.select(plan(), TrackRequest(audioId = "nope"))
        assertTrue(result is TrackSelectionResult.Unsupported)
        assertEquals(TrackKind.AUDIO, (result as TrackSelectionResult.Unsupported).kind)
    }

    @Test
    fun `unknown subtitle id is an unsupported signal`() {
        val result = TrackSelector.select(plan(subtitles = listOf(track("s1", TrackKind.SUBTITLE))), TrackRequest(subtitleId = "nope"))
        assertTrue(result is TrackSelectionResult.Unsupported)
        assertEquals(TrackKind.SUBTITLE, (result as TrackSelectionResult.Unsupported).kind)
    }

    @Test
    fun `requesting audio when none are declared is an unsupported signal`() {
        val result = TrackSelector.select(plan(), TrackRequest(audioId = "a1"))
        assertTrue(result is TrackSelectionResult.Unsupported)
        assertEquals(TrackKind.AUDIO, (result as TrackSelectionResult.Unsupported).kind)
    }

    @Test
    fun `no audio asked for and none declared selects without audio`() {
        val selected = TrackSelector.select(plan()) as TrackSelectionResult.Selected
        assertNull(selected.audio)
        assertNull(selected.subtitle)
    }

    @Test
    fun `forced subtitle is auto-included when no subtitle is requested`() {
        val subs = listOf(
            track("s1", TrackKind.SUBTITLE, "EN subs", "en", forced = true),
            track("s2", TrackKind.SUBTITLE, "ES subs", "es", forced = false),
        )
        val selected = TrackSelector.select(plan(subtitles = subs)) as TrackSelectionResult.Selected
        assertEquals("s1", selected.subtitle?.id)
    }

    @Test
    fun `drm audio is an unsupported signal with a clear reason`() {
        val audio = listOf(track("a1", TrackKind.AUDIO, "English", "en", availability = TrackAvailability.DRM))
        val result = TrackSelector.select(plan(audio = audio), TrackRequest(audioId = "a1"))
        assertTrue(result is TrackSelectionResult.Unsupported)
        assertTrue((result as TrackSelectionResult.Unsupported).reason.contains("DRM"))
    }

    @Test
    fun `live audio is an unsupported signal`() {
        val audio = listOf(track("a1", TrackKind.AUDIO, availability = TrackAvailability.LIVE))
        val result = TrackSelector.select(plan(audio = audio), TrackRequest(audioId = "a1"))
        assertTrue(result is TrackSelectionResult.Unsupported)
        assertTrue((result as TrackSelectionResult.Unsupported).reason.contains("live"))
    }

    @Test
    fun `encrypted and unsupported audio are explicit signals`() {
        val encrypted = listOf(track("a1", TrackKind.AUDIO, availability = TrackAvailability.ENCRYPTED))
        val unsupported = listOf(track("a2", TrackKind.AUDIO, availability = TrackAvailability.UNSUPPORTED))
        val r1 = TrackSelector.select(plan(audio = encrypted), TrackRequest(audioId = "a1"))
        val r2 = TrackSelector.select(plan(audio = unsupported), TrackRequest(audioId = "a2"))
        assertTrue((r1 as TrackSelectionResult.Unsupported).reason.contains("encryption"))
        assertTrue((r2 as TrackSelectionResult.Unsupported).reason.contains("unsupported"))
    }

    @Test
    fun `unknown video id is an unsupported signal`() {
        val result = TrackSelector.select(plan(), TrackRequest(videoId = "nope"))
        assertTrue(result is TrackSelectionResult.Unsupported)
        assertEquals(TrackKind.VIDEO, (result as TrackSelectionResult.Unsupported).kind)
    }

    @Test
    fun `hls master mapping builds a neutral track plan`() {
        val variant = HlsVariant(
            uri = "video-720.m3u8",
            bandwidth = 1_500_000L,
            averageBandwidth = 1_250_000L,
            resolutionWidth = 1280,
            resolutionHeight = 720,
            codecs = "avc1.4d401f,mp4a.40.2",
            frameRate = null,
            audioGroup = "aud1",
            score = null,
        )
        val plan = TrackPlanMapping.fromHlsMaster(HlsParser.parseMaster(HlsTestFixtures.MASTER, HlsTestFixtures.MASTER_URL), variant)
        assertEquals(TrackKind.VIDEO, plan.video.kind)
        assertTrue(plan.video.label.orEmpty().contains("720p"))
        assertTrue(plan.video.label.orEmpty().contains("avc1"))
        assertEquals(1, plan.audio.size)
        val en = plan.audio.single()
        assertEquals("English", en.label)
        assertEquals("en", en.language)
        assertEquals("aud1", en.groupId)
        assertTrue(en.isDefault)
        assertEquals(1, plan.subtitles.size)
        assertEquals("en", plan.subtitles.single().language)
    }

    @Test
    fun `hls master default selection picks the default audio rendition`() {
        val variant = HlsVariant(
            uri = "video-720.m3u8",
            bandwidth = 1_500_000L,
            averageBandwidth = null,
            resolutionWidth = null,
            resolutionHeight = null,
            codecs = null,
            frameRate = null,
            audioGroup = "aud1",
            score = null,
        )
        val plan = TrackPlanMapping.fromHlsMaster(HlsParser.parseMaster(HlsTestFixtures.MASTER, HlsTestFixtures.MASTER_URL), variant)
        val selected = TrackSelector.select(plan) as TrackSelectionResult.Selected
        assertEquals("English", selected.audio?.label)
        assertNull(selected.subtitle)
    }
}
