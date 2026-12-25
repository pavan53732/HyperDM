package com.hyperdm.downloads.sheet

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Captured-list filter validity and redacted-label matching (2.6.x captured list). */
class CaptureListFilterTest {

    private fun group(
        displayName: String = "Sample clip",
        contentType: String? = "video/mp4",
        durationMs: Long? = 120_000L,
        contentLength: Long? = 10L * 1024 * 1024,
    ) = VideoGroup(
        id = "g1",
        displayName = displayName,
        hostLabel = "cdn.example/…",
        isMain = true,
        sourceType = SheetSourceType.DIRECT,
        durationMs = durationMs,
        contentLength = contentLength,
        availability = SheetAvailability.AVAILABLE,
        sessionRequirement = SheetSessionRequirement.UNKNOWN,
        qualities = listOf(
            QualityOption(
                id = "q1",
                label = "1080p",
                resolution = "1080p",
                url = "https://cdn.example.invalid/asset",
                contentType = contentType,
                sourceType = SheetSourceType.DIRECT,
                sessionRequirement = SheetSessionRequirement.UNKNOWN,
                availability = SheetAvailability.AVAILABLE,
            ),
        ),
        tracks = emptyList(),
        candidateIds = listOf("c1"),
        tabId = null,
        documentId = null,
    )

    @Test
    fun `invalid regex is rejected`() {
        assertThat(CaptureListFilter(query = "([unterminated", useRegex = true).isValid).isFalse()
        assertThat(CaptureListFilter(query = "[a-z]+", useRegex = true).isValid).isTrue()
        assertThat(group().matchesCaptureFilter(CaptureListFilter(query = "([unterminated", useRegex = true))).isFalse()
    }

    @Test
    fun `duration and size bounds are enforced and inversions are rejected`() {
        val sample = group()
        assertThat(sample.matchesCaptureFilter(CaptureListFilter(minDurationSeconds = 120, maxDurationSeconds = 120))).isTrue()
        assertThat(sample.matchesCaptureFilter(CaptureListFilter(minDurationSeconds = 121))).isFalse()
        assertThat(sample.matchesCaptureFilter(CaptureListFilter(maxSizeMiB = 10.0))).isTrue()
        assertThat(sample.matchesCaptureFilter(CaptureListFilter(minSizeMiB = 11.0))).isFalse()
        assertThat(CaptureListFilter(minDurationSeconds = 100, maxDurationSeconds = 50).isValid).isFalse()
        assertThat(CaptureListFilter(minSizeMiB = 20.0, maxSizeMiB = 10.0).isValid).isFalse()
        assertThat(CaptureListFilter(minDurationSeconds = -1).isValid).isFalse()
        assertThat(CaptureListFilter(minSizeMiB = Double.NaN).isValid).isFalse()
    }

    @Test
    fun `media type filters on quality content type`() {
        assertThat(group().matchesCaptureFilter(CaptureListFilter(mediaType = CaptureMediaType.VIDEO))).isTrue()
        assertThat(group().matchesCaptureFilter(CaptureListFilter(mediaType = CaptureMediaType.AUDIO))).isFalse()
        assertThat(group(contentType = "audio/mpeg").matchesCaptureFilter(CaptureListFilter(mediaType = CaptureMediaType.AUDIO))).isTrue()
        assertThat(group(contentType = "audio/mpeg").matchesCaptureFilter(CaptureListFilter(mediaType = CaptureMediaType.VIDEO))).isFalse()
    }

    @Test
    fun `plain and regex queries match only redacted labels`() {
        val sample = group(displayName = "Nature reel")
        assertThat(sample.matchesCaptureFilter(CaptureListFilter(query = "nature"))).isTrue()
        assertThat(sample.matchesCaptureFilter(CaptureListFilter(query = "cdn.example.invalid"))).isFalse()
        assertThat(sample.matchesCaptureFilter(CaptureListFilter(query = "(?i)REEL", useRegex = true))).isTrue()
    }
}
