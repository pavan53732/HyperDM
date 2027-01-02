package com.hyperdm.media.dash

import java.net.URI
import java.net.URISyntaxException

/**
 * Orchestrates DASH analysis for one candidate: parse, signal unsupported features, authorize,
 * select a representation, and build the transfer plan. This class is pure — it never performs
 * network I/O. The caller fetches the MPD text through the shared `:core` HTTP client with the
 * authorized [RequestContext] and hands the text in. Unlike HLS (two-phase, because the media
 * playlist is a separate fetch), a DASH MPD carries its own segment sources, so a single
 * [analyzeMpd] pass covers parsing, unsupported signals, and authorization.
 *
 * Check order is deliberate and documented: parse errors reject first; live/multi-period/DRM
 * signals are then reported as explicit unsupported results (never silent); authorization of
 * segment references follows last. Per-representation decisions (codecs, usable segment
 * numbering) surface when the representation is selected, in [buildPlan].
 */
object DashAnalyzer {

    /**
     * Parses and authorizes an MPD. Rejects malformed content, unauthorized references, and
     * MPDs without usable representations. Returns an unsupported signal when the MPD is
     * dynamic (live), multi-period, or declares content protection.
     */
    fun analyzeMpd(text: String, uri: String?, policy: DashSourcePolicy): DashAnalysisResult {
        val mpd = DashParser.parse(text, uri)

        if (mpd.isDynamic) {
            return DashAnalysisResult.Unsupported(DashUnsupportedReason.LIVE, "MPD type is dynamic")
        }
        if (mpd.periods.size > 1) {
            return DashAnalysisResult.Unsupported(
                DashUnsupportedReason.MULTI_PERIOD,
                "MPD contains ${mpd.periods.size} periods",
            )
        }
        if (hasContentProtection(mpd)) {
            return DashAnalysisResult.Unsupported(
                DashUnsupportedReason.DRM,
                "the presentation declares ContentProtection",
            )
        }
        if (representations(mpd).isEmpty()) {
            throw DashRejectedException(DashRejectionReason.NO_REPRESENTATIONS, "no usable media representations")
        }

        uri?.let { ensureAuthorized(policy, it, "MPD") }
        for (candidate in representations(mpd)) {
            authorizeRepresentation(policy, mpd, candidate)
        }
        return DashAnalysisResult.MpdReady(mpd)
    }

    /**
     * Selects the best representation for [quality]. Video representations are preferred; when
     * the MPD has none, the remaining non-text representations (e.g. an audio-only stream)
     * form the pool.
     */
    fun selectRepresentation(mpd: DashMpd, quality: DashQualityContext): DashSelection {
        val all = representations(mpd)
        val video = all.filter { it.isVideo() }
        return DashVariantSelector.select(video.ifEmpty { all }, quality)
    }

    /** First explicitly available audio representation to pair with a separately selected video. */
    fun firstAudioSelection(mpd: DashMpd): DashSelection? = representations(mpd)
        .firstOrNull { candidate ->
            candidate.adaptationSet.contentType.equals("audio", ignoreCase = true) ||
                candidate.representation.mimeType?.startsWith("audio/", ignoreCase = true) == true
        }
        ?.let { DashSelection(it, exceededCap = false) }

    /**
     * Selects the representation at [index] in the same document order used by
     * [com.hyperdm.media.manifest.ManifestResolver] when it built the sheet's variant list, so
     * a quality chosen in the download sheet maps back to the exact same rendition.
     */
    fun selectionAt(mpd: DashMpd, index: Int): DashSelection? =
        representations(mpd).getOrNull(index)?.let { DashSelection(it, exceededCap = false) }

    /**
     * Builds the transfer plan for a selected representation. Returns an unsupported signal for
     * unsupported codecs or for a representation without usable, explicitly numbered segment
     * sources. Call only on an MPD returned as [DashAnalysisResult.MpdReady] — authorization
     * was already applied by [analyzeMpd].
     */
    fun buildPlan(mpd: DashMpd, selection: DashSelection): DashAnalysisResult {
        val representation = selection.candidate.representation

        representation.codecs?.let { codecs ->
            if (!isCodecFamilySupported(codecs)) {
                return DashAnalysisResult.Unsupported(
                    DashUnsupportedReason.UNSUPPORTED_CODECS,
                    "the selected representation declares unsupported codecs",
                )
            }
        }

        val segments = resolveSegments(mpd, selection.candidate)
            ?: return DashAnalysisResult.Unsupported(
                DashUnsupportedReason.NO_SEGMENT_INFO,
                "the selected representation has no usable segment numbering",
            )
        if (segments.isEmpty()) {
            return DashAnalysisResult.Unsupported(
                DashUnsupportedReason.NO_SEGMENT_INFO,
                "the selected representation declares no segments",
            )
        }

        val knownDurationMs = segments.sumOf { it.durationMs }
        val estimatedBytes = if (representation.bandwidth > 0L && knownDurationMs > 0L) {
            segments.sumOf { it.durationMs * representation.bandwidth / 8000L }
        } else {
            null
        }

        return DashAnalysisResult.PlanReady(
            DashTransferPlan(
                representation = representation,
                adaptationSetId = selection.candidate.adaptationSet.id,
                periodId = selection.candidate.period.id,
                mpdUri = mpd.uri ?: "",
                segments = segments,
                initSegment = resolveInit(mpd, selection.candidate),
                totalDurationMs = knownDurationMs,
                estimatedBytes = estimatedBytes,
                startNumber = startNumberOf(selection.candidate),
            ),
        )
    }

    // ------------------------------------------------------------------ selection pool

    /** All non-text representations across all periods, each in its context. */
    private fun representations(mpd: DashMpd): List<DashRepCandidate> {
        val out = mutableListOf<DashRepCandidate>()
        for (period in mpd.periods) {
            for (adaptationSet in period.adaptationSets) {
                if (isText(adaptationSet)) continue
                for (representation in adaptationSet.representations) {
                    out += DashRepCandidate(representation, adaptationSet, period)
                }
            }
        }
        return out
    }

    private fun DashRepCandidate.isVideo(): Boolean {
        val contentType = adaptationSet.contentType
        when (contentType) {
            "video" -> return true
            "audio", "text", "subtitle" -> return false
        }
        val mime = representation.mimeType ?: adaptationSet.mimeType
        if (mime != null) {
            if (mime.startsWith("video/")) return true
            if (mime.startsWith("audio/") || mime.startsWith("text/")) return false
        }
        return representation.width != null && representation.height != null
    }

    private fun isText(adaptationSet: DashAdaptationSet): Boolean {
        val contentType = adaptationSet.contentType
        val mime = adaptationSet.mimeType
        return contentType == "text" || contentType == "subtitle" ||
            (mime != null && mime.startsWith("text/"))
    }

    // ------------------------------------------------------------------ unsupported checks

    private fun hasContentProtection(mpd: DashMpd): Boolean {
        for (period in mpd.periods) {
            for (adaptationSet in period.adaptationSets) {
                if (adaptationSet.contentProtection.isNotEmpty()) return true
                for (representation in adaptationSet.representations) {
                    if (representation.contentProtection.isNotEmpty()) return true
                }
            }
        }
        return false
    }

    /** Codec families the first release can carry through to a merge/playback stage. */
    private val SUPPORTED_CODEC_FAMILIES = setOf(
        // Video
        "avc1", "avc2", "hev1", "hvc1", "av01", "vp9", "vp09", "mp4v",
        "dvhe", "dvh1", "theora",
        // Audio
        "mp4a", "opus", "vorbis", "ac-3", "eac-3", "ec-3", "mlpa",
        "flac", "alac", "dtsc", "dtse", "dtsh", "dtsl",
    )

    /**
     * True when every declared codec token belongs to a supported family. `codecs` is the
     * comma-separated codec list; an absent/empty list is treated as unknown-but-downloadable.
     */
    private fun isCodecFamilySupported(codecs: String): Boolean {
        val families = codecs.split(',').map { it.trim().substringBefore('.').lowercase() }
        return families.all { it in SUPPORTED_CODEC_FAMILIES }
    }

    // ------------------------------------------------------------------ segment resolution

    /** Upper bound on enumerated segments; malformed manifests must not exhaust memory. */
    private const val MAX_DASH_SEGMENTS = 100_000L

    /** The effective base URL for a representation's references. */
    private fun effectiveBase(mpd: DashMpd, candidate: DashRepCandidate): String? =
        candidate.representation.baseUrl
            ?: candidate.adaptationSet.baseUrl
            ?: candidate.period.baseUrl
            ?: mpd.uri

    /**
     * Resolves the ordered segment list for a representation, or null when the representation
     * has no segment source or no usable, explicitly numbered one. Segment URLs are absolute.
     * A relative reference that cannot be resolved (no MPD URI or base URL) is malformed.
     */
    private fun resolveSegments(mpd: DashMpd, candidate: DashRepCandidate): List<DashSegment>? {
        val info = candidate.representation.segmentInfo ?: return null
        val base = effectiveBase(mpd, candidate)
        return when (info) {
            is DashSegmentInfo.SegmentList -> info.segments.mapIndexed { index, ref ->
                DashSegment(
                    index = index,
                    uri = resolve(base, ref.media, "segment"),
                    startMs = 0L,
                    durationMs = 0L,
                    range = ref.range,
                )
            }

            is DashSegmentInfo.Template -> {
                if (base == null) {
                    throw DashRejectedException(DashRejectionReason.MALFORMED, "segment reference is relative but the MPD URI is unknown")
                }
                when {
                    info.timeline != null -> timelineSegments(candidate.representation, info)
                    info.durationMs != null -> durationNumberedSegments(mpd, candidate, info)
                    else -> null
                }
            }
        }
    }

    private fun durationNumberedSegments(
        mpd: DashMpd,
        candidate: DashRepCandidate,
        info: DashSegmentInfo.Template,
    ): List<DashSegment>? {
        val period = candidate.period
        val periodDurationMs = period.durationMs
            ?: mpd.mediaPresentationDurationMs?.let { it - (period.startMs ?: 0L) }
            ?: return null
        if (periodDurationMs <= 0L) return null

        val durationMs = info.durationMs?.takeIf { it > 0L } ?: return null
        val count = (periodDurationMs + durationMs - 1L) / durationMs
        if (count <= 0L || count > MAX_DASH_SEGMENTS) return null
        val base = effectiveBase(mpd, candidate) ?: return null

        return List(count.toInt()) { index ->
            val startMs = index.toLong() * durationMs
            DashSegment(
                index = index,
                uri = expandTemplate(info.mediaTemplate, candidate.representation, info.startNumber + index, startMs),
                startMs = startMs,
                durationMs = durationMs,
                range = null,
            )
        }
    }

    private fun timelineSegments(
        representation: DashRepresentation,
        info: DashSegmentInfo.Template,
    ): List<DashSegment>? {
        var nextStart = 0L
        var number = info.startNumber
        val out = mutableListOf<DashSegment>()
        for (entry in info.timeline.orEmpty()) {
            if (entry.repeatCount == -1) return null // open-ended timeline: cannot enumerate
            var start = entry.startMs ?: nextStart
            repeat(entry.repeatCount + 1) {
                out += DashSegment(
                    index = out.size,
                    uri = expandTemplate(info.mediaTemplate, representation, number, start),
                    startMs = start,
                    durationMs = entry.durationMs,
                    range = null,
                )
                number += 1L
                start += entry.durationMs
            }
            nextStart = start
        }
        return out
    }

    private fun resolveInit(mpd: DashMpd, candidate: DashRepCandidate): DashInitSegment? {
        val info = candidate.representation.segmentInfo ?: return null
        val base = effectiveBase(mpd, candidate)
        return when (info) {
            is DashSegmentInfo.SegmentList -> info.initialization?.let {
                DashInitSegment(resolve(base, it.uri, "initialization"), it.range)
            }

            is DashSegmentInfo.Template -> info.initializationTemplate?.let { template ->
                DashInitSegment(
                    resolve(base, expandTemplate(template, candidate.representation, null, null), "initialization"),
                    null,
                )
            }
        }
    }

    private fun startNumberOf(candidate: DashRepCandidate): Long {
        val info = candidate.representation.segmentInfo ?: return 1L
        return if (info is DashSegmentInfo.Template) info.startNumber else 1L
    }

    /**
     * Expands a SegmentTemplate media/initialization string. `$Number$` and `$Time$` are only
     * available in numbering/timeline contexts; using them elsewhere is malformed. `$$` is a
     * literal dollar sign.
     */
    private fun expandTemplate(template: String, representation: DashRepresentation, number: Long?, timeMs: Long?): String {
        val sb = StringBuilder()
        var i = 0
        while (i < template.length) {
            val c = template[i]
            if (c != '$') {
                sb.append(c)
                i++
                continue
            }
            if (i + 1 < template.length && template[i + 1] == '$') {
                sb.append('$')
                i += 2
                continue
            }
            val end = template.indexOf('$', i + 1)
            if (end < 0) {
                throw DashRejectedException(DashRejectionReason.MALFORMED, "unterminated template token")
            }
            val token = template.substring(i + 1, end)
            when (token) {
                "RepresentationID" -> sb.append(
                    representation.id ?: throw DashRejectedException(
                        DashRejectionReason.MALFORMED,
                        "template needs a representation id",
                    ),
                )
                "Bandwidth" -> sb.append(representation.bandwidth)
                "Number" -> sb.append(
                    number ?: throw DashRejectedException(
                        DashRejectionReason.MALFORMED,
                        "Number is used outside numbered segment context",
                    ),
                )
                "Time" -> sb.append(
                    timeMs ?: throw DashRejectedException(
                        DashRejectionReason.MALFORMED,
                        "Time is used outside a timeline context",
                    ),
                )
                else -> throw DashRejectedException(
                    DashRejectionReason.MALFORMED,
                    "unknown template token",
                )
            }
            i = end + 1
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ authorization

    private fun authorizeRepresentation(policy: DashSourcePolicy, mpd: DashMpd, candidate: DashRepCandidate) {
        val base = effectiveBase(mpd, candidate)
        val info = candidate.representation.segmentInfo ?: return
        when (info) {
            is DashSegmentInfo.SegmentList -> {
                ensureAuthorized(policy, resolve(base, info.initialization?.uri ?: return, "initialization"), "initialization")
                for (ref in info.segments) {
                    ensureAuthorized(policy, resolve(base, ref.media, "segment"), "segment")
                }
            }

            is DashSegmentInfo.Template -> {
                info.initializationTemplate?.let {
                    ensureAuthorized(policy, resolve(base, expandTemplate(it, candidate.representation, null, null), "initialization"), "initialization")
                }
                val segments = when {
                    info.timeline != null -> timelineSegments(candidate.representation, info)
                    info.durationMs != null -> durationNumberedSegments(mpd, candidate, info)
                    else -> null
                }
                segments?.forEach { ensureAuthorized(policy, it.uri, "segment") }
            }
        }
    }

    private fun ensureAuthorized(policy: DashSourcePolicy, url: String, what: String) {
        if (!policy.isAuthorized(url)) {
            throw DashRejectedException(DashRejectionReason.UNAUTHORIZED, "the $what is not authorized")
        }
    }

    private fun resolve(base: String?, ref: String, what: String): String {
        if (ref.isEmpty()) throw DashRejectedException(DashRejectionReason.MALFORMED, "$what is empty")
        if (ref.startsWith("?")) return (base ?: throw missingBase(what)).substringBefore('?') + ref
        if (ref.startsWith("#")) return (base ?: throw missingBase(what)).substringBefore('#') + ref
        val parsed = try {
            URI(ref)
        } catch (_: URISyntaxException) {
            throw DashRejectedException(DashRejectionReason.MALFORMED, "$what is not a valid URI")
        }
        if (parsed.isAbsolute) return ref
        val baseUri = try {
            URI(base ?: throw missingBase(what))
        } catch (_: URISyntaxException) {
            throw DashRejectedException(DashRejectionReason.MALFORMED, "the base URI is invalid")
        }
        return try {
            baseUri.resolve(parsed).toString()
        } catch (_: IllegalArgumentException) {
            throw DashRejectedException(DashRejectionReason.MALFORMED, "$what cannot be resolved")
        }
    }

    private fun missingBase(what: String): DashRejectedException =
        DashRejectedException(DashRejectionReason.MALFORMED, "$what is relative but the MPD URI is unknown")
}
