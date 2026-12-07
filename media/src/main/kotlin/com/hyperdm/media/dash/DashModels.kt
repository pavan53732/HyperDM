package com.hyperdm.media.dash

/**
 * Domain models for DASH handling (Assignment 13).
 *
 * Scope: parsing a static (VOD) MPD, selecting a representation for a quality context, and
 * producing the ordered, authorized segment plan a transfer consumes (Assignment 14).
 * Live (dynamic) MPDs, multi-period presentations, content protection, unsupported codecs,
 * and missing/unusable segment numbering are represented as explicit typed signals — never as
 * silent failures.
 */

/** Why a presentation cannot be downloaded in the first release. */
enum class DashUnsupportedReason {
    /** The MPD declares `type="dynamic"` (live presentation). */
    LIVE,

    /** The MPD contains more than one period (unsupported complexity). */
    MULTI_PERIOD,

    /** A `ContentProtection` element declares encryption/DRM. */
    DRM,

    /** The selected representation declares codec families outside the supported set. */
    UNSUPPORTED_CODECS,

    /** The selected representation has no usable, explicitly numbered segment source. */
    NO_SEGMENT_INFO,
}

/** Why an MPD was rejected outright instead of being offered for download. */
enum class DashRejectionReason {
    /** Not a DASH MPD (not XML, or the root element is not `MPD`). */
    NOT_MPD,

    /** Structurally invalid MPD (bad attributes, missing required fields, broken references). */
    MALFORMED,

    /** References a source the page/transfer policy does not allow (or a non-HTTP(S) scheme). */
    UNAUTHORIZED,

    /** The MPD contains no `Period` elements. */
    EMPTY_MPD,

    /** The MPD contains no usable media representations. */
    NO_REPRESENTATIONS,
}

/** Thrown when an MPD fails parsing or authorization. Messages never contain URLs. */
class DashRejectedException(
    val reason: DashRejectionReason,
    val detail: String? = null,
) : Exception("DASH rejected ($reason)${detail?.let { ": $it" } ?: ""}")

/** The outcome of analyzing an MPD or building a plan. */
sealed interface DashAnalysisResult {
    /** The MPD is parsed, authorized, and ready for representation selection. */
    data class MpdReady(val mpd: DashMpd) : DashAnalysisResult

    /** The selected representation resolved into a transferable segment plan. */
    data class PlanReady(val plan: DashTransferPlan) : DashAnalysisResult

    /** The presentation is understood but cannot be downloaded in the first release. */
    data class Unsupported(val reason: DashUnsupportedReason, val detail: String? = null) : DashAnalysisResult
}

/** A byte range within a resource, from a DASH `START-END` range attribute. */
data class DashByteRange(
    val start: Long,
    val length: Long,
)

/** An initialization segment (fMP4) fetched before the first media segment, if any. */
data class DashInitSegment(
    val uri: String,
    val range: DashByteRange?,
)

/** One media segment in plan order. */
data class DashSegment(
    /** Position in plan order, 0-based. */
    val index: Int,
    /** Resolved absolute URI. */
    val uri: String,
    /** Presentation start time in milliseconds (relative to the period start). */
    val startMs: Long,
    /** Segment duration in milliseconds; 0 when the MPD does not declare one. */
    val durationMs: Long,
    val range: DashByteRange?,
)

/** A `SegmentURL` child of `SegmentList`. */
data class DashSegmentRef(
    /** Raw media reference (resolved against the effective base URL later). */
    val media: String,
    val range: DashByteRange?,
)

/** One `S` element of a `SegmentTimeline`. */
data class DashTimelineEntry(
    /** Start time in ms; null when the entry continues the previous one. */
    val startMs: Long?,
    val durationMs: Long,
    /** Repeat count `r` (>= 0); -1 means open-ended, which is unsupported. */
    val repeatCount: Int,
)

/** The segment source of a representation (syntactic; URLs resolve in the analyzer). */
sealed interface DashSegmentInfo {
    /** `SegmentList` with explicit `SegmentURL` references. */
    data class SegmentList(
        val initialization: DashInitSegment?,
        val segments: List<DashSegmentRef>,
    ) : DashSegmentInfo

    /**
     * `SegmentTemplate` with either an explicit `duration` attribute (numbering by period
     * duration) or a `SegmentTimeline` child. Both give explicit segment numbering; a
     * template with neither is unusable (NO_SEGMENT_INFO).
     */
    data class Template(
        val initializationTemplate: String?,
        val mediaTemplate: String,
        val startNumber: Long,
        /** Explicit per-segment duration in ms; when null, only the timeline can number. */
        val durationMs: Long?,
        val timeline: List<DashTimelineEntry>?,
        val presentationTimeOffsetMs: Long,
    ) : DashSegmentInfo
}

/** A video/audio rendition; `bandwidth` is required by the DASH spec. */
data class DashRepresentation(
    val id: String?,
    val bandwidth: Long,
    val width: Int?,
    val height: Int?,
    val frameRate: Double?,
    /** Effective codecs (own attribute, else the adaptation set's). */
    val codecs: String?,
    /** Effective mime type (own attribute, else the adaptation set's). */
    val mimeType: String?,
    /** Effective absolute base URL for segment references, when known. */
    val baseUrl: String?,
    /** Effective segment source (own, else the adaptation set's, else the period's). */
    val segmentInfo: DashSegmentInfo?,
    /** `schemeIdUri` values of effective `ContentProtection` declarations (diagnostics only). */
    val contentProtection: List<String>,
)

/** A group of representations sharing content type and codecs. */
data class DashAdaptationSet(
    val id: String?,
    val contentType: String?,
    val mimeType: String?,
    val codecs: String?,
    val lang: String?,
    /** Effective absolute base URL for this set's references, when known. */
    val baseUrl: String?,
    /** `schemeIdUri` values of declared `ContentProtection` elements (diagnostics only). */
    val contentProtection: List<String>,
    /** This set's segment source (own, or the period's template). */
    val segmentInfo: DashSegmentInfo?,
    val representations: List<DashRepresentation>,
)

/** A `Period` of a recorded presentation. */
data class DashPeriod(
    val id: String?,
    val startMs: Long?,
    val durationMs: Long?,
    /** Effective absolute base URL for this period's references, when known. */
    val baseUrl: String?,
    val adaptationSets: List<DashAdaptationSet>,
)

/** A parsed DASH MPD. */
data class DashMpd(
    /** Absolute URI the text was fetched from, when known. */
    val uri: String?,
    /** Raw `type` attribute: "static", "dynamic", or null (defaults to static). */
    val type: String?,
    val mediaPresentationDurationMs: Long?,
    val minBufferTimeMs: Long?,
    val periods: List<DashPeriod>,
) {
    val isDynamic: Boolean
        get() = type?.equals("dynamic", ignoreCase = true) == true
}

/** What the user is aiming for when a representation is selected. Caps are upper bounds. */
data class DashQualityContext(
    val maxBandwidthBps: Long? = null,
    val maxHeight: Int? = null,
)

/** A representation in its adaptation-set/period context. */
data class DashRepCandidate(
    val representation: DashRepresentation,
    val adaptationSet: DashAdaptationSet,
    val period: DashPeriod,
)

/** The result of [DashVariantSelector.select]. */
data class DashSelection(
    val candidate: DashRepCandidate,
    /**
     * True when no compliant representation existed and the chosen one exceeds a cap
     * ([DashQualityContext.maxBandwidthBps] or [DashQualityContext.maxHeight]).
     */
    val exceededCap: Boolean,
)

/**
 * The resolved transfer plan a download layer (Assignment 14) consumes: the ordered, authorized
 * segment list plus representation metadata and progress hints. The plan is derived from a
 * single selected representation; audio/subtitle tracks are not merged in release 1.
 */
data class DashTransferPlan(
    /** The selected representation this plan belongs to. */
    val representation: DashRepresentation,
    val adaptationSetId: String?,
    val periodId: String?,
    /** Absolute URI of the MPD the segments were parsed from, when known. */
    val mpdUri: String,
    /** Segments in plan order — the exact order a transfer must request them in. */
    val segments: List<DashSegment>,
    /** Initialization segment that must be fetched before the first segment, if any. */
    val initSegment: DashInitSegment?,
    /** Total known media duration in milliseconds (sum of known segment durations). */
    val totalDurationMs: Long,
    /**
     * Estimated transferred bytes = Σ segment duration × selected bandwidth / 8, when segment
     * durations are known. Null when durations (SegmentList) or bandwidth make it unknowable.
     */
    val estimatedBytes: Long?,
    /** The segment template's `startNumber` (1 for lists). */
    val startNumber: Long,
)
