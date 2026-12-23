package com.hyperdm.app.downloads

import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.MANIFEST_VARIANT_MARKER
import com.hyperdm.downloads.ManifestTransferOutcome
import com.hyperdm.media.dash.DashAnalysisResult
import com.hyperdm.media.dash.DashAnalyzer
import com.hyperdm.media.dash.DashSourcePolicy
import com.hyperdm.media.dash.DashTransferPlan
import com.hyperdm.media.hls.HlsAnalysisResult
import com.hyperdm.media.hls.HlsAnalyzer
import com.hyperdm.media.hls.HlsSourcePolicy
import com.hyperdm.media.output.AssemblyInput
import com.hyperdm.media.output.AssemblyPlanResult
import com.hyperdm.media.output.AssemblyPlanner
import com.hyperdm.media.output.AssemblyResult
import com.hyperdm.media.output.ByteRange
import com.hyperdm.media.output.ContainerKind
import com.hyperdm.media.output.InitSegmentInfo
import com.hyperdm.media.output.MediaMuxerAssembler
import com.hyperdm.media.output.SegmentInfo
import com.hyperdm.media.output.StreamPlan
import com.hyperdm.media.output.TrackKind
import com.hyperdm.media.output.TrackOption
import kotlinx.coroutines.CancellationException

/**
 * Resolves and assembles one chosen HLS/DASH quality into a playable MP4.
 *
 * The download sheet carries the chosen rendition as the manifest URL with a `#r<index>` marker
 * (the index into the enriched variant list). A normal single-file transfer would fetch the
 * playlist text and fail `isMedia()`, so `DownloadQueue` delegates manifest jobs here. This
 * adapter:
 *  1. fetches the master/manifest through the shared `:core` client;
 *  2. selects the exact variant matching [MANIFEST_VARIANT_MARKER] for HLS, or the matching
 *     representation for DASH;
 *  3. fetches that rendition's media playlist / segment list;
 *  4. builds an [AssemblyInput] and hands it to [MediaMuxerAssembler] to fetch segments and mux MP4.
 *
 * Failure reasons are fixed, redacted text — never a URL, query string, header or credential.
 */
internal suspend fun assembleManifestStream(
    http: HttpClient,
    job: DownloadJob,
    target: String,
    onProgress: suspend (Long, Long) -> Unit,
): ManifestTransferOutcome? {
    val marker = Regex(MANIFEST_VARIANT_MARKER + "(\\d+)$")
    val match = marker.find(job.url) ?: return null
    val variantIndex = match.groupValues[1].toIntOrNull() ?: return null
    val manifestUrl = job.url.removeRange(match.range)
    val context = RequestContext(manifestUrl, referrer = job.referrer)

    return try {
        val manifest = http.probe(context, maxBytes = MAX_MANIFEST_BYTES)
        if (manifest.code !in 200..299) {
            return ManifestTransferOutcome.Failed("The stream could not be reached (HTTP ${manifest.code})")
        }
        val text = manifest.bytes?.toString(Charsets.UTF_8)
            ?: return ManifestTransferOutcome.Failed("The stream manifest was empty")

        val policy = HlsSourcePolicy.sameOriginAs(manifestUrl)
        val input = if (looksLikeDash(text)) {
            dashAssemblyInput(text, manifestUrl, variantIndex)
        } else {
            hlsAssemblyInput(text, manifestUrl, variantIndex, policy, http, job.referrer)
        } ?: return ManifestTransferOutcome.Failed("The selected quality could not be assembled")

        val planned = AssemblyPlanner.plan(input)
        val plan = when (planned) {
            is AssemblyPlanResult.Ready -> planned.plan
            is AssemblyPlanResult.Rejected -> return ManifestTransferOutcome.Failed("The selected quality is not downloadable")
            else -> return ManifestTransferOutcome.Failed("The selected quality is not downloadable")
        }
        val assembler = MediaMuxerAssembler(http, referrer = job.referrer)
        when (val result = assembler.assemble(plan, target, onProgress)) {
            is AssemblyResult.Completed -> ManifestTransferOutcome.Completed(result.outputFile)
            is AssemblyResult.Failed -> ManifestTransferOutcome.Failed(result.reason)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        ManifestTransferOutcome.Failed("The video could not be downloaded. Check the connection and retry.")
    }
}

private suspend fun hlsAssemblyInput(
    masterOrMediaText: String,
    manifestUrl: String,
    variantIndex: Int,
    policy: HlsSourcePolicy,
    http: HttpClient,
    referrer: String?,
): AssemblyInput? {
    val hasVariants = masterOrMediaText.contains("#EXT-X-STREAM-INF")
    val mediaText: String
    val mediaUri: String
    val mediaVariant: com.hyperdm.media.hls.HlsVariant?
    if (hasVariants) {
        val master = when (val analysis = HlsAnalyzer.analyzeMaster(masterOrMediaText, manifestUrl, policy)) {
            is HlsAnalysisResult.MasterReady -> analysis.master
            else -> return null
        }
        val variant = master.variants.getOrNull(variantIndex) ?: return null
        val fetched = http.probe(
            RequestContext(variant.uri, referrer = referrer),
            maxBytes = MAX_MANIFEST_BYTES,
        )
        if (fetched.code !in 200..299) return null
        mediaText = fetched.bytes?.toString(Charsets.UTF_8) ?: return null
        mediaUri = variant.uri
        mediaVariant = variant
    } else {
        mediaText = masterOrMediaText
        mediaUri = manifestUrl
        mediaVariant = null
    }
    val analyzed = HlsAnalyzer.analyzeMedia(mediaText, mediaUri, policy, mediaVariant)
    val plan = (analyzed as? HlsAnalysisResult.PlanReady)?.plan ?: return null
    return AssemblyPlanner.fromHlsPlan(plan)
}

private fun dashAssemblyInput(
    mpdText: String,
    mpdUri: String,
    variantIndex: Int,
): AssemblyInput? {
    val policy = DashSourcePolicy.sameOriginAs(mpdUri)
    val mpd = when (val analysis = DashAnalyzer.analyzeMpd(mpdText, mpdUri, policy)) {
        is DashAnalysisResult.MpdReady -> analysis.mpd
        else -> return null
    }
    val selection = DashAnalyzer.selectionAt(mpd, variantIndex) ?: return null
    val plan = when (val built = DashAnalyzer.buildPlan(mpd, selection)) {
        is DashAnalysisResult.PlanReady -> built.plan
        else -> return null
    }
    return dashInputFromPlan(plan)
}

private fun dashInputFromPlan(plan: DashTransferPlan): AssemblyInput = AssemblyInput(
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
    containerHint = ContainerKind.MP4,
)

private fun looksLikeDash(text: String): Boolean {
    val trimmed = text.trimStart()
    return trimmed.startsWith("<MPD", ignoreCase = true) ||
        (trimmed.startsWith("<?xml", ignoreCase = true) && text.contains("<MPD", ignoreCase = true))
}

private const val MAX_MANIFEST_BYTES = 8L * 1024 * 1024
