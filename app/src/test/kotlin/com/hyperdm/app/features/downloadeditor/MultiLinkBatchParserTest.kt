package com.hyperdm.app.features.downloadeditor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiLinkBatchParserTest {
    @Test
    fun `parses plain and pasted links without duplicates or unsafe schemes`() {
        val input = """
            https://example.com/a.mp4
            not a link

            https://example.com/a.mp4
            javascript:alert(1)
            http://example.com:8080/b.zip?x=1&y=2
        """.trimIndent()

        val batch = MultiLinkBatchParser.parse(input)

        assertEquals(
            listOf("https://example.com/a.mp4", "http://example.com:8080/b.zip?x=1&y=2"),
            batch.links,
        )
        assertEquals(2, batch.rejectedCount)
        assertFalse(batch.truncated)
    }

    @Test
    fun `expands padded numeric ranges and caps work without emitting partial ranges`() {
        val parser = MultiLinkBatchParser(maxLinks = 3)

        assertEquals(
            listOf("https://example.com/008.jpg", "https://example.com/009.jpg", "https://example.com/010.jpg"),
            parser.parse("https://example.com/[008-010].jpg").links,
        )

        val batch = parser.parse("https://example.com/[1-9].jpg")
        assertEquals(listOf("https://example.com/1.jpg", "https://example.com/2.jpg", "https://example.com/3.jpg"), batch.links)
        assertTrue(batch.truncated)
    }
}
