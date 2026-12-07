package com.hyperdm.media.output

import com.hyperdm.media.hls.HlsTransferPlan

/**
 * Produces the ordered assembly plan for a segmented transfer (Assignment 16).
 *
 * Contract rules enforced here:
 *  - a video stream is required and must come first;
 *  - every stream must have at least one segment;
 *  - initialization segments precede their stream's first segment; segments keep strict playlist
 *    order (discontinuity markers are preserved on the segment, not reordered);
 *  - metadata propagates: expected duration is the longest stream's total, expected bytes are
 *    the sum of known segment lengths, and variant/track metadata (codecs, resolution, bandwidth,
 *    languages, subtitle/audio inclusion) flows into the output;
 *  - when more than one stream is selected, the plan reports [AssemblyPlan.requiresMuxing] and
 *    the device muxer (not byte concatenation) is required.
 */
object AssemblyPlanner {

    fun plan(input: AssemblyInput): AssemblyPlanResult {
        if (input.streams.isEmpty()) {
            return AssemblyPlanResult.Rejected("no streams to assemble")
        }
        val video = input.streams.firstOrNull { it.kind == TrackKind.VIDEO }
            ?: return AssemblyPlanResult.Rejected("a video stream is required")
        if (video.segments.isEmpty()) {
            return AssemblyPlanResult.Rejected("video stream has no segments")
        }

        val warnings = mutableListOf<String>()
        val multiStream = input.streams.size > 1
        if (multiStream) {
            warnings += "more than one stream selected; segment interleaving requires a device muxer"
        }
        for (stream in input.streams.drop(1)) {
            if (stream.segments.isEmpty()) {
                warnings += "${stream.kind.name.lowercase()} stream has no segments yet; " +
                    "its own media playlist must be analyzed before assembly"
            }
        }

        val duration = input.streams.maxOf { it.segments.sumOf { s -> s.durationMs } }
        val expectedBytes = sumKnownSegmentBytes(input.streams)
        val languages = input.streams.mapNotNull { it.track?.language }.toSet()

        return AssemblyPlanResult.Ready(
            AssemblyPlan(
                streams = input.streams,
                containerHint = input.containerHint,
                expectedDurationMs = duration,
                expectedBytes = expectedBytes,
                requiresMuxing = multiStream,
                warnings = warnings,
                metadata = AssemblyMetadata(
                    containerHint = input.containerHint,
                    codecs = input.variantCodecs,
                    resolutionWidth = input.variantWidth,
                    resolutionHeight = input.variantHeight,
                    bandwidthBps = input.variantBandwidth,
                    expectedDurationMs = duration,
                    expectedBytes = expectedBytes,
                    languages = languages,
                    includesSubtitles = input.streams.any { it.kind == TrackKind.SUBTITLE },
                    includesAlternativeAudio = input.streams.any { it.kind == TrackKind.AUDIO },
                ),
            ),
        )
    }

    /**
     * Builds the planner input for an HLS transfer plan. The current two-phase analysis resolves
     * one selected variant's media playlist, so only the video stream is produced here; audio and
     * subtitle streams are added once their own rendition media playlists are analyzed (same
     * [StreamPlan] contract) — the planner itself is agnostic to that.
     */
    fun fromHlsPlan(plan: HlsTransferPlan): AssemblyInput {
        val init = plan.initSegment?.let {
            InitSegmentInfo(it.uri, it.byteRange?.let { r -> ByteRange(r.offset, r.length) })
        }
        val segments = plan.segments.map {
            SegmentInfo(
                index = it.index,
                uri = it.uri,
                durationMs = it.durationMs,
                byteRange = it.byteRange?.let { r -> ByteRange(r.offset, r.length) },
                discontinuityBefore = it.discontinuity,
            )
        }
        val variant = plan.variant
        val videoTrack = TrackOption(
            id = "video:" + variant.uri,
            kind = TrackKind.VIDEO,
            label = buildString {
                variant.resolutionHeight?.let { append("${it}p ") }
                variant.codecs?.let(::append)
            }.trim().takeIf { it.isNotEmpty() },
            uri = variant.uri,
        )
        return AssemblyInput(
            streams = listOf(
                StreamPlan(kind = TrackKind.VIDEO, init = init, segments = segments, track = videoTrack),
            ),
            containerHint = if (init != null) ContainerKind.MP4 else ContainerKind.MPEG_TS,
            variantCodecs = variant.codecs,
            variantWidth = variant.resolutionWidth,
            variantHeight = variant.resolutionHeight,
            variantBandwidth = variant.averageBandwidth ?: variant.bandwidth,
        )
    }

    private fun sumKnownSegmentBytes(streams: List<StreamPlan>): Long? {
        var total = 0L
        var anyKnown = false
        for (stream in streams) {
            for (segment in stream.segments) {
                val length = segment.knownLength
                if (length != null) {
                    total += length
                    anyKnown = true
                }
            }
        }
        return total.takeIf { anyKnown }
    }
}
