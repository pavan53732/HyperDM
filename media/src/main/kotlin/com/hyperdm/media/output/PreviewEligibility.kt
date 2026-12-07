package com.hyperdm.media.output

import com.hyperdm.media.Availability

/**
 * Decides whether a local output may be previewed and why not (Assignment 16).
 *
 * Source-level signals (DRM/live/unsupported) are reported before any local state is consulted:
 * such sources never produce a local output, and the UI should explain preview as unavailable
 * with the exact reason. Otherwise the decision rests on the local output existing and passing
 * validation with a recognized container.
 */
sealed interface PreviewDecision {
    data class Allowed(
        val container: ContainerKind,
        val note: String? = null,
    ) : PreviewDecision

    data class Blocked(
        val reason: PreviewErrorReason,
        val detail: String? = null,
    ) : PreviewDecision
}

object PreviewEligibility {

    /**
     * Decides local-preview eligibility. [sourceAvailability] is the catalog's availability for
     * the candidate the output was transferred from; [container] is the validated output's
     * container; [validated] reports whether output validation passed.
     */
    fun localPreview(
        sourceAvailability: Availability,
        exists: Boolean,
        validated: Boolean,
        container: ContainerKind?,
    ): PreviewDecision {
        when (sourceAvailability) {
            Availability.LIVE -> return PreviewDecision.Blocked(
                PreviewErrorReason.LIVE,
                "live or ongoing streams cannot be previewed from local output",
            )
            Availability.DRM -> return PreviewDecision.Blocked(
                PreviewErrorReason.DRM,
                "DRM-protected media cannot be previewed",
            )
            Availability.UNSUPPORTED -> return PreviewDecision.Blocked(
                PreviewErrorReason.SOURCE_UNSUPPORTED,
                "source is unsupported for output",
            )
            Availability.AVAILABLE -> {}
        }

        if (!exists) {
            return PreviewDecision.Blocked(PreviewErrorReason.OUTPUT_NOT_READY, "no local output file yet")
        }
        if (!validated) {
            return PreviewDecision.Blocked(PreviewErrorReason.VALIDATION_FAILED, "output has not passed validation")
        }
        val kind = container ?: return PreviewDecision.Blocked(
            PreviewErrorReason.VALIDATION_FAILED,
            "output container is unknown",
        )
        if (kind == ContainerKind.UNKNOWN) {
            return PreviewDecision.Blocked(
                PreviewErrorReason.UNSUPPORTED_CONTAINER,
                "container was not recognized",
            )
        }
        return PreviewDecision.Allowed(
            container = kind,
            note = if (kind == ContainerKind.MPEG_TS) {
                "MPEG-TS plays through the Media3 pipeline, not the platform player"
            } else {
                null
            },
        )
    }
}
