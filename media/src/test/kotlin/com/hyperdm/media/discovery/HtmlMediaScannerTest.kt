package com.hyperdm.media.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlMediaScannerTest {

    private fun scan(html: String, base: String? = "https://site.example/page/index.html"): List<DeclaredMedia> =
        HtmlMediaScanner.scan(DocumentInput(tabId = "t1", documentId = "d1", baseUrl = base, html = html))

    private fun urls(list: List<DeclaredMedia>): List<String> = list.map { it.url }

    @Test
    fun `detects a video element src`() {
        val found = scan("""<video src="https://cdn.example/videos/a.mp4"></video>""")
        assertEquals(listOf("https://cdn.example/videos/a.mp4"), urls(found))
        assertEquals(DeclarationKind.VIDEO_ELEMENT, found.single().kind)
    }

    @Test
    fun `detects source children of a video element`() {
        val found = scan(
            """
            <video controls>
              <source src="https://cdn.example/videos/a.mp4" type="video/mp4">
              <source src="https://cdn.example/videos/a.webm" type="video/webm">
            </video>
            """.trimIndent(),
        )
        assertEquals(
            listOf("https://cdn.example/videos/a.mp4", "https://cdn.example/videos/a.webm"),
            urls(found),
        )
    }

    @Test
    fun `detects audio elements and audio source children`() {
        val found = scan(
            """
            <audio src="https://cdn.example/audio/track.mp3"></audio>
            <audio><source src="https://cdn.example/audio/track.m4a"></source></audio>
            """.trimIndent(),
        )
        assertEquals(
            listOf("https://cdn.example/audio/track.mp3", "https://cdn.example/audio/track.m4a"),
            urls(found),
        )
        assertEquals(DeclarationKind.AUDIO_ELEMENT, found[0].kind)
        assertEquals(DeclarationKind.AUDIO_ELEMENT, found[1].kind)
    }

    @Test
    fun `resolves relative src against the document base`() {
        assertEquals(
            listOf("https://site.example/page/v.mp4"),
            urls(scan("""<video src="v.mp4"></video>""")),
        )
    }

    @Test
    fun `resolves root-relative src`() {
        assertEquals(
            listOf("https://site.example/media/v.mp4"),
            urls(scan("""<video src="/media/v.mp4"></video>""")),
        )
    }

    @Test
    fun `base href overrides document base for relatives`() {
        val html = """
            <html><head><base href="https://cdn.example/media/"></head>
            <body><video src="v.mp4"></video></body></html>
        """.trimIndent()
        assertEquals(listOf("https://cdn.example/media/v.mp4"), urls(scan(html)))
    }

    @Test
    fun `protocol-relative src inherits the page scheme`() {
        assertEquals(
            listOf("https://cdn.example/v.mp4"),
            urls(scan("""<video src="//cdn.example/v.mp4"></video>""")),
        )
    }

    @Test
    fun `detects open graph video and audio properties`() {
        val html = """
            <meta property="og:video" content="https://cdn.example/og.mp4">
            <meta property="og:video:secure_url" content="https://cdn.example/og-secure.mp4">
            <meta property="og:audio" content="https://cdn.example/og-audio.mp3">
        """.trimIndent()
        assertEquals(
            listOf(
                "https://cdn.example/og.mp4",
                "https://cdn.example/og-secure.mp4",
                "https://cdn.example/og-audio.mp3",
            ),
            urls(scan(html)),
        )
    }

    @Test
    fun `open graph embed-page references are ignored`() {
        val html = """<meta property="og:video" content="https://www.example.com/watch?v=abc">"""
        assertTrue(urls(scan(html)).isEmpty())
    }

    @Test
    fun `detects json-ld VideoObject contentUrl`() {
        val html = """
            <script type="application/ld+json">
            {
              "@context": "https://schema.org",
              "@type": "VideoObject",
              "name": "Demo",
              "contentUrl": "https://cdn.example/ld.mp4"
            }
            </script>
        """.trimIndent()
        assertEquals(listOf("https://cdn.example/ld.mp4"), urls(scan(html)))
    }

    @Test
    fun `json-ld arrays and nested media objects are walked`() {
        val html = """
            <script type="application/ld+json">
            {
              "@type": "ItemList",
              "itemListElement": [
                { "@type": "VideoObject", "contentUrl": "https://cdn.example/one.mp4" },
                { "@type": "AudioObject", "contentUrl": "https://cdn.example/two.mp3" }
              ]
            }
            </script>
        """.trimIndent()
        assertEquals(
            listOf("https://cdn.example/one.mp4", "https://cdn.example/two.mp3"),
            urls(scan(html)),
        )
    }

    @Test
    fun `json-ld embedUrl is ignored as direct media`() {
        val html = """
            <script type="application/ld+json">
            { "@type": "VideoObject", "embedUrl": "https://player.example.com/embed/123" }
            </script>
        """.trimIndent()
        assertTrue(urls(scan(html)).isEmpty())
    }

    @Test
    fun `json-ld contentUrl pointing at a player page is ignored`() {
        val html = """
            <script type="application/ld+json">
            { "@type": "VideoObject", "contentUrl": "https://www.example.com/watch?v=xyz" }
            </script>
        """.trimIndent()
        assertTrue(urls(scan(html)).isEmpty())
    }

    @Test
    fun `json-ld non-media objects are ignored`() {
        val html = """
            <script type="application/ld+json">
            { "@type": "Article", "url": "https://site.example/article", "contentUrl": "https://site.example/not-media" }
            </script>
        """.trimIndent()
        assertTrue(urls(scan(html)).isEmpty())
    }

    @Test
    fun `anchor href with direct media extension is detected`() {
        val html = """<a href="https://cdn.example/files/movie.mp4">Movie</a>"""
        assertEquals(
            listOf("https://cdn.example/files/movie.mp4"),
            urls(scan(html)),
        )
        assertEquals(DeclarationKind.DIRECT_EXTENSION, scan(html).single().kind)
    }

    @Test
    fun `anchor href with manifest extension is detected as manifest reference`() {
        val html = """<a href="https://cdn.example/live/index.m3u8">Live</a> <a href="https://cdn.example/dash/manifest.mpd">Dash</a>"""
        val found = scan(html)
        assertEquals(
            listOf("https://cdn.example/live/index.m3u8", "https://cdn.example/dash/manifest.mpd"),
            urls(found),
        )
        assertTrue(found.all { it.kind == DeclarationKind.MANIFEST_REFERENCE })
    }

    @Test
    fun `plain page links are ignored`() {
        val html = """<a href="https://site.example/other-page">Page</a>"""
        assertTrue(urls(scan(html)).isEmpty())
    }

    @Test
    fun `data and blob urls are ignored`() {
        val html = """
            <video src="data:video/mp4;base64,AAAA"></video>
            <video src="blob:https://site.example/9f3a2b"></video>
        """.trimIndent()
        assertTrue(urls(scan(html)).isEmpty())
    }

    @Test
    fun `same url from multiple shapes is deduplicated`() {
        val html = """
            <video src="https://cdn.example/v.mp4"></video>
            <meta property="og:video" content="https://cdn.example/v.mp4">
            <script type="application/ld+json">
            { "@type": "VideoObject", "contentUrl": "https://cdn.example/v.mp4" }
            </script>
        """.trimIndent()
        assertEquals(listOf("https://cdn.example/v.mp4"), urls(scan(html)))
    }

    @Test
    fun `distinct query strings stay distinct`() {
        val html = """
            <video src="https://cdn.example/v.mp4?token=111"></video>
            <video src="https://cdn.example/v.mp4?token=222"></video>
        """.trimIndent()
        assertEquals(
            listOf("https://cdn.example/v.mp4?token=111", "https://cdn.example/v.mp4?token=222"),
            urls(scan(html)),
        )
    }

    @Test
    fun `html entities in attribute values are decoded`() {
        val html = """<video src="https://cdn.example/a&amp;b.mp4"></video>"""
        assertEquals(listOf("https://cdn.example/a&b.mp4"), urls(scan(html)))
    }

    @Test
    fun `missing or non-http base keeps absolute urls only`() {
        val found = scan(
            """<video src="https://cdn.example/v.mp4"></video><video src="relative.mp4"></video>""",
            base = null,
        )
        assertEquals(listOf("https://cdn.example/v.mp4"), urls(found))
    }

    @Test
    fun `single-quoted and unquoted attributes parse`() {
        val html = """<video src='https://cdn.example/s.mp4'></video><a href=https://cdn.example/a.mp4>x</a>"""
        assertEquals(
            listOf("https://cdn.example/s.mp4", "https://cdn.example/a.mp4"),
            urls(scan(html)),
        )
    }
}
