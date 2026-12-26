package com.hyperdm.app.downloads

import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.media.dash.DashAnalysisResult
import com.hyperdm.media.dash.DashMpd
import com.hyperdm.media.dash.DashAnalyzer
import com.hyperdm.media.dash.DashSourcePolicy
import com.hyperdm.media.hls.HlsAnalysisResult
import com.hyperdm.media.hls.HlsAnalyzer
import com.hyperdm.media.hls.HlsParser
import com.hyperdm.media.hls.HlsSourcePolicy
import com.hyperdm.media.output.AssemblyInput
import com.hyperdm.media.output.AssemblyPlanResult
import com.hyperdm.media.output.AssemblyResult
import com.hyperdm.media.output.ByteRange
import com.hyperdm.media.output.InitSegmentInfo
import com.hyperdm.media.output.MediaAssembler
import com.hyperdm.media.output.SegmentInfo
import com.hyperdm.media.output.AssemblyPlanner
import com.hyperdm.media.output.StreamPlan
import com.hyperdm.media.output.TrackKind
import com.hyperdm.media.output.TrackOption

/**
 * Remuxes a completed HLS/DASH download into a single MP4.
 *
 * [DownloadQueue] stores the manifest URL as the job URL and its [com.hyperdm.downloads.transfer.SegmentedTransferPlan] as the byte-range chunks of that manifest. The manifest itself is not media, so the segments must be re-fetched and re-assembled from the playlist. This helper therefore:
 *  1. fetches the manifest (the job URL) text;
 *  2. parses it as HLS (media playlist) or DASH (MPD);
 *  3. builds a [AssemblyInput] with the init segment and media segments in playlist order;
 *  4. plans it and hands the [MediaAssembler] the resulting [com.hyperdm.media.output.AssemblyPlan].
 *
 * The downloaded manifest bytes are discarded; the remuxed MP4 is written to [target]. Returns
 * the final file path on success, or null when the source is not a remuxable VOD manifest.
 *
 * `:downloads` keeps no dependency on `:media`; this adapter lives in `:app` and is the only
 * place that turns a manifest into a remux plan.
 */
internal suspend fun remuxSegments(
    http: HttpClient,
    mediaAssembler: MediaAssembler,
    job: com.hyperdm.downloads.DownloadJob,
    target: String,
    onProgress: suspend (Long, Long) -> Unit,
): String? {
    val manifestUrl = job.url
    // Reuse the caller's shared client and replay the job's authorized headers/referrer so
    // session-gated manifests still resolve. Cross-origin referrer stripping stays in HttpClient.
    val manifestContext = RequestContext(manifestUrl, job.headers, referrer = job.referrer)
    val manifestText = runCatching {
        http.probe(manifestContext, maxBytes = 8 shl 20).bytes?.toString(Charsets.UTF_8)
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null

    val input: AssemblyInput? = if (looksLikeDash(manifestText)) dashInput(manifestText, manifestUrl) else hlsInput(manifestText, manifestUrl)
    val inputNonNull = input ?: return null
    val planned = AssemblyPlanner.plan(inputNonNull)
    val plan = when (planned) {
        is AssemblyPlanResult.Ready -> planned.plan
        is AssemblyPlanResult.Rejected -> return null
    }
    val result = mediaAssembler.assemble(plan, target, onProgress)
    return if (result is AssemblyResult.Completed) result.outputFile else null
}

private fun looksLikeDash(text: String): Boolean {
    val trimmed = text.trimStart()
    return trimmed.startsWith("<MPD", ignoreCase = true) ||
        (trimmed.startsWith("<?xml", ignoreCase = true) && text.contains("<MPD", ignoreCase = true))
}

/** Builds a single-video-stream [AssemblyInput] from an HLS media playlist. */
private fun hlsInput(mediaText: String, mediaUri: String): AssemblyInput? {
    val policy = HlsSourcePolicy.sameOriginAs(mediaUri)
    return when (val analysis = HlsAnalyzer.analyzeMedia(mediaText, mediaUri, policy)) {
        is HlsAnalysisResult.PlanReady -> hlsInputFromPlan(analysis.plan)
        else -> null
    }
}

private fun hlsInputFromPlan(plan: com.hyperdm.media.hls.HlsTransferPlan): AssemblyInput = AssemblyInput(
    streams = listOf(
        StreamPlan(
            kind = TrackKind.VIDEO,
            init = plan.initSegment?.let {
                InitSegmentInfo(it.uri, it.byteRange?.let { r -> ByteRange(r.offset, r.length) })
            },
            segments = plan.segments.map { segment ->
                SegmentInfo(
                    index = segment.index,
                    uri = segment.uri,
                    durationMs = segment.durationMs,
                    byteRange = segment.byteRange?.let { r -> ByteRange(r.offset, r.length) },
                    discontinuityBefore = segment.discontinuity,
                )
            },
            track = TrackOption(id = "video", kind = TrackKind.VIDEO, label = null, uri = plan.mediaUri),
        ),
    ),
    containerHint = if (plan.initSegment != null) com.hyperdm.media.output.ContainerKind.MP4 else com.hyperdm.media.output.ContainerKind.MPEG_TS,
)

/** Builds a single-video-stream [AssemblyInput] from a static DASH MPD. */
private fun dashInput(mpdText: String, mpdUri: String): AssemblyInput? {
    val policy = DashSourcePolicy.sameOriginAs(mpdUri)
    return when (val analysis = DashAnalyzer.analyzeMpd(mpdText, mpdUri, policy)) {
        is DashAnalysisResult.MpdReady -> dashInputFromPlan(analysis.mpd)
        else -> null
    }
}

private fun dashInputFromPlan(mpd: DashMpd): AssemblyInput? {
    val selection = DashAnalyzer.selectRepresentation(mpd, com.hyperdm.media.dash.DashQualityContext())
    return when (val built = DashAnalyzer.buildPlan(mpd, selection)) {
        is DashAnalysisResult.PlanReady -> dashInputFromPlan(built.plan)
        else -> null
    }
}

private fun dashInputFromPlan(plan: com.hyperdm.media.dash.DashTransferPlan): AssemblyInput = AssemblyInput(
    streams = listOf(
        StreamPlan(
            kind = TrackKind.VIDEO,
            init = plan.initSegment?.let {
                InitSegmentInfo(it.uri, it.range?.let { r -> ByteRange(r.start, r.length) })
            },
            segments = plan.segments.map { segment ->
                SegmentInfo(
                    index = segment.index,
                    uri = segment.uri,
                    durationMs = segment.durationMs,
                    byteRange = segment.range?.let { r -> ByteRange(r.start, r.length) },
                )
            },
            track = TrackOption(id = "video", kind = TrackKind.VIDEO, label = null, uri = plan.mpdUri),
        ),
    ),
    containerHint = com.hyperdm.media.output.ContainerKind.MP4,
)

