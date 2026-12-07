package com.hyperdm.media.output

import com.hyperdm.media.Availability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewEligibilityTest {

    @Test
    fun `validated mp4 output is allowed`() {
        val decision = PreviewEligibility.localPreview(
            sourceAvailability = Availability.AVAILABLE,
            exists = true,
            validated = true,
            container = ContainerKind.MP4,
        )
        assertTrue(decision is PreviewDecision.Allowed)
        val allowed = decision as PreviewDecision.Allowed
        assertEquals(ContainerKind.MP4, allowed.container)
        assertNull(allowed.note)
    }

    @Test
    fun `mpeg ts output is allowed with a pipeline note`() {
        val decision = PreviewEligibility.localPreview(
            Availability.AVAILABLE, true, true, ContainerKind.MPEG_TS,
        ) as PreviewDecision.Allowed
        assertTrue(decision.note.orEmpty().contains("Media3"))
    }

    @Test
    fun `live source is blocked with a live signal`() {
        val decision = PreviewEligibility.localPreview(Availability.LIVE, true, true, ContainerKind.MP4)
        assertTrue(decision is PreviewDecision.Blocked)
        assertEquals(PreviewErrorReason.LIVE, (decision as PreviewDecision.Blocked).reason)
    }

    @Test
    fun `drm source is blocked with a drm signal`() {
        val decision = PreviewEligibility.localPreview(Availability.DRM, true, true, ContainerKind.MP4)
        assertEquals(PreviewErrorReason.DRM, (decision as PreviewDecision.Blocked).reason)
    }

    @Test
    fun `unsupported source is blocked with a source signal`() {
        val decision = PreviewEligibility.localPreview(Availability.UNSUPPORTED, true, true, ContainerKind.MP4)
        assertEquals(PreviewErrorReason.SOURCE_UNSUPPORTED, (decision as PreviewDecision.Blocked).reason)
    }

    @Test
    fun `missing local output is blocked as not ready`() {
        val decision = PreviewEligibility.localPreview(Availability.AVAILABLE, exists = false, validated = true, container = ContainerKind.MP4)
        assertEquals(PreviewErrorReason.OUTPUT_NOT_READY, (decision as PreviewDecision.Blocked).reason)
    }

    @Test
    fun `unvalidated output is blocked`() {
        val decision = PreviewEligibility.localPreview(Availability.AVAILABLE, exists = true, validated = false, container = ContainerKind.MP4)
        assertEquals(PreviewErrorReason.VALIDATION_FAILED, (decision as PreviewDecision.Blocked).reason)
    }

    @Test
    fun `unknown container is blocked as unplayable`() {
        val decision = PreviewEligibility.localPreview(Availability.AVAILABLE, true, true, ContainerKind.UNKNOWN)
        assertEquals(PreviewErrorReason.UNSUPPORTED_CONTAINER, (decision as PreviewDecision.Blocked).reason)
    }

    @Test
    fun `null container is blocked as validation failure`() {
        val decision = PreviewEligibility.localPreview(Availability.AVAILABLE, true, true, null)
        assertEquals(PreviewErrorReason.VALIDATION_FAILED, (decision as PreviewDecision.Blocked).reason)
    }
}
