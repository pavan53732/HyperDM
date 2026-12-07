package com.hyperdm.media.dash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DashParserTest {

    @Test
    fun `parses periods adaptation sets and representations`() {
        val mpd = DashParser.parse(DashTestFixtures.MPD_SEGMENT_LIST, DashTestFixtures.MPD_URL)

        assertEquals("static", mpd.type)
        assertEquals(24_000L, mpd.mediaPresentationDurationMs)
        assertEquals(1_500L, mpd.minBufferTimeMs)
        assertEquals(1, mpd.periods.size)

        val period = mpd.periods.single()
        assertEquals("p0", period.id)
        assertEquals(24_000L, period.durationMs)

        val as0 = period.adaptationSets.single()
        assertEquals("a0", as0.id)
        assertEquals("video", as0.contentType)
        assertEquals("video/mp4", as0.mimeType)
        assertEquals("avc1.4d401f", as0.codecs)
        assertEquals(2, as0.representations.size)

        val v720 = as0.representations.first()
        assertEquals("v720", v720.id)
        assertEquals(1_500_000L, v720.bandwidth)
        assertEquals(1280, v720.width)
        assertEquals(720, v720.height)
        assertEquals("avc1.4d401f", v720.codecs)

        val v360 = as0.representations[1]
        assertEquals(800_000L, v360.bandwidth)
        assertEquals(640, v360.width)
        assertEquals(360, v360.height)
    }

    @Test
    fun `parses SegmentList initialization and ranges`() {
        val mpd = DashParser.parse(DashTestFixtures.MPD_SEGMENT_LIST, DashTestFixtures.MPD_URL)
        val info = mpd.periods.single().adaptationSets.single().representations.first().segmentInfo

        assertTrue(info is DashSegmentInfo.SegmentList)
        val list = info as DashSegmentInfo.SegmentList

        assertEquals("init.mp4", list.initialization?.uri)
        assertEquals(DashByteRange(0, 720), list.initialization?.range)
        assertEquals(3, list.segments.size)
        assertEquals("seg-0.m4s", list.segments[0].media)
        assertEquals(DashByteRange(720, 1281), list.segments[0].range)
        assertEquals(DashByteRange(2001, 1300), list.segments[1].range)
        assertEquals(DashByteRange(3301, 1200), list.segments[2].range)
    }

    @Test
    fun `parses a template with explicit duration`() {
        val mpd = DashParser.parse(DashTestFixtures.MPD_TEMPLATE_DURATION, DashTestFixtures.MPD_URL)
        val info = mpd.periods.single().adaptationSets.single().representations.single().segmentInfo

        assertTrue(info is DashSegmentInfo.Template)
        val template = info as DashSegmentInfo.Template
        assertEquals("chunk_${'$'}Number${'$'}.m4s", template.mediaTemplate)
        assertEquals("init_${'$'}RepresentationID${'$'}.mp4", template.initializationTemplate)
        assertEquals(1L, template.startNumber)
        assertEquals(4_000L, template.durationMs)
        assertNull(template.timeline)
    }

    @Test
    fun `parses a timeline with repeats and derived starts`() {
        val mpd = DashParser.parse(DashTestFixtures.MPD_TEMPLATE_TIMELINE, DashTestFixtures.MPD_URL)
        val info = mpd.periods.single().adaptationSets.single().representations.single().segmentInfo

        assertTrue(info is DashSegmentInfo.Template)
        val timeline = (info as DashSegmentInfo.Template).timeline
        assertEquals(2, timeline?.size)

        val first = timeline!![0]
        assertEquals(0L, first.startMs)
        assertEquals(4_000L, first.durationMs)
        assertEquals(1, first.repeatCount)

        val second = timeline[1]
        // t is derived: 0 + 4000 * (1 + 1) = 8000.
        assertEquals(8_000L, second.startMs)
        assertEquals(3_000L, second.durationMs)
        assertEquals(0, second.repeatCount)
    }

    @Test
    fun `parses BaseURL chains relative to the MPD URI`() {
        val mpd = DashParser.parse(DashTestFixtures.MPD_BASEURL_AUDIO, DashTestFixtures.MPD_URL)
        val video = mpd.periods.single().adaptationSets.first()

        // MPD BaseURL "media/" resolves against the MPD URI directory.
        assertEquals("https://cdn.example.com/dash/media/", video.baseUrl)

        val audio = mpd.periods.single().adaptationSets[1]
        assertEquals("audio", audio.contentType)
        assertEquals("en", audio.lang)
        assertEquals(128_000L, audio.representations.single().bandwidth)
    }

    @Test
    fun `not XML is rejected as not an MPD`() {
        try {
            DashParser.parse(DashTestFixtures.NOT_XML, DashTestFixtures.MPD_URL)
            fail("Expected NOT_MPD")
        } catch (e: DashRejectedException) {
            assertEquals(DashRejectionReason.NOT_MPD, e.reason)
        }
    }

    @Test
    fun `wrong root element is rejected as not an MPD`() {
        try {
            DashParser.parse(DashTestFixtures.WRONG_ROOT, DashTestFixtures.MPD_URL)
            fail("Expected NOT_MPD")
        } catch (e: DashRejectedException) {
            assertEquals(DashRejectionReason.NOT_MPD, e.reason)
        }
    }

    @Test
    fun `DOCTYPE and external entities are rejected`() {
        try {
            DashParser.parse(DashTestFixtures.DOCTYPE_MPD, DashTestFixtures.MPD_URL)
            fail("Expected NOT_MPD")
        } catch (e: DashRejectedException) {
            assertEquals(DashRejectionReason.NOT_MPD, e.reason)
        }
    }

    @Test
    fun `MPD without periods is rejected`() {
        val noPeriods = """<?xml version="1.0"?><MPD type="static"/>"""
        try {
            DashParser.parse(noPeriods, DashTestFixtures.MPD_URL)
            fail("Expected EMPTY_MPD")
        } catch (e: DashRejectedException) {
            assertEquals(DashRejectionReason.EMPTY_MPD, e.reason)
        }
    }

    @Test
    fun `representation without bandwidth is malformed`() {
        val noBandwidth = """
            <?xml version="1.0"?>
            <MPD type="static"><Period><AdaptationSet contentType="video">
              <Representation id="v" height="720" width="1280">
                <SegmentList><SegmentURL media="s.m4s"/></SegmentList>
              </Representation>
            </AdaptationSet></Period></MPD>
        """.trimIndent()
        try {
            DashParser.parse(noBandwidth, DashTestFixtures.MPD_URL)
            fail("Expected MALFORMED")
        } catch (e: DashRejectedException) {
            assertEquals(DashRejectionReason.MALFORMED, e.reason)
        }
    }

    @Test
    fun `malformed resolution attribute is malformed`() {
        val badResolution = """
            <?xml version="1.0"?>
            <MPD type="static"><Period><AdaptationSet contentType="video">
              <Representation id="v" bandwidth="100" width="wide" height="720">
                <SegmentList><SegmentURL media="s.m4s"/></SegmentList>
              </Representation>
            </AdaptationSet></Period></MPD>
        """.trimIndent()
        try {
            DashParser.parse(badResolution, DashTestFixtures.MPD_URL)
            fail("Expected MALFORMED")
        } catch (e: DashRejectedException) {
            assertEquals(DashRejectionReason.MALFORMED, e.reason)
        }
    }

    @Test
    fun `invalid range attribute is malformed`() {
        val badRange = """
            <?xml version="1.0"?>
            <MPD type="static"><Period><AdaptationSet contentType="video">
              <Representation id="v" bandwidth="100">
                <SegmentList><SegmentURL media="s.m4s" mediaRange="100-50"/></SegmentList>
              </Representation>
            </AdaptationSet></Period></MPD>
        """.trimIndent()
        try {
            DashParser.parse(badRange, DashTestFixtures.MPD_URL)
            fail("Expected MALFORMED")
        } catch (e: DashRejectedException) {
            assertEquals(DashRejectionReason.MALFORMED, e.reason)
        }
    }

    @Test
    fun `timeline entry with a negative repeat is rejected as malformed`() {
        val badTimeline = """
            <?xml version="1.0"?>
            <MPD type="static"><Period><AdaptationSet contentType="video">
              <Representation id="v" bandwidth="100">
                <SegmentTemplate media="c_${'$'}Number${'$'}.m4s">
                  <SegmentTimeline><S t="0" d="4000" r="-2"/></SegmentTimeline>
                </SegmentTemplate>
              </Representation>
            </AdaptationSet></Period></MPD>
        """.trimIndent()
        try {
            DashParser.parse(badTimeline, DashTestFixtures.MPD_URL)
            fail("Expected MALFORMED")
        } catch (e: DashRejectedException) {
            assertEquals(DashRejectionReason.MALFORMED, e.reason)
        }
    }

    @Test
    fun `relative reference without an MPD URI is malformed`() {
        // The parser keeps segment references raw; resolution happens in the analyzer, which
        // must reject relative references when no MPD URI is known.
        try {
            DashAnalyzer.analyzeMpd(DashTestFixtures.MPD_SEGMENT_LIST, null, DashTestFixtures.SAME_ORIGIN_POLICY)
            fail("Expected MALFORMED")
        } catch (e: DashRejectedException) {
            assertEquals(DashRejectionReason.MALFORMED, e.reason)
        }
    }
}
