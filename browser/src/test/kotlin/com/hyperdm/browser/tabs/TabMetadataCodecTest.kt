package com.hyperdm.browser.tabs

import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.session.TabMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabMetadataCodecTest {

    @Test
    fun `round trips separators unicode and query strings`() {
        val tabs = listOf(
            TabMetadata(
                tabId = "tab-1",
                documentId = "doc-1",
                url = "https://example.com/search?q=a+b%20c&x=1|2",
                title = "Title with | pipe, tab\there, newline\nhere, 日本語, 🚀",
                privacyMode = PrivacyMode.NORMAL,
                lastActivityAtEpochMs = 1_234_567_890_123L,
            ),
            TabMetadata(
                tabId = "tab-2",
                documentId = "doc-2",
                url = "https://example.com/a%2Fb?next=https%3A%2F%2Fx.example%2F%3Fa%3D1%26b%3D2",
                title = "carriage\rreturn + plus",
                privacyMode = PrivacyMode.NORMAL,
                lastActivityAtEpochMs = 42L,
            ),
        )

        assertEquals(tabs, TabMetadataCodec.decode(TabMetadataCodec.encode(tabs)))
    }

    @Test
    fun `excludes private tabs`() {
        val normal = TabMetadata("tab-normal", "doc-n", "https://normal.example", "Normal")
        val private = TabMetadata(
            tabId = "tab-private-secret",
            documentId = "doc-p",
            url = "https://private.example/secret",
            title = "Private",
            privacyMode = PrivacyMode.PRIVATE,
        )

        val encoded = TabMetadataCodec.encode(listOf(normal, private))

        assertEquals(listOf(normal), TabMetadataCodec.decode(encoded))
        assertFalse(encoded.contains(private.tabId))
        assertFalse(encoded.contains("private.example"))

        val onlyPrivate = TabMetadataCodec.encode(listOf(private))
        assertEquals(TabMetadataCodec.HEADER + "\n", onlyPrivate)
        assertTrue(TabMetadataCodec.decode(onlyPrivate).isEmpty())
    }

    @Test
    fun `skips malformed lines`() {
        val first = TabMetadata("tab-1", "doc-1", "https://first.example", "First")
        val second = TabMetadata("tab-2", "doc-2", "https://second.example", "Second")
        val corrupted = TabMetadataCodec.encode(listOf(first, second)) +
            "garbage\n" +
            "only\tthree\tfields\n" +
            "tab%ZZ\tdoc\thttps%3A%2F%2Fx\ttitle\t1\tNORMAL\n" +
            "tab-bad-long\tdoc\thttps%3A%2F%2Fx\ttitle\tnot-a-long\tNORMAL\n" +
            "tab-private\tdoc\thttps%3A%2F%2Fx\ttitle\t1\tPRIVATE\n" +
            "tab-unknown\tdoc\thttps%3A%2F%2Fx\ttitle\t1\tUNKNOWN\n" +
            "\tdoc\thttps%3A%2F%2Fx\ttitle\t1\tNORMAL\n"

        assertEquals(listOf(first, second), TabMetadataCodec.decode(corrupted))
    }

    @Test
    fun `enforces the entry cap in input order`() {
        val tabs = (1..TabMetadataCodec.MAX_ENTRIES + 5).map { index ->
            TabMetadata("tab-$index", "doc-$index", "https://example.com/$index")
        }

        val decoded = TabMetadataCodec.decode(TabMetadataCodec.encode(tabs))

        assertEquals(TabMetadataCodec.MAX_ENTRIES, decoded.size)
        assertEquals(tabs.take(TabMetadataCodec.MAX_ENTRIES), decoded)
    }

    @Test
    fun `rejects missing or unknown header`() {
        assertEquals(emptyList<TabMetadata>(), TabMetadataCodec.decode(""))
        assertEquals(emptyList<TabMetadata>(), TabMetadataCodec.decode("garbage"))
        assertEquals(
            emptyList<TabMetadata>(),
            TabMetadataCodec.decode("hyperdm-tabs v2\ntab\tdoc\t\t\t0\tNORMAL"),
        )
        // Leading blank lines are tolerated, and a header-only file has no entries.
        assertEquals(
            emptyList<TabMetadata>(),
            TabMetadataCodec.decode("  \nhyperdm-tabs v1\n"),
        )
    }

    @Test
    fun `truncates oversized url and title`() {
        val longUrl = "https://example.com/" + "a".repeat(TabMetadataCodec.MAX_URL_CHARS)
        val longTitle = "t".repeat(TabMetadataCodec.MAX_TITLE_CHARS + 100)

        val decoded = TabMetadataCodec.decode(
            TabMetadataCodec.encode(listOf(TabMetadata("tab", "doc", longUrl, longTitle))),
        ).single()

        assertEquals(TabMetadataCodec.MAX_URL_CHARS, decoded.url.length)
        assertEquals(longUrl.take(TabMetadataCodec.MAX_URL_CHARS), decoded.url)
        assertEquals(TabMetadataCodec.MAX_TITLE_CHARS, decoded.title.length)
        assertEquals(longTitle.take(TabMetadataCodec.MAX_TITLE_CHARS), decoded.title)
    }

    @Test
    fun `does not split a surrogate pair when truncating`() {
        val title = "a".repeat(TabMetadataCodec.MAX_TITLE_CHARS - 1) + "🚀"

        val decoded = TabMetadataCodec.decode(
            TabMetadataCodec.encode(listOf(TabMetadata("tab", "doc", title = title))),
        ).single()

        assertEquals(TabMetadataCodec.MAX_TITLE_CHARS - 1, decoded.title.length)
        assertEquals("a".repeat(TabMetadataCodec.MAX_TITLE_CHARS - 1), decoded.title)
        assertFalse(decoded.title.last().isHighSurrogate())
    }

    @Test
    fun `skips entries with oversized ids`() {
        val oversizedId = "t".repeat(TabMetadataCodec.MAX_ID_CHARS + 1)
        val valid = TabMetadata("tab-ok", "doc-ok", "https://ok.example")

        val decoded = TabMetadataCodec.decode(
            TabMetadataCodec.encode(listOf(TabMetadata(oversizedId, "doc"), valid)),
        )

        assertEquals(listOf(valid), decoded)
    }

    @Test
    fun `ignores a truncated trailing line`() {
        val first = TabMetadata("tab-1", "doc-1", "https://first.example", "First")
        val second = TabMetadata("tab-2", "doc-2", "https://second.example", "Second")
        val encoded = TabMetadataCodec.encode(listOf(first, second))

        val truncated = encoded.substring(0, encoded.length - 5)

        assertEquals(listOf(first), TabMetadataCodec.decode(truncated))
    }
}
