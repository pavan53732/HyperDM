package com.hyperdm.media.output

import com.hyperdm.media.hls.HlsMasterPlaylist
import com.hyperdm.media.hls.HlsRendition
import com.hyperdm.media.hls.HlsVariant

/**
 * Resolves track selection before assembly (Assignment 16).
 *
 * Selection is pure and stateless: given the normalized [TrackPlan] and a [TrackRequest], it
 * returns the chosen tracks or an explicit [TrackSelectionResult.Unsupported] signal. Defaults
 * follow HLS semantics (DEFAULT/AUTOSELECT rendition, forced subtitles auto-included); unsupported
 * selections (DRM, live, encrypted, unsupported, unknown id, no renditions) never silently fall
 * back — they are reported so the UI can explain why assembly cannot proceed as requested.
 */
object TrackSelector {

    /**
     * Resolves [request] against [plan]. The video track is always required; a null [TrackRequest.audioId]
     * / [TrackRequest.subtitleId] selects the default when one exists and selects none when the
     * presentation declares no such alternatives.
     */
    fun select(plan: TrackPlan, request: TrackRequest = TrackRequest()): TrackSelectionResult {
        val video = resolveVideo(plan, request.videoId) ?: return TrackSelectionResult.Unsupported(
            TrackKind.VIDEO, "video track unavailable", "no video track with the requested id",
        )

        val audio = resolveAudio(plan, request.audioId)
        if (audio is Resolve.Unsupported) {
            return TrackSelectionResult.Unsupported(TrackKind.AUDIO, audio.reason, audio.detail)
        }
        val subtitle = resolveSubtitle(plan, request.subtitleId)
        if (subtitle is Resolve.Unsupported) {
            return TrackSelectionResult.Unsupported(TrackKind.SUBTITLE, subtitle.reason, subtitle.detail)
        }

        return TrackSelectionResult.Selected(
            video = video,
            audio = (audio as? Resolve.Ok)?.track,
            subtitle = (subtitle as? Resolve.Ok)?.track,
        )
    }

    private fun resolveVideo(plan: TrackPlan, id: String?): TrackOption? {
        if (id == null) return plan.video.takeIf { it.availability == TrackAvailability.OFFERED }
        return plan.video.takeIf { it.id == id && it.availability == TrackAvailability.OFFERED }
    }

    private fun resolveAudio(plan: TrackPlan, id: String?): Resolve {
        val requested = id?.let { requested ->
            plan.audio.firstOrNull { it.id == requested }
                ?: return Resolve.Unsupported("no audio track with the requested id")
        }
        val target = requested ?: plan.audio.firstOrNull { it.isDefault || it.autoselect }
            ?: plan.audio.firstOrNull()
        if (target == null) {
            return if (id == null) Resolve.None
            else Resolve.Unsupported("no audio renditions declared for this presentation")
        }
        return gate(target)
    }

    private fun resolveSubtitle(plan: TrackPlan, id: String?): Resolve {
        val requested = id?.let { requested ->
            plan.subtitles.firstOrNull { it.id == requested }
                ?: return Resolve.Unsupported("no subtitle track with the requested id")
        }
        val target = requested ?: plan.subtitles.firstOrNull { it.forced }
        if (target == null) {
            return if (id == null) Resolve.None
            else Resolve.Unsupported("no subtitle tracks declared for this presentation")
        }
        return gate(target)
    }

    private fun gate(track: TrackOption): Resolve = when (track.availability) {
        TrackAvailability.OFFERED -> Resolve.Ok(track)
        TrackAvailability.NOT_DECLARED -> Resolve.Unsupported("track is not offered", track.label)
        TrackAvailability.DRM -> Resolve.Unsupported("track is protected by DRM", track.label)
        TrackAvailability.LIVE -> Resolve.Unsupported("track is live or ongoing", track.label)
        TrackAvailability.ENCRYPTED -> Resolve.Unsupported("track uses an unimplemented encryption mode", track.label)
        TrackAvailability.UNSUPPORTED -> Resolve.Unsupported("track kind is unsupported", track.label)
    }

    private sealed interface Resolve {
        data class Ok(val track: TrackOption) : Resolve
        object None : Resolve
        data class Unsupported(val reason: String, val detail: String? = null) : Resolve
    }
}

/**
 * Normalizes HLS master-playlist renditions into the neutral [TrackPlan] shape. The selected
 * [HlsVariant] becomes the video track; AUDIO renditions are included when they belong to the
 * variant's declared audio group (or all of them when the variant declares none); SUBTITLES
 * renditions become subtitle options. DASH will feed the same shape from its adaptation sets.
 */
object TrackPlanMapping {

    fun fromHlsMaster(master: HlsMasterPlaylist, variant: HlsVariant): TrackPlan {
        val video = TrackOption(
            id = "video:" + variant.uri,
            kind = TrackKind.VIDEO,
            label = buildString {
                variant.resolutionHeight?.let { append("${it}p ") }
                variant.codecs?.let(::append)
            }.trim().takeIf { it.isNotEmpty() },
            uri = variant.uri,
        )

        val audioGroup = variant.audioGroup
        val audio = master.renditions
            .filter { it.type.equals("AUDIO", ignoreCase = true) }
            .filter { audioGroup == null || it.groupId == audioGroup }
            .map { it.toTrack(TrackKind.AUDIO) }

        val subtitles = master.renditions
            .filter { it.type.equals("SUBTITLES", ignoreCase = true) }
            .map { it.toTrack(TrackKind.SUBTITLE) }

        return TrackPlan(video = video, audio = audio, subtitles = subtitles)
    }

    private fun HlsRendition.toTrack(kind: TrackKind): TrackOption = TrackOption(
        id = kind.name.lowercase() + ":" + (uri ?: groupId + ":" + name),
        kind = kind,
        label = name,
        language = language,
        uri = uri,
        groupId = groupId,
        isDefault = isDefault,
        autoselect = autoselect,
        forced = forced,
    )
}
