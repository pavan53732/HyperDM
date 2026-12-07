package com.hyperdm.media.hls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HlsAnalyzerTest {

    private val baseUrl = "https://cdn.example.com/hls/"
    private val masterUrl = HlsTestFixtures.MASTER_URL
    private val policy = HlsSourcePolicy.sameOriginAs(masterUrl)

    private fun masterReady(): HlsAnalysisResult.MasterReady {
        val result = HlsAnalyzer.analyzeMaster(HlsTestFixtures.MASTER, masterUrl, policy)
        assertTrue("expected MasterReady, got $result", result is HlsAnalysisResult.MasterReady)
        return result as HlsAnalysisResult.MasterReady
    }

    @Test
    fun `full flow builds a plan for the selected variant`() {
        val result = masterReady()
        val selection = HlsAnalyzer.selectVariant(
            result.master.variants,
            HlsQualityContext(maxHeight = 1080),
        )
        assertEquals(3_200_000L, selection.variant.bandwidth)

        val mediaUrl = selection.variant.uri
        val planResult = HlsAnalyzer.analyzeMedia(
            HlsTestFixtures.MEDIA_VOD,
            mediaUrl,
            policy,
            selection.variant,
        )
        assertTrue("expected PlanReady, got $planResult", planResult is HlsAnalysisResult.PlanReady)
        val plan = (planResult as HlsAnalysisResult.PlanReady).plan

        assertEquals(3, plan.segments.size)
        assertEquals(mediaUrl, plan.mediaUri)
        assertEquals(0L, plan.mediaSequence)
        assertEquals(24_024L, plan.totalDurationMs)
        assertEquals(selection.variant, plan.variant)
        assertNull(plan.initSegment)

        // Segments stay in playlist order with stable indices and absolute URIs.
        assertEquals(listOf(0, 1, 2), plan.segments.map { it.index })
        assertEquals("https://cdn.example.com/hls/seg-0.ts", plan.segments[0].uri)
        assertEquals("https://cdn.example.com/hls/seg-2.ts", plan.segments[2].uri)
    }

    @Test
    fun `plan carries progress hints from bandwidth`() {
        val master = masterReady().master
        val selection = HlsAnalyzer.selectVariant(master.variants, HlsQualityContext())
        val planResult = HlsAnalyzer.analyzeMedia(
            HlsTestFixtures.MEDIA_VOD,
            selection.variant.uri,
            policy,
            selection.variant,
        )
        val plan = (planResult as HlsAnalysisResult.PlanReady).plan

        // Variant 1080p: bandwidth 3_200_000; avg absent -> BANDWIDTH used.
        // 9.009s + 9.009s + 6.006s at 3.2 Mbps.
        val expected = (9009L * 3_200_000L / 8000L) * 2 + (6006L * 3_200_000L / 8000L)
        assertEquals(expected, plan.estimatedBytes)
        assertEquals(3, plan.segments.size)
    }

    @Test
    fun `plan prefers AVERAGE-BANDWIDTH for the estimate`() {
        val master = masterReady().master
        val selection = HlsAnalyzer.selectVariant(master.variants, HlsQualityContext(maxHeight = 720))
        assertEquals(1_500_000L, selection.variant.bandwidth)
        assertEquals(1_250_000L, selection.variant.averageBandwidth)

        val planResult = HlsAnalyzer.analyzeMedia(
            HlsTestFixtures.MEDIA_VOD,
            selection.variant.uri,
            policy,
            selection.variant,
        )
        val plan = (planResult as HlsAnalysisResult.PlanReady).plan
        val expected = (9009L * 1_250_000L / 8000L) * 2 + (6006L * 1_250_000L / 8000L)
        assertEquals(expected, plan.estimatedBytes)
    }

    @Test
    fun `plan includes the init segment when MAP is present`() {
        val selection = HlsAnalyzer.selectVariant(
            listOf(
                HlsVariant(
                    uri = baseUrl + "fmp4.m3u8",
                    bandwidth = 1_500_000L,
                    averageBandwidth = null,
                    resolutionWidth = null,
                    resolutionHeight = null,
                    codecs = null,
                    frameRate = null,
                    audioGroup = null,
                    score = null,
                ),
            ),
            HlsQualityContext(),
        )
        val planResult = HlsAnalyzer.analyzeMedia(
            HlsTestFixtures.MEDIA_BYTERANGE,
            selection.variant.uri,
            policy,
            selection.variant,
        )
        val plan = (planResult as HlsAnalysisResult.PlanReady).plan
        assertEquals("https://cdn.example.com/hls/init.mp4", plan.initSegment!!.uri)
        assertEquals(2, plan.segments.size)
    }

    @Test
    fun `live media reports an explicit unsupported signal`() {
        val result = HlsAnalyzer.analyzeMedia(
            HlsTestFixtures.MEDIA_LIVE,
            baseUrl + "live.m3u8",
            policy,
        )
        assertTrue(result is HlsAnalysisResult.Unsupported)
        assertEquals(
            HlsUnsupportedReason.LIVE,
            (result as HlsAnalysisResult.Unsupported).reason,
        )
    }

    @Test
    fun `AES-128 media reports an explicit unsupported signal`() {
        val result = HlsAnalyzer.analyzeMedia(
            HlsTestFixtures.MEDIA_AES128,
            baseUrl + "aes.m3u8",
            policy,
        )
        assertTrue(result is HlsAnalysisResult.Unsupported)
        assertEquals(
            HlsUnsupportedReason.AES128_ENCRYPTED,
            (result as HlsAnalysisResult.Unsupported).reason,
        )
    }

    @Test
    fun `DRM media reports an explicit unsupported signal`() {
        val result = HlsAnalyzer.analyzeMedia(
            HlsTestFixtures.MEDIA_DRM,
            baseUrl + "drm.m3u8",
            policy,
        )
        assertTrue(result is HlsAnalysisResult.Unsupported)
        assertEquals(
            HlsUnsupportedReason.DRM,
            (result as HlsAnalysisResult.Unsupported).reason,
        )
    }

    @Test
    fun `master session keys surface unsupported before variants are read`() {
        val result = HlsAnalyzer.analyzeMaster(
            HlsTestFixtures.MASTER_SESSION_KEY_DRM,
            masterUrl,
            policy,
        )
        assertTrue(result is HlsAnalysisResult.Unsupported)
        assertEquals(
            HlsUnsupportedReason.DRM,
            (result as HlsAnalysisResult.Unsupported).reason,
        )
    }

    @Test
    fun `encryption is reported before segment authorization`() {
        // The key URI points off-origin but the playlist is encrypted: the unsupported signal
        // wins, and no unauthorized-detail is exposed.
        val encryptedForeignKey = """
            #EXTM3U
            #EXT-X-TARGETDURATION:10
            #EXT-X-KEY:METHOD=AES-128,URI="https://keys.example.net/key.bin"
            #EXTINF:10.000,
            seg.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val result = HlsAnalyzer.analyzeMedia(
            encryptedForeignKey,
            baseUrl + "enc.m3u8",
            policy,
        )
        assertTrue(result is HlsAnalysisResult.Unsupported)
        assertEquals(
            HlsUnsupportedReason.AES128_ENCRYPTED,
            (result as HlsAnalysisResult.Unsupported).reason,
        )
    }

    @Test
    fun `master without variants is rejected`() {
        val noVariants = "#EXTM3U\n#EXT-X-VERSION:6\n"
        try {
            HlsAnalyzer.analyzeMaster(noVariants, masterUrl, policy)
            fail("Expected NO_VARIANTS")
        } catch (e: HlsRejectedException) {
            assertEquals(HlsRejectionReason.NO_VARIANTS, e.reason)
        }
    }

    @Test
    fun `finite playlist without segments is rejected`() {
        val emptyVod = """
            #EXTM3U
            #EXT-X-TARGETDURATION:10
            #EXT-X-ENDLIST
        """.trimIndent()
        try {
            HlsAnalyzer.analyzeMedia(emptyVod, baseUrl + "empty.m3u8", policy)
            fail("Expected EMPTY_PLAYLIST")
        } catch (e: HlsRejectedException) {
            assertEquals(HlsRejectionReason.EMPTY_PLAYLIST, e.reason)
        }
    }
}
