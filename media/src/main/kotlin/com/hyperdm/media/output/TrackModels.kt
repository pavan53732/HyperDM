package com.hyperdm.media.output

/**
 * Track selection models (Assignment 16).
 *
 * Tracks are normalized from transfer-plan metadata (HLS master renditions today, DASH
 * adaptation sets later) into a neutral [TrackPlan] shape. Selection resolves the user's
 * requested video/audio/subtitle tracks; anything that cannot be selected — no renditions,
 * unknown id, or a track whose stream is DRM/live/encrypted/unsupported — is surfaced as an
 * explicit [TrackSelectionResult.Unsupported] signal, never silently dropped.
 */

/** The role of a track in the assembled output. */
enum class TrackKind { VIDEO, AUDIO, SUBTITLE }

/**
 * Availability of a track for selection/assembly. [OFFERED] is the normal selectable state;
 * the remaining values are explicit signals used to refuse a selection with a clear reason.
 */
enum class TrackAvailability {
    OFFERED,
    NOT_DECLARED,
    DRM,
    LIVE,
    ENCRYPTED,
    UNSUPPORTED,
}

/** One selectable track, normalized from manifest metadata (HLS rendition / DASH adaptation set). */
data class TrackOption(
    val id: String,
    val kind: TrackKind,
    val label: String? = null,
    val language: String? = null,
    /** The track's media playlist/segment list URI; null for unselectable tracks. */
    val uri: String? = null,
    val groupId: String? = null,
    val isDefault: Boolean = false,
    val autoselect: Boolean = false,
    val forced: Boolean = false,
    val availability: TrackAvailability = TrackAvailability.OFFERED,
)

/** The normalized track choices available for one selected variant, before user selection. */
data class TrackPlan(
    val video: TrackOption,
    val audio: List<TrackOption> = emptyList(),
    val subtitles: List<TrackOption> = emptyList(),
)

/**
 * The selection a user (or the default flow) asks for. A null id means "use the default": the
 * default audio is the rendition marked DEFAULT/AUTOSELECT (else the first declared), and a
 * forced subtitle is auto-included. A null id never fails just because no alternative exists.
 */
data class TrackRequest(
    val videoId: String? = null,
    val audioId: String? = null,
    val subtitleId: String? = null,
)

/** The outcome of [TrackSelector.select]. */
sealed interface TrackSelectionResult {
    data class Selected(
        val video: TrackOption,
        val audio: TrackOption? = null,
        val subtitle: TrackOption? = null,
    ) : TrackSelectionResult

    /** The requested track cannot be selected; [reason] is a user-facing clear signal. */
    data class Unsupported(
        val kind: TrackKind,
        val reason: String,
        val detail: String? = null,
    ) : TrackSelectionResult
}
