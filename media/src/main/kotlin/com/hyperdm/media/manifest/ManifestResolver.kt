package com.hyperdm.media.manifest

import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.core.network.UrlRedaction
import com.hyperdm.media.dash.DashAdaptationSet
import com.hyperdm.media.dash.DashAnalysisResult
import com.hyperdm.media.dash.DashAnalyzer
import com.hyperdm.media.dash.DashMpd
import com.hyperdm.media.dash.DashQualityContext
import com.hyperdm.media.dash.DashRejectedException
import com.hyperdm.media.dash.DashRepCandidate
import com.hyperdm.media.dash.DashSourcePolicy
import com.hyperdm.media.dash.DashTransferPlan
import com.hyperdm.media.dash.DashUnsupportedReason
import com.hyperdm.media.hls.HlsAnalysisResult
import com.hyperdm.media.hls.HlsAnalyzer
import com.hyperdm.media.hls.HlsQualityContext
import com.hyperdm.media.hls.HlsRejectedException
import com.hyperdm.media.hls.HlsRendition
import com.hyperdm.media.hls.HlsSourcePolicy
import com.hyperdm.media.hls.HlsTransferPlan
import com.hyperdm.media.hls.HlsUnsupportedReason
import com.hyperdm.media.hls.HlsVariant
import kotlinx.coroutines.CancellationException

/**
 * Turns an observed HLS or DASH source into a download-sheet eligibility result.
 *
 * This is the wiring layer between browser observations and the pure analyzers: it fetches the
 * manifest text through the shared `:core` [HttpClient] (with the original authorized
 * [RequestContext]), runs [HlsAnalyzer]/[DashAnalyzer], and normalizes both families into one
 * [ManifestResolution].
 *
 * The resolver never owns a second HTTP client or credential policy, and it never puts a full
 * URL, query string, header, cookie, or key material into user-facing text. Labels use
 * [UrlRedaction]. Full segment URLs stay inside the returned transfer plan, which belongs to the
 * internal transfer path.
 *
 * HLS needs two reads (master, then the selected media playlist); DASH needs one (the MPD carries
 * its segment sources). Every read is bounded by [MAX_MANIFEST_BYTES].
 */
class ManifestResolver(private val fetcher: ManifestFetcher) {

    /**
     * Resolves [source] using [context] as the authorized request.
     *
     * [context] is passed to [ManifestFetcher] unchanged for the first read. For the HLS media
     * playlist the resolver derives a copy that only replaces `url` with the selected variant's
     * URI; headers, cookies, referrer, and tab/document attribution are preserved, and `:core`
     * re-applies its per-destination credential scope.
     */
    suspend fun resolve(source: ManifestSource, context: RequestContext): ManifestResolution =
        when (source) {
            is ManifestSource.Hls -> resolveHls(source, context)
            is ManifestSource.Dash -> resolveDash(source, context)
        }

    private fun isStandaloneMediaPlaylist(text: String): Boolean =
        text.lineSequence().any { line ->
            val trimmed = line.trimStart()
            trimmed.startsWith("#EXTINF:") || trimmed.startsWith("#EXT-X-MEDIA-SEQUENCE:")
        }

    /** A media playlist may be observed directly, without an intermediate master playlist. */
    private fun resolveStandaloneHls(source: ManifestSource.Hls, text: String): ManifestResolution {
        val resolution = try {
            HlsAnalyzer.analyzeMedia(text, source.url, source.policy)
        } catch (e: HlsRejectedException) {
            return invalidManifest(source.url, "HLS", e.reason.name)
        }
        return when (resolution) {
            is HlsAnalysisResult.Unsupported -> resolution.reason.toResolution(resolution.detail, source.url)
            is HlsAnalysisResult.MasterReady -> invalidManifest(source.url, "HLS", "unexpected master")
            is HlsAnalysisResult.PlanReady -> {
                if (resolution.plan.segments.isEmpty()) {
                    return ManifestResolution.Unsupported(
                        reason = ManifestUnsupportedReason.NO_SEGMENT_INFO,
                        sourceLabel = UrlRedaction.hostLabel(source.url),
                    )
                }
                val variant = resolution.plan.variant.toManifestVariant(0)
                ManifestResolution.Ready(
                    plan = ManifestPlan.Hls(resolution.plan),
                    variants = listOf(variant),
                    tracks = emptyList(),
                    selectedVariant = variant,
                )
            }
        }
    }

    // ------------------------------------------------------------------ HLS

    private suspend fun resolveHls(
        source: ManifestSource.Hls,
        context: RequestContext,
    ): ManifestResolution {
        val masterText = when (val fetched = fetch(context, ManifestKind.HLS)) {
            is Fetched.Failure -> return fetched.toResolution(source.url)
            is Fetched.Body -> fetched.text
        }

        if (isStandaloneMediaPlaylist(masterText)) return resolveStandaloneHls(source, masterText)

        val master = try {
            HlsAnalyzer.analyzeMaster(masterText, source.url, source.policy)
        } catch (e: HlsRejectedException) {
            return invalidManifest(source.url, "HLS", e.reason.name)
        }

        val masterPlaylist = when (master) {
            is HlsAnalysisResult.MasterReady -> master.master
            is HlsAnalysisResult.Unsupported -> return master.reason.toResolution(master.detail, source.url)
            is HlsAnalysisResult.PlanReady -> return invalidManifest(source.url, "HLS", "unexpected plan")
        }

        val selection = HlsAnalyzer.selectVariant(masterPlaylist.variants, source.quality)
        val mediaContext = context.copy(url = selection.variant.uri)

        val mediaText = when (val fetched = fetch(mediaContext, ManifestKind.HLS)) {
            is Fetched.Failure -> return fetched.toResolution(source.url)
            is Fetched.Body -> fetched.text
        }

        val media = try {
            HlsAnalyzer.analyzeMedia(mediaText, selection.variant.uri, source.policy, selection.variant)
        } catch (e: HlsRejectedException) {
            return invalidManifest(source.url, "HLS", e.reason.name)
        }

        return when (media) {
            is HlsAnalysisResult.PlanReady -> {
                val variants = masterPlaylist.variants.mapIndexed { index, variant ->
                    variant.toManifestVariant(index)
                }
                ManifestResolution.Ready(
                    plan = ManifestPlan.Hls(media.plan),
                    variants = variants,
                    tracks = masterPlaylist.renditions.map { it.toManifestTrack() },
                    selectedVariant = variants.getOrNull(masterPlaylist.variants.indexOf(selection.variant)),
                )
            }

            is HlsAnalysisResult.Unsupported -> media.reason.toResolution(media.detail, source.url)
            is HlsAnalysisResult.MasterReady -> invalidManifest(source.url, "HLS", "unexpected master")
        }
    }

    // ------------------------------------------------------------------ DASH

    private suspend fun resolveDash(
        source: ManifestSource.Dash,
        context: RequestContext,
    ): ManifestResolution {
        val text = when (val fetched = fetch(context, ManifestKind.DASH)) {
            is Fetched.Failure -> return fetched.toResolution(source.url)
            is Fetched.Body -> fetched.text
        }

        val analyzed = try {
            DashAnalyzer.analyzeMpd(text, source.url, source.policy)
        } catch (e: DashRejectedException) {
            return invalidManifest(source.url, "DASH", e.reason.name)
        }

        val mpd = when (analyzed) {
            is DashAnalysisResult.MpdReady -> analyzed.mpd
            is DashAnalysisResult.Unsupported -> return analyzed.reason.toResolution(analyzed.detail, source.url)
            is DashAnalysisResult.PlanReady -> return invalidManifest(source.url, "DASH", "unexpected plan")
        }

        val selection = try {
            DashAnalyzer.selectRepresentation(mpd, source.quality)
        } catch (_: IllegalArgumentException) {
            return invalidManifest(source.url, "DASH", "no selectable representation")
        }

        val planned = try {
            DashAnalyzer.buildPlan(mpd, selection)
        } catch (e: DashRejectedException) {
            return invalidManifest(source.url, "DASH", e.reason.name)
        }

        return when (planned) {
            is DashAnalysisResult.PlanReady -> {
                val candidates = dashCandidates(mpd)
                val variants = candidates.mapIndexed { index, candidate ->
                    candidate.toManifestVariant(index)
                }
                ManifestResolution.Ready(
                    plan = ManifestPlan.Dash(planned.plan),
                    variants = variants,
                    tracks = dashTracks(mpd),
                    selectedVariant = variants.getOrNull(candidates.indexOf(selection.candidate)),
                )
            }

            is DashAnalysisResult.Unsupported -> planned.reason.toResolution(planned.detail, source.url)
            is DashAnalysisResult.MpdReady -> invalidManifest(source.url, "DASH", "unexpected MPD")
        }
    }

    /** Non-text representations in document order, mirroring the analyzer's selection pool. */
    private fun dashCandidates(mpd: DashMpd): List<DashRepCandidate> =
        mpd.periods.flatMap { period ->
            period.adaptationSets.filterNot { it.isTextTrack() }.flatMap { set ->
                set.representations.map { DashRepCandidate(it, set, period) }
            }
        }

    private fun dashTracks(mpd: DashMpd): List<ManifestTrack> =
        mpd.periods.flatMap { it.adaptationSets }.mapNotNull { set ->
            val kind = when {
                set.contentType == "audio" || set.mimeType?.startsWith("audio/") == true ->
                    ManifestTrackKind.AUDIO

                set.contentType == "text" || set.contentType == "subtitle" ||
                    set.mimeType?.startsWith("text/") == true -> ManifestTrackKind.SUBTITLES

                else -> return@mapNotNull null
            }
            ManifestTrack(kind = kind, label = set.lang ?: set.contentType, language = set.lang)
        }

    private fun DashAdaptationSet.isTextTrack(): Boolean =
        contentType == "text" || contentType == "subtitle" ||
            (mimeType?.startsWith("text/") == true)

    // ------------------------------------------------------------------ fetch

    private suspend fun fetch(context: RequestContext, kind: ManifestKind): Fetched {
        val response = try {
            fetcher.fetch(context, MAX_MANIFEST_BYTES)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Fetched.Failure(ManifestFailureReason.NETWORK_ERROR, null, e.javaClass.simpleName)
        }

        if (response.code !in 200..299) {
            return Fetched.Failure(failureFor(response.code), response.code, "HTTP ${response.code}")
        }
        if (!contentTypeMatches(kind, response.contentType)) {
            return Fetched.Failure(
                ManifestFailureReason.CONTENT_TYPE_MISMATCH,
                response.code,
                "expected a ${kind.name} manifest",
            )
        }
        val bytes = response.bytes
        if (bytes == null || bytes.isEmpty()) {
            return Fetched.Failure(ManifestFailureReason.EMPTY_RESPONSE, response.code, "empty body")
        }
        if (bytes.size.toLong() >= MAX_MANIFEST_BYTES ||
            (response.contentLength ?: -1L) > MAX_MANIFEST_BYTES
        ) {
            return Fetched.Failure(
                ManifestFailureReason.RESPONSE_TOO_LARGE,
                response.code,
                "body exceeds the manifest cap",
            )
        }
        val decoded = String(bytes, Charsets.UTF_8)
        val text = if (decoded.isNotEmpty() && decoded[0].code == 0xFEFF) decoded.substring(1) else decoded
        if (text.isBlank()) {
            return Fetched.Failure(ManifestFailureReason.EMPTY_RESPONSE, response.code, "blank body")
        }
        return Fetched.Body(text)
    }

    private fun failureFor(code: Int): ManifestFailureReason = when (code) {
        401, 403, 407 -> ManifestFailureReason.SIGN_IN_REQUIRED
        404, 410 -> ManifestFailureReason.NOT_FOUND
        408, 425, 429, 500, 502, 503, 504 -> ManifestFailureReason.HOST_UNAVAILABLE
        else -> ManifestFailureReason.HTTP_ERROR
    }

    private fun contentTypeMatches(kind: ManifestKind, contentType: String?): Boolean {
        val base = contentType?.substringBefore(';')?.trim()?.lowercase()
        if (base.isNullOrEmpty()) return true
        if (base in GENERIC_MANIFEST_TYPES) return true
        return base in when (kind) {
            ManifestKind.HLS -> HLS_CONTENT_TYPES
            ManifestKind.DASH -> DASH_CONTENT_TYPES
        }
    }

    // ------------------------------------------------------------------ mapping

    private fun invalidManifest(url: String, family: String, reason: String): ManifestResolution.Failed =
        ManifestResolution.Failed(
            reason = ManifestFailureReason.INVALID_MANIFEST,
            detail = "$family manifest rejected ($reason)",
            sourceLabel = UrlRedaction.hostLabel(url),
        )

    private fun Fetched.Failure.toResolution(url: String): ManifestResolution.Failed =
        ManifestResolution.Failed(
            reason = this.reason,
            httpStatus = this.httpStatus,
            detail = this.detail,
            sourceLabel = UrlRedaction.hostLabel(url),
        )

    private fun HlsUnsupportedReason.toResolution(detail: String?, url: String): ManifestResolution.Unsupported =
        ManifestResolution.Unsupported(
            reason = toManifestReason(),
            detail = detail,
            sourceLabel = UrlRedaction.hostLabel(url),
        )

    private fun HlsUnsupportedReason.toManifestReason(): ManifestUnsupportedReason = when (this) {
        HlsUnsupportedReason.LIVE -> ManifestUnsupportedReason.LIVE
        HlsUnsupportedReason.AES128_ENCRYPTED,
        HlsUnsupportedReason.SAMPLE_AES_ENCRYPTED,
        -> ManifestUnsupportedReason.ENCRYPTION

        HlsUnsupportedReason.DRM -> ManifestUnsupportedReason.DRM
    }

    private fun DashUnsupportedReason.toResolution(detail: String?, url: String): ManifestResolution.Unsupported =
        ManifestResolution.Unsupported(
            reason = toManifestReason(),
            detail = detail,
            sourceLabel = UrlRedaction.hostLabel(url),
        )

    private fun DashUnsupportedReason.toManifestReason(): ManifestUnsupportedReason = when (this) {
        DashUnsupportedReason.LIVE -> ManifestUnsupportedReason.LIVE
        DashUnsupportedReason.MULTI_PERIOD -> ManifestUnsupportedReason.MULTI_PERIOD
        DashUnsupportedReason.DRM -> ManifestUnsupportedReason.DRM
        DashUnsupportedReason.UNSUPPORTED_CODECS -> ManifestUnsupportedReason.UNSUPPORTED_CODECS
        DashUnsupportedReason.NO_SEGMENT_INFO -> ManifestUnsupportedReason.NO_SEGMENT_INFO
    }

    private fun HlsVariant.toManifestVariant(index: Int): ManifestVariant =
        ManifestVariant(
            id = "v$index",
            bandwidth = bandwidth,
            width = resolutionWidth,
            height = resolutionHeight,
            codecs = codecs,
        )

    private fun HlsRendition.toManifestTrack(): ManifestTrack =
        ManifestTrack(
            kind = when (type.uppercase()) {
                "AUDIO" -> ManifestTrackKind.AUDIO
                "SUBTITLES" -> ManifestTrackKind.SUBTITLES
                else -> ManifestTrackKind.OTHER
            },
            label = name,
            language = language,
            isDefault = isDefault,
        )

    private fun DashRepCandidate.toManifestVariant(index: Int): ManifestVariant =
        ManifestVariant(
            id = representation.id ?: "r$index",
            bandwidth = representation.bandwidth,
            width = representation.width,
            height = representation.height,
            codecs = representation.codecs ?: adaptationSet.codecs,
        )

    /** One bounded read: either manifest text or a typed failure. */
    private sealed interface Fetched {
        data class Body(val text: String) : Fetched

        data class Failure(
            val reason: ManifestFailureReason,
            val httpStatus: Int?,
            val detail: String?,
        ) : Fetched
    }

    companion object {
        /**
         * Upper bound for one manifest read. Manifests are text; this is generous for long VOD
         * playlists while still bounding memory. A response at or above the cap is rejected
         * rather than parsed from a truncated body.
         */
        const val MAX_MANIFEST_BYTES: Long = 4L * 1024 * 1024

        /** Production entry point: manifests are read through the shared `:core` client. */
        fun using(http: HttpClient): ManifestResolver = ManifestResolver(HttpManifestFetcher(http))

        private val GENERIC_MANIFEST_TYPES = setOf(
            "text/plain",
            "application/octet-stream",
            "binary/octet-stream",
            "application/xml",
            "text/xml",
        )

        private val HLS_CONTENT_TYPES = setOf(
            "application/vnd.apple.mpegurl",
            "application/x-mpegurl",
            "application/mpegurl",
            "audio/mpegurl",
            "audio/x-mpegurl",
        )

        private val DASH_CONTENT_TYPES = setOf(
            "application/dash+xml",
            "application/x-mpeg-dash+xml",
            "video/vnd.mpeg.dash.mpd",
        )
    }
}

/** The manifest families the resolver understands. */
enum class ManifestKind { HLS, DASH }

/** An observed manifest to resolve. The subtype carries the matching policy and quality context. */
sealed interface ManifestSource {

    val url: String
    val kind: ManifestKind

    data class Hls(
        override val url: String,
        val policy: HlsSourcePolicy,
        val quality: HlsQualityContext = HlsQualityContext(),
    ) : ManifestSource {
        override val kind: ManifestKind get() = ManifestKind.HLS
    }

    data class Dash(
        override val url: String,
        val policy: DashSourcePolicy,
        val quality: DashQualityContext = DashQualityContext(),
    ) : ManifestSource {
        override val kind: ManifestKind get() = ManifestKind.DASH
    }
}

/**
 * A bounded manifest read. Production uses [HttpManifestFetcher], which delegates to
 * `HttpClient.probe`; tests substitute a fake.
 */
fun interface ManifestFetcher {
    suspend fun fetch(context: RequestContext, maxBytes: Long): HttpClient.ProbeResult
}

/** The production [ManifestFetcher]: the shared core client, no second client or policy. */
class HttpManifestFetcher(private val http: HttpClient) : ManifestFetcher {
    override suspend fun fetch(context: RequestContext, maxBytes: Long): HttpClient.ProbeResult =
        http.probe(context, maxBytes)
}

/** Why a stream is understood but not downloadable in the first release. */
enum class ManifestUnsupportedReason(val message: String) {
    LIVE("Live or ongoing stream — download unavailable"),
    DRM("Protected stream (DRM) — download unavailable"),
    ENCRYPTION("Encrypted stream is not supported yet"),
    MULTI_PERIOD("Multi-period stream is not supported"),
    UNSUPPORTED_CODECS("The stream uses unsupported codecs"),
    NO_SEGMENT_INFO("No downloadable segments were found"),
}

/**
 * Why a manifest request failed. [SIGN_IN_REQUIRED] and [HOST_UNAVAILABLE] are the actionable
 * status-derived cases; the rest are generic.
 */
enum class ManifestFailureReason(val message: String) {
    SIGN_IN_REQUIRED("Sign in required"),
    HOST_UNAVAILABLE("Host is not responding"),
    NOT_FOUND("Stream not found"),
    HTTP_ERROR("Request failed"),
    CONTENT_TYPE_MISMATCH("Unexpected response format"),
    RESPONSE_TOO_LARGE("Manifest is too large"),
    EMPTY_RESPONSE("The server returned an empty manifest"),
    INVALID_MANIFEST("The manifest could not be read"),
    NETWORK_ERROR("Network error"),
}

enum class ManifestTrackKind { AUDIO, SUBTITLES, OTHER }

/** A selectable rendition. [id] is a stable opaque label, never a URL. */
data class ManifestVariant(
    val id: String,
    val bandwidth: Long,
    val width: Int? = null,
    val height: Int? = null,
    val codecs: String? = null,
) {
    val resolutionLabel: String?
        get() = height?.let { "${it}p" }
}

/** An associated audio/subtitle track. Never carries a URL. */
data class ManifestTrack(
    val kind: ManifestTrackKind,
    val label: String?,
    val language: String?,
    val isDefault: Boolean = false,
)

/** The resolved transfer plan, kept for the internal transfer path. */
sealed interface ManifestPlan {
    val segmentCount: Int

    data class Hls(val plan: HlsTransferPlan) : ManifestPlan {
        override val segmentCount: Int get() = plan.segments.size
    }

    data class Dash(val plan: DashTransferPlan) : ManifestPlan {
        override val segmentCount: Int get() = plan.segments.size
    }
}

/**
 * The outcome of manifest resolution. [displayText] is safe for the download sheet: it never
 * contains the source URL, its query, headers, cookies, or key material.
 */
sealed interface ManifestResolution {

    val displayText: String

    /** A downloadable plan plus the variants/tracks the sheet can offer. */
    data class Ready(
        val plan: ManifestPlan,
        val variants: List<ManifestVariant>,
        val tracks: List<ManifestTrack>,
        val selectedVariant: ManifestVariant? = null,
    ) : ManifestResolution {
        override val displayText: String
            get() = buildString {
                append("Ready to download")
                selectedVariant?.resolutionLabel?.let { append(" (").append(it).append(")") }
                append(" · ").append(plan.segmentCount).append(" segments")
            }
    }

    /** Understood, but not downloadable in the first release. */
    data class Unsupported(
        val reason: ManifestUnsupportedReason,
        val detail: String? = null,
        val sourceLabel: String = "stream",
    ) : ManifestResolution {
        override val displayText: String get() = "$sourceLabel: ${reason.message}"
    }

    /** The manifest could not be fetched or parsed. */
    data class Failed(
        val reason: ManifestFailureReason,
        val httpStatus: Int? = null,
        val detail: String? = null,
        val sourceLabel: String = "stream",
    ) : ManifestResolution {
        override val displayText: String
            get() = buildString {
                append(sourceLabel).append(": ").append(reason.message)
                httpStatus?.let { append(" (HTTP ").append(it).append(")") }
            }
    }
}
