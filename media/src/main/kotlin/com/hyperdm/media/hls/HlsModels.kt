package com.hyperdm.media.hls

/**
 * Domain models for HLS handling (Assignment 12).
 *
 * Scope: parsing authorized static master/media playlists (RFC 8216), selecting a variant for a
 * quality context, and producing the ordered segment list a transfer consumes (Assignment 14).
 * Encryption and live presentations are represented as explicit unsupported signals — never as
 * silent failures.
 */

/** Why a presentation cannot be downloaded in the first release. */
enum class HlsUnsupportedReason {
    /** No `#EXT-X-ENDLIST` — the media playlist is live or still rolling. */
    LIVE,

    /** Standard AES-128 (`METHOD=AES-128` with default or explicit identity KEYFORMAT). */
    AES128_ENCRYPTED,

    /** `METHOD=SAMPLE-AES` encrypted segments (unimplemented). */
    SAMPLE_AES_ENCRYPTED,

    /** Non-identity `KEYFORMAT` (Widevine, PlayReady, FairPlay, ...). */
    DRM,
}

/** Why a playlist was rejected outright instead of being offered for download. */
enum class HlsRejectionReason {
    /** Not an HLS playlist (missing `#EXTM3U` or empty content). */
    NOT_HLS,

    /** Structurally invalid playlist (bad attributes, missing required tags, broken references). */
    MALFORMED,

    /** References a source the page/transfer policy does not allow (or a non-HTTP(S) scheme). */
    UNAUTHORIZED,

    /** A master playlist without usable `#EXT-X-STREAM-INF` variants. */
    NO_VARIANTS,

    /** A finite media playlist that contains no segments. */
    EMPTY_PLAYLIST,
}

/** Thrown when a playlist fails parsing or authorization. Messages never contain URLs. */
class HlsRejectedException(
    val reason: HlsRejectionReason,
    val detail: String? = null,
) : Exception("HLS rejected ($reason)${detail?.let { ": $it" } ?: ""}")

/** The outcome of analyzing a playlist or a selected variant. */
sealed interface HlsAnalysisResult {
    /** The master playlist is parsed, authorized, and ready for variant selection. */
    data class MasterReady(val master: HlsMasterPlaylist) : HlsAnalysisResult

    /** The selected media playlist resolved into a transferable segment plan. */
    data class PlanReady(val plan: HlsTransferPlan) : HlsAnalysisResult

    /** The presentation is understood but cannot be downloaded in the first release. */
    data class Unsupported(val reason: HlsUnsupportedReason, val detail: String? = null) : HlsAnalysisResult
}

/** A byte range within a resource, as declared by `#EXT-X-BYTERANGE`. */
data class HlsByteRange(
    /** Absent when the range continues from the end of the previous range. */
    val offset: Long?,
    val length: Long,
)

/** A key declaration from `#EXT-X-KEY` or `#EXT-X-SESSION-KEY`. */
data class HlsKeyInfo(
    /** Uppercase METHOD: NONE, AES-128, or SAMPLE-AES. */
    val method: String,
    /** Resolved absolute URI when the declaration carries one. */
    val uri: String?,
    val iv: String?,
    /** KEYFORMAT; null or "identity" means the default identity key format. */
    val keyFormat: String?,
    val keyFormatVersions: String?,
) {
    val isIdentityKeyFormat: Boolean
        get() = keyFormat == null || keyFormat.equals("identity", ignoreCase = true)

    val isDrm: Boolean
        get() = !isIdentityKeyFormat
}

/** A video rendition from `#EXT-X-STREAM-INF` (master playlist). */
data class HlsVariant(
    /** Resolved absolute URI of the media playlist. */
    val uri: String,
    val bandwidth: Long,
    val averageBandwidth: Long?,
    val resolutionWidth: Int?,
    val resolutionHeight: Int?,
    val codecs: String?,
    val frameRate: Double?,
    val audioGroup: String?,
    val score: Double?,
)

/** An `#EXT-X-MEDIA` rendition (audio/subtitles/...), for catalog display. */
data class HlsRendition(
    val type: String,
    val groupId: String,
    val name: String,
    val uri: String?,
    val language: String?,
    val isDefault: Boolean,
    val autoselect: Boolean,
    val forced: Boolean,
)

/** A parsed HLS master playlist (RFC 8216 §4.3.4). */
data class HlsMasterPlaylist(
    /** Absolute URI the text was fetched from, when known. */
    val uri: String?,
    val version: Int?,
    val variants: List<HlsVariant>,
    val renditions: List<HlsRendition>,
    val sessionKeys: List<HlsKeyInfo>,
    val independentSegments: Boolean,
)

/** One media segment, in playlist order. */
data class HlsSegment(
    /** Position in playlist order, 0-based. */
    val index: Int,
    /** Resolved absolute URI. */
    val uri: String,
    val durationMs: Long,
    val byteRange: HlsByteRange?,
    val discontinuity: Boolean,
    /** Key in effect for this segment, when the playlist is encrypted. */
    val key: HlsKeyInfo?,
)

/** The `#EXT-X-MAP` initialization segment (fMP4) referenced by media segments. */
data class HlsInitSegment(
    val uri: String,
    val byteRange: HlsByteRange?,
)

/** A parsed HLS media playlist (RFC 8216 §4.3.3). */
data class HlsMediaPlaylist(
    val uri: String?,
    val version: Int?,
    val targetDurationSec: Double,
    val mediaSequence: Long,
    /** EVENT, VOD, or null when absent. */
    val playlistType: String?,
    val segments: List<HlsSegment>,
    val initSegment: HlsInitSegment?,
    /** Distinct key declarations (methods other than NONE), in order of appearance. */
    val keys: List<HlsKeyInfo>,
    /** True when `#EXT-X-ENDLIST` is present (finite presentation). */
    val endList: Boolean,
) {
    /** Sum of all segment durations. */
    val durationMs: Long
        get() = segments.sumOf { it.durationMs }

    /**
     * The unsupported-encryption signal implied by this playlist, or null when unencrypted.
     * Precedence: DRM (non-identity key format) > SAMPLE-AES > AES-128.
     */
    fun encryptionSignal(): HlsUnsupportedReason? {
        keys.firstOrNull { it.isDrm }?.let { return HlsUnsupportedReason.DRM }
        keys.firstOrNull { it.method == "SAMPLE-AES" }
            ?.let { return HlsUnsupportedReason.SAMPLE_AES_ENCRYPTED }
        keys.firstOrNull { it.method == "AES-128" }
            ?.let { return HlsUnsupportedReason.AES128_ENCRYPTED }
        return null
    }
}

/**
 * What the user is aiming for when a variant is selected. All constraints are optional caps;
 * with no cap, the highest-bandwidth variant wins.
 */
data class HlsQualityContext(
    /** Upper bound for the selected variant's bandwidth, in bits per second. */
    val maxBandwidthBps: Long? = null,
    /** Upper bound for the selected variant's resolution height, in pixels. */
    val maxHeight: Int? = null,
)

/** The result of [HlsVariantSelector.select]. */
data class HlsSelection(
    val variant: HlsVariant,
    /**
     * True when no compliant variant existed and the chosen one exceeds a cap
     * ([HlsQualityContext.maxBandwidthBps] or [HlsQualityContext.maxHeight]).
     */
    val exceededCap: Boolean,
)

/**
 * The resolved transfer plan a download layer (Assignment 14) consumes: the ordered, authorized
 * segment list plus variant metadata and progress hints. The plan is derived from a single
 * selected variant's media playlist; audio/subtitle renditions are not merged in release 1.
 */
data class HlsTransferPlan(
    /** The selected variant this plan belongs to. */
    val variant: HlsVariant,
    /** Absolute URI of the media playlist the segments were parsed from. */
    val mediaUri: String,
    /** Segments in playlist order — the exact order a transfer must request them in. */
    val segments: List<HlsSegment>,
    /** Initialization segment (fMP4) that must be fetched before the first segment, if any. */
    val initSegment: HlsInitSegment?,
    /** Total media duration in milliseconds (sum of segment durations). */
    val totalDurationMs: Long,
    /**
     * Estimated transferred bytes = Σ segment duration × selected bandwidth / 8, using
     * AVERAGE-BANDWIDTH when declared, else BANDWIDTH. Null when bandwidth is unknown.
     */
    val estimatedBytes: Long?,
    /** The media playlist's `#EXT-X-MEDIA-SEQUENCE`. */
    val mediaSequence: Long,
)
