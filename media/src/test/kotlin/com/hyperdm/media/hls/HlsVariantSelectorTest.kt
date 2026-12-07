package com.hyperdm.media.hls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsVariantSelectorTest {

    private fun variant(bandwidth: Long, height: Int? = null, order: Int): HlsVariant =
        HlsVariant(
            uri = "https://cdn.example.com/hls/v$order.m3u8",
            bandwidth = bandwidth,
            averageBandwidth = null,
            resolutionWidth = height?.let { it * 16 / 9 },
            resolutionHeight = height,
            codecs = null,
            frameRate = null,
            audioGroup = null,
            score = null,
        )

    private val variants = listOf(
        variant(800_000L, 360, 0),
        variant(1_500_000L, 720, 1),
        variant(3_200_000L, 1080, 2),
        variant(5_000_000L, 2160, 3),
    )

    @Test
    fun `picks the highest bandwidth by default`() {
        val selection = HlsVariantSelector.select(variants, HlsQualityContext())
        assertEquals(5_000_000L, selection.variant.bandwidth)
        assertFalse(selection.exceededCap)
    }

    @Test
    fun `respects a bandwidth cap and picks the highest compliant variant`() {
        val selection = HlsVariantSelector.select(
            variants,
            HlsQualityContext(maxBandwidthBps = 2_000_000L),
        )
        assertEquals(1_500_000L, selection.variant.bandwidth)
        assertFalse(selection.exceededCap)
    }

    @Test
    fun `respects a resolution cap`() {
        val selection = HlsVariantSelector.select(variants, HlsQualityContext(maxHeight = 720))
        assertEquals(720, selection.variant.resolutionHeight)
        assertFalse(selection.exceededCap)
    }

    @Test
    fun `when a cap is not exact the highest compliant variant wins`() {
        val selection = HlsVariantSelector.select(variants, HlsQualityContext(maxHeight = 1080))
        assertEquals(1080, selection.variant.resolutionHeight)
        assertEquals(3_200_000L, selection.variant.bandwidth)
    }

    @Test
    fun `falls back to the smallest variant when all exceed the resolution cap`() {
        val only4k = listOf(variant(5_000_000L, 2160, 0))
        val selection = HlsVariantSelector.select(only4k, HlsQualityContext(maxHeight = 720))
        assertEquals(2160, selection.variant.resolutionHeight)
        assertTrue(selection.exceededCap)
    }

    @Test
    fun `falls back to the lowest bandwidth when all exceed the budget`() {
        val selection = HlsVariantSelector.select(
            variants,
            HlsQualityContext(maxBandwidthBps = 500_000L),
        )
        assertEquals(800_000L, selection.variant.bandwidth)
        assertTrue(selection.exceededCap)
    }

    @Test
    fun `tie-breaks by resolution then playlist order`() {
        val tied = listOf(
            variant(1_500_000L, 720, 0),
            variant(1_500_000L, 1080, 1),
            variant(1_500_000L, 1080, 2),
        )
        val selection = HlsVariantSelector.select(tied, HlsQualityContext())
        assertEquals(1080, selection.variant.resolutionHeight)
        assertEquals("https://cdn.example.com/hls/v1.m3u8", selection.variant.uri)
    }

    @Test
    fun `variants without resolution stay eligible under a height cap`() {
        val mixed = listOf(
            variant(3_200_000L, 1080, 0),
            variant(1_500_000L, height = null, order = 1),
        )
        val selection = HlsVariantSelector.select(mixed, HlsQualityContext(maxHeight = 720))
        assertEquals(1_500_000L, selection.variant.bandwidth)
        assertFalse(selection.exceededCap)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects an empty variant list`() {
        HlsVariantSelector.select(emptyList(), HlsQualityContext())
    }
}
