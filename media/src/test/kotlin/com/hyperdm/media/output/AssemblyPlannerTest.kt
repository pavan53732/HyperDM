package com.hyperdm.media.output

import com.hyperdm.media.hls.HlsByteRange
import com.hyperdm.media.hls.HlsInitSegment
import com.hyperdm.media.hls.HlsSegment
import com.hyperdm.media.hls.HlsTransferPlan
import com.hyperdm.media.hls.HlsVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AssemblyPlannerTest {

    private fun segment(index: Int, durationMs: Long = 9_000L, range: ByteRange? = null, discontinuity: Boolean = false) =
        SegmentInfo(index = index, uri = "https://cdn.example.com/seg-$index.ts", durationMs = durationMs, byteRange = range, discontinuityBefore = discontinuity)

    private fun videoStream(
        segments: List<SegmentInfo> = listOf(segment(0), segment(1), segment(2)),
        init: InitSegmentInfo? = InitSegmentInfo("https://cdn.example.com/init.mp4"),
    ) = StreamPlan(kind = TrackKind.VIDEO, init = init, segments = segments)

    private fun audioStream(segments: List<SegmentInfo> = listOf(segment(0, 8_000L), segment(1, 8_000L))) =
        StreamPlan(
            kind = TrackKind.AUDIO,
            init = null,
            segments = segments,
            track = TrackOption(id = "a1", kind = TrackKind.AUDIO, label = "English", language = "en"),
        )

    @Test
    fun `single stream plan orders init before segments in playlist order`() {
        val result = AssemblyPlanner.plan(AssemblyInput(streams = listOf(videoStream())))
        assertTrue(result is AssemblyPlanResult.Ready)
        val plan = (result as AssemblyPlanResult.Ready).plan
        assertEquals(false, plan.requiresMuxing)
        val order = plan.toConcatOrder()
        assertEquals(4, order.size)
        assertTrue(order[0] is AssemblyStep.InitSeg)
        assertEquals("https://cdn.example.com/init.mp4", (order[0] as AssemblyStep.InitSeg).init.uri)
        val segments = order.drop(1).map { (it as AssemblyStep.MediaSegment).segment }
        assertEquals(listOf(0, 1, 2), segments.map { it.index })
        assertEquals(listOf("https://cdn.example.com/seg-0.ts", "https://cdn.example.com/seg-1.ts", "https://cdn.example.com/seg-2.ts"), segments.map { it.uri })
    }

    @Test
    fun `empty input is rejected`() {
        val result = AssemblyPlanner.plan(AssemblyInput(streams = emptyList()))
        assertTrue(result is AssemblyPlanResult.Rejected)
        assertEquals("no streams to assemble", (result as AssemblyPlanResult.Rejected).reason)
    }

    @Test
    fun `a video stream is required`() {
        val result = AssemblyPlanner.plan(AssemblyInput(streams = listOf(audioStream())))
        assertTrue(result is AssemblyPlanResult.Rejected)
        assertTrue((result as AssemblyPlanResult.Rejected).reason.contains("video"))
    }

    @Test
    fun `video stream without segments is rejected`() {
        val result = AssemblyPlanner.plan(AssemblyInput(streams = listOf(videoStream(segments = emptyList()))))
        assertTrue(result is AssemblyPlanResult.Rejected)
        assertTrue((result as AssemblyPlanResult.Rejected).reason.contains("no segments"))
    }

    @Test
    fun `multi-stream plan requires muxing and refuses byte concatenation`() {
        val result = AssemblyPlanner.plan(AssemblyInput(streams = listOf(videoStream(), audioStream())))
        assertTrue(result is AssemblyPlanResult.Ready)
        val plan = (result as AssemblyPlanResult.Ready).plan
        assertEquals(true, plan.requiresMuxing)
        assertTrue(plan.warnings.any { it.contains("device muxer") })
        assertThrows(IllegalArgumentException::class.java) { plan.toConcatOrder() }
    }

    @Test
    fun `metadata propagates from streams and variant`() {
        val videoSegments = listOf(
            segment(0, 9_000L, ByteRange(0L, 500_000L)),
            segment(1, 9_000L, ByteRange(500_000L, 400_000L)),
            segment(2, 6_000L, ByteRange(900_000L, 300_000L), discontinuity = true),
        )
        val audioSegments = listOf(
            segment(0, 8_000L, ByteRange(0L, 100_000L)),
            segment(1, 7_000L, ByteRange(100_000L, 100_000L)),
        )
        val subtitleStream = StreamPlan(
            kind = TrackKind.SUBTITLE,
            init = null,
            segments = emptyList(),
            track = TrackOption(id = "s1", kind = TrackKind.SUBTITLE, label = "EN subs", language = "fr"),
        )
        val input = AssemblyInput(
            streams = listOf(videoStream(videoSegments), audioStream(audioSegments), subtitleStream),
            containerHint = ContainerKind.MP4,
            variantCodecs = "avc1.640028",
            variantWidth = 1920,
            variantHeight = 1080,
            variantBandwidth = 3_200_000L,
        )
        val result = AssemblyPlanner.plan(input)
        assertTrue(result is AssemblyPlanResult.Ready)
        val plan = (result as AssemblyPlanResult.Ready).plan
        assertEquals(24_000L, plan.expectedDurationMs) // longest stream wins (video)
        assertEquals(1_400_000L, plan.expectedBytes) // sum of known segment lengths
        assertEquals(ContainerKind.MP4, plan.containerHint)
        val metadata = plan.metadata
        assertEquals("avc1.640028", metadata.codecs)
        assertEquals(1920, metadata.resolutionWidth)
        assertEquals(1080, metadata.resolutionHeight)
        assertEquals(3_200_000L, metadata.bandwidthBps)
        assertEquals(setOf("en", "fr"), metadata.languages)
        assertEquals(true, metadata.includesAlternativeAudio)
        assertEquals(true, metadata.includesSubtitles)
        assertTrue(plan.warnings.any { it.contains("subtitle") })
    }

    @Test
    fun `hls transfer plan maps to a video assembly input with init`() {
        val input = AssemblyPlanner.fromHlsPlan(transferPlan(withInit = true))
        assertEquals(ContainerKind.MP4, input.containerHint)
        assertEquals(1, input.streams.size)
        val stream = input.streams.single()
        assertEquals(TrackKind.VIDEO, stream.kind)
        assertEquals("https://cdn.example.com/init.mp4", stream.init?.uri)
        assertEquals(3, stream.segments.size)
        assertEquals(500_000L, stream.segments[1].byteRange?.offset)
        assertEquals(400_000L, stream.segments[1].byteRange?.length)
        assertEquals(true, stream.segments[2].discontinuityBefore)
        assertTrue(stream.track?.label.orEmpty().contains("1080p"))
        assertEquals("avc1.640028", input.variantCodecs)
        assertEquals(1920, input.variantWidth)
        assertEquals(1080, input.variantHeight)
        assertEquals(3_200_000L, input.variantBandwidth)
    }

    @Test
    fun `hls transfer plan without init hints mpeg ts`() {
        val input = AssemblyPlanner.fromHlsPlan(transferPlan(withInit = false))
        assertEquals(ContainerKind.MPEG_TS, input.containerHint)
        assertEquals(null, input.streams.single().init)
    }

    private fun transferPlan(withInit: Boolean): HlsTransferPlan {
        val variant = HlsVariant(
            uri = "video-1080.m3u8",
            bandwidth = 3_200_000L,
            averageBandwidth = null,
            resolutionWidth = 1920,
            resolutionHeight = 1080,
            codecs = "avc1.640028",
            frameRate = null,
            audioGroup = null,
            score = null,
        )
        val segments = listOf(
            HlsSegment(0, "https://cdn.example.com/seg-0.ts", 9_000L, HlsByteRange(0L, 500_000L), false, null),
            HlsSegment(1, "https://cdn.example.com/seg-1.ts", 9_000L, HlsByteRange(500_000L, 400_000L), false, null),
            HlsSegment(2, "https://cdn.example.com/seg-2.ts", 6_000L, HlsByteRange(900_000L, 300_000L), true, null),
        )
        val init = if (withInit) {
            HlsInitSegment("https://cdn.example.com/init.mp4", HlsByteRange(0L, 720L))
        } else {
            null
        }
        return HlsTransferPlan(
            variant = variant,
            mediaUri = "https://cdn.example.com/video-1080.m3u8",
            segments = segments,
            initSegment = init,
            totalDurationMs = 24_000L,
            estimatedBytes = null,
            mediaSequence = 0L,
        )
    }
}
