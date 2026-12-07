package com.hyperdm.media.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceGroupingTest {

    private fun candidate(key: String, origin: SourceOrigin): DiscoveryCandidate = DiscoveryCandidate(
        key = key,
        url = key,
        primaryOrigin = origin,
        origins = setOf(origin),
        sources = emptySet(),
        confidence = Confidence.POSSIBLE,
    )

    @Test
    fun `groups by primary origin in stable order`() {
        val list = listOf(
            candidate("https://cdn.example/a.mp4", SourceOrigin.NETWORK),
            candidate("https://cdn.example/b.mp4", SourceOrigin.MARKUP),
            candidate("https://files.example.com/c.mp4", SourceOrigin.USER_SHARED),
            candidate("https://cdn.example/d.mp4", SourceOrigin.MARKUP),
        )
        val grouped = SourceGrouping.grouped(list)

        assertEquals(
            listOf(SourceOrigin.MARKUP, SourceOrigin.NETWORK, SourceOrigin.USER_SHARED),
            grouped.keys.toList(),
        )
        assertEquals(
            listOf("https://cdn.example/b.mp4", "https://cdn.example/d.mp4"),
            grouped.getValue(SourceOrigin.MARKUP).map { it.key },
        )
        assertEquals(
            listOf("https://cdn.example/a.mp4"),
            grouped.getValue(SourceOrigin.NETWORK).map { it.key },
        )
        assertEquals(
            listOf("https://files.example.com/c.mp4"),
            grouped.getValue(SourceOrigin.USER_SHARED).map { it.key },
        )
    }

    @Test
    fun `corroborating sources do not move a candidate between groups`() {
        val markupKey = candidate("https://cdn.example/a.mp4", SourceOrigin.MARKUP)
            .copy(origins = setOf(SourceOrigin.MARKUP, SourceOrigin.NETWORK))
        val grouped = SourceGrouping.grouped(listOf(markupKey))
        assertEquals(listOf("https://cdn.example/a.mp4"), grouped.getValue(SourceOrigin.MARKUP).map { it.key })
        assertTrue(grouped.getValue(SourceOrigin.NETWORK).isEmpty())
    }

    @Test
    fun `ordinalInGroup is 1-based and stable`() {
        val list = listOf(
            candidate("https://cdn.example/a.mp4", SourceOrigin.MARKUP),
            candidate("https://cdn.example/b.mp4", SourceOrigin.MARKUP),
            candidate("https://files.example.com/c.mp4", SourceOrigin.USER_SHARED),
        )
        assertEquals(1, SourceGrouping.ordinalInGroup(list[0], list))
        assertEquals(2, SourceGrouping.ordinalInGroup(list[1], list))
        assertEquals(1, SourceGrouping.ordinalInGroup(list[2], list))
    }

    @Test
    fun `ordinalInGroup never depends on url content`() {
        val a = candidate("https://user:secret@cdn.example.com:8080/v.mp4?token=abc", SourceOrigin.MARKUP)
        val b = candidate("https://cdn.example.com/other.mp4", SourceOrigin.MARKUP)
        val list = listOf(a, b)
        assertEquals(2, SourceGrouping.ordinalInGroup(b, list))
        assertNotEquals(1, SourceGrouping.ordinalInGroup(b, list))
    }

    @Test
    fun `counts report per-origin totals`() {
        val list = listOf(
            candidate("https://cdn.example/a.mp4", SourceOrigin.MARKUP),
            candidate("https://cdn.example/b.mp4", SourceOrigin.MARKUP),
            candidate("https://files.example.com/c.mp4", SourceOrigin.USER_SHARED),
        )
        val counts = SourceGrouping.counts(list)
        assertEquals(2, counts[SourceOrigin.MARKUP])
        assertEquals(0, counts[SourceOrigin.NETWORK])
        assertEquals(1, counts[SourceOrigin.USER_SHARED])
    }

    @Test
    fun `grouping never embeds raw urls in redacted labels`() {
        val list = listOf(candidate("https://cdn.example/a.mp4", SourceOrigin.MARKUP))
        val grouped = SourceGrouping.grouped(list)
        val labels = grouped.values.flatten().map { c ->
            RedactedLabel.label(c.key, SourceGrouping.ordinalInGroup(c, list))
        }
        assertFalse(labels.any { it.contains("https://") })
        assertFalse(labels.any { it.contains("token") })
        assertFalse(labels.any { it.contains("/") })
        assertEquals(listOf("cdn.example · 1"), labels)
    }
}
