package com.hyperdm.app.downloads

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.sheet.SheetAvailability
import com.hyperdm.downloads.sheet.SheetCandidate
import com.hyperdm.downloads.sheet.SheetSourceType
import org.junit.Test

class MediaPreviewPolicyTest {

    private fun candidate(
        confirmed: Boolean = true,
        availability: SheetAvailability = SheetAvailability.AVAILABLE,
    ) = SheetCandidate(
        id = "c1",
        url = "https://cdn.example/videos/main.mp4?token=SECRET",
        sourceType = SheetSourceType.DIRECT,
        confirmed = confirmed,
        tabId = "t1",
        documentId = "d1",
        contentType = "video/mp4",
        contentLength = 1234L,
        durationMs = 5000L,
        displayName = "Main",
        availability = availability,
    )

    @Test
    fun `allows a confirmed available reusable candidate`() {
        assertThat(previewAllowed(candidate(), reusable = true)).isTrue()
    }

    @Test
    fun `rejects an unconfirmed candidate even when reusable`() {
        assertThat(previewAllowed(candidate(confirmed = false), reusable = true)).isFalse()
    }

    @Test
    fun `rejects a candidate whose reuse is unknown`() {
        assertThat(previewAllowed(candidate(), reusable = false)).isFalse()
    }

    @Test
    fun `rejects live drm and unsupported candidates`() {
        val unavailable = listOf(
            SheetAvailability.LIVE,
            SheetAvailability.DRM,
            SheetAvailability.UNSUPPORTED,
        )
        for (availability in unavailable) {
            assertThat(previewAllowed(candidate(availability = availability), reusable = true))
                .isFalse()
        }
    }

    @Test
    fun `raw policy requires confirmed available and reusable together`() {
        assertThat(previewAllowed(confirmed = true, available = true, reusable = true)).isTrue()
        assertThat(previewAllowed(confirmed = false, available = true, reusable = true)).isFalse()
        assertThat(previewAllowed(confirmed = true, available = false, reusable = true)).isFalse()
        assertThat(previewAllowed(confirmed = true, available = true, reusable = false)).isFalse()
    }
}
