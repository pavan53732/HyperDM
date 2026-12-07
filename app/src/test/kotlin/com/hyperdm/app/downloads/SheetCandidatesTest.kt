package com.hyperdm.app.downloads

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.sheet.SheetAvailability
import com.hyperdm.downloads.sheet.SheetSessionRequirement
import com.hyperdm.downloads.sheet.SheetSourceType
import com.hyperdm.media.Availability
import com.hyperdm.media.MediaCandidate
import com.hyperdm.media.MediaVariant
import com.hyperdm.media.SessionRequirement
import com.hyperdm.media.SourceType
import org.junit.Test

class SheetCandidatesTest {

    private fun mediaCandidate(
        confirmed: Boolean = true,
        sourceType: SourceType = SourceType.DIRECT,
        availability: Availability = Availability.AVAILABLE,
        sessionRequirement: SessionRequirement = SessionRequirement.UNKNOWN,
    ) = MediaCandidate(
        id = "c1",
        url = "https://cdn.example/videos/main.mp4?token=SECRET",
        hostLabel = "cdn.example/…",
        sourceType = sourceType,
        confirmed = confirmed,
        tabId = "t1",
        documentId = "d1",
        contentType = "video/mp4",
        contentLength = 1234L,
        durationMs = 5000L,
        displayName = "Main",
        variants = listOf(MediaVariant("https://cdn.example/1080p.mp4", "1080p", "avc1", 5_000_000)),
        tracks = emptyList(),
        sessionRequirement = sessionRequirement,
        availability = availability,
    )

    @Test
    fun `adapts candidate fields to the sheet contract`() {
        val sheet = mediaCandidate().toSheetCandidate()
        assertThat(sheet.id).isEqualTo("c1")
        assertThat(sheet.url).isEqualTo("https://cdn.example/videos/main.mp4?token=SECRET")
        assertThat(sheet.sourceType).isEqualTo(SheetSourceType.DIRECT)
        assertThat(sheet.confirmed).isTrue()
        assertThat(sheet.tabId).isEqualTo("t1")
        assertThat(sheet.documentId).isEqualTo("d1")
        assertThat(sheet.contentType).isEqualTo("video/mp4")
        assertThat(sheet.contentLength).isEqualTo(1234L)
        assertThat(sheet.durationMs).isEqualTo(5000L)
        assertThat(sheet.displayName).isEqualTo("Main")
        assertThat(sheet.variants.single().resolution).isEqualTo("1080p")
        assertThat(sheet.variants.single().bandwidth).isEqualTo(5_000_000)
        assertThat(sheet.sessionRequirement).isEqualTo(SheetSessionRequirement.UNKNOWN)
        assertThat(sheet.availability).isEqualTo(SheetAvailability.AVAILABLE)
    }

    @Test
    fun `preserves confirmation, source type and availability`() {
        val inferred = mediaCandidate(confirmed = false).toSheetCandidate()
        assertThat(inferred.confirmed).isFalse()

        val hls = mediaCandidate(sourceType = SourceType.HLS).toSheetCandidate()
        assertThat(hls.sourceType).isEqualTo(SheetSourceType.HLS)

        val drm = mediaCandidate(availability = Availability.DRM).toSheetCandidate()
        assertThat(drm.availability).isEqualTo(SheetAvailability.DRM)

        val required = mediaCandidate(sessionRequirement = SessionRequirement.REQUIRED).toSheetCandidate()
        assertThat(required.sessionRequirement).isEqualTo(SheetSessionRequirement.REQUIRED)
    }
}
