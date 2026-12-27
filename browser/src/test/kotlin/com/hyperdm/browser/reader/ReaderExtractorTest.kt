package com.hyperdm.browser.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderExtractorTest {

    private fun success(html: String?, baseUrl: String? = null): ReaderDocument {
        val result = ReaderExtractor.extract(html, baseUrl)
        assertTrue("expected success, was $result", result is ReaderExtractionResult.Success)
        return (result as ReaderExtractionResult.Success).document
    }

    private fun failure(html: String?, maxInputChars: Int = ReaderExtractor.MAX_INPUT_CHARS): ReaderFailure {
        val result = ReaderExtractor.extract(html, null, maxInputChars)
        assertTrue("expected failure, was $result", result is ReaderExtractionResult.Failure)
        return (result as ReaderExtractionResult.Failure).reason
    }

    @Test
    fun emptyAndNullInputFailGracefully() {
        assertEquals(ReaderFailure.EMPTY_INPUT, failure(null))
        assertEquals(ReaderFailure.EMPTY_INPUT, failure(""))
        assertEquals(ReaderFailure.EMPTY_INPUT, failure("   \n\t  "))
    }

    @Test
    fun oversizedInputReportsTooLarge() {
        val html = "<p>" + "word ".repeat(500) + "</p>"
        assertEquals(ReaderFailure.TOO_LARGE, failure(html, maxInputChars = 100))
    }

    @Test
    fun boilerplateOnlyPageHasNoContent() {
        val html = """
            <html><body>
              <nav><a href="/a">Home</a><a href="/b">World</a><a href="/c">Sport</a></nav>
              <footer><span>&copy; 2026 Example</span><a href="/privacy">Privacy</a></footer>
              <script>document.write('hidden text')</script>
            </body></html>
        """.trimIndent()
        assertEquals(ReaderFailure.NO_CONTENT, failure(html))
    }

    @Test
    fun extractsArticleMetadataAndSkipsBoilerplate() {
        val html = """
            <html><head>
              <title>Fallback title | Example</title>
              <meta property="og:title" content="The Quiet Harbour">
              <meta name="author" content="Mira Solano">
              <meta property="og:site_name" content="Example Press">
              <meta property="article:published_time" content="2026-03-04T08:15:00Z">
            </head><body>
              <header><nav><a href="/">Home</a><a href="/news">News</a></nav></header>
              <div id="sidebar" class="sidebar"><h3>Trending</h3><ul><li><a href="/x">Other story</a></li></ul></div>
              <article>
                <h1>The Quiet Harbour</h1>
                <p class="byline">By Mira Solano</p>
                <p>The harbour woke slowly, and the fog lifted off the water in thin grey ribbons that caught the first light.</p>
                <p>Fishermen checked their nets while gulls argued over the pier, and the old lighthouse keeper wrote the morning log.</p>
                <div class="ad-banner">Buy one, get one free on all rope today only!</div>
                <p>By noon the market stalls were full of voices, and the smell of fried fish drifted across the stone quay to the town.</p>
              </article>
              <section id="comments" class="comments">
                <div class="comment">First! Great article, thanks for sharing this beautiful story with us all.</div>
              </section>
              <footer>Copyright Example Press. All rights reserved worldwide.</footer>
              <script>var secret = "should never appear";</script>
            </body></html>
        """.trimIndent()
        val doc = success(html, "https://www.example.com/news/harbour?token=secret#top")

        assertEquals("The Quiet Harbour", doc.title)
        assertEquals("Mira Solano", doc.byline)
        assertEquals("Example Press", doc.siteName)
        assertEquals("2026-03-04T08:15:00Z", doc.publishedTime)
        assertEquals("example.com", doc.sourceHost)

        assertTrue(doc.textContent.contains("The harbour woke slowly"))
        assertTrue(doc.textContent.contains("Fishermen checked their nets"))
        assertTrue(doc.textContent.contains("By noon the market stalls"))
        assertFalse(doc.textContent.contains("should never appear"))
        assertFalse(doc.textContent.contains("Trending"))
        assertFalse(doc.textContent.contains("Buy one, get one free"))
        assertFalse(doc.textContent.contains("First! Great article"))
        assertFalse(doc.textContent.contains("All rights reserved"))

        assertFalse(doc.sanitizedHtml.contains("script"))
        assertFalse(doc.sanitizedHtml.contains("sidebar"))
        assertFalse(doc.sanitizedHtml.contains("onclick"))
        assertTrue(doc.sanitizedHtml.contains("<h1>The Quiet Harbour</h1>"))
        assertTrue(doc.sanitizedHtml.contains("<p>"))

        assertEquals(ReaderTextStats.countWords(doc.textContent), doc.wordCount)
        assertTrue(doc.wordCount > 40)
        assertEquals(ReaderTextStats.readingTimeMinutes(doc.wordCount), doc.readingTimeMinutes)
        assertTrue(doc.readingTimeMinutes >= 1)
        assertNotNull(doc.excerpt)
        assertTrue(doc.excerpt!!.length <= ReaderExtractor.MAX_EXCERPT_CHARS)
    }

    @Test
    fun fallsBackToDocumentTitleAndFirstHeading() {
        val html = """
            <html><head><title>  Plain   Title  </title></head>
            <body><article><h2>Section heading</h2>
            <p>This paragraph has enough words to be considered real article content by the extractor.</p>
            <p>Another paragraph continues the discussion and adds substantial detail for readers of the page.</p>
            </article></body></html>
        """.trimIndent()
        val doc = success(html, "https://blog.example.org/post")
        assertEquals("Plain Title", doc.title)
        assertEquals("blog.example.org", doc.sourceHost)
        assertNull(doc.byline)
        assertEquals("blog.example.org", doc.siteName)
    }

    @Test
    fun untitledDocumentUsesFirstHeadingAndThenUntitled() {
        val withHeading = success(
            "<body><div class='content'><h2>Only heading</h2>" +
                "<p>The body text of this loose container is long enough to count as an article paragraph.</p></div></body>",
        )
        assertEquals("Only heading", withHeading.title)

        val noHeading = success("<body><div>Just one loose block of readable text with no heading or title anywhere.</div></body>")
        assertEquals("Untitled", noHeading.title)
    }

    @Test
    fun looseContainerTextIsExtracted() {
        val html = "<html><body><div class='content'>This div has inline text only, with <b>bold</b> and <a href='https://example.com/x'>a link</a> that makes it readable.</div></body></html>"
        val doc = success(html)
        assertTrue(doc.textContent.contains("This div has inline text only"))
        assertTrue(doc.sanitizedHtml.contains("<strong>") || doc.sanitizedHtml.contains("<b>bold</b>"))
        assertTrue(doc.sanitizedHtml.contains("href=\"https://example.com/x\""))
        // jsdom-like sanitizer check: no event handlers survive.
        assertFalse(doc.sanitizedHtml.contains("onerror"))
    }

    @Test
    fun malformedHtmlStillExtracts() {
        val html = """
            <html><body><div><p>Unclosed paragraph with plenty of words so the extractor can still recognize it as content
            <p>Second unclosed paragraph with more than enough words to pass the minimum block threshold
            <b>bold <i>italic</b> stray angle < 5 and & unescaped
            <div>Third loose block of text that is also long enough to be treated as readable article content
        """
        val doc = success(html)
        assertTrue(doc.textContent.contains("Unclosed paragraph"))
        assertTrue(doc.textContent.contains("Second unclosed paragraph"))
        assertTrue(doc.textContent.contains("Third loose block"))
        assertFalse(doc.sanitizedHtml.contains("<script"))
    }

    @Test
    fun decodesEntitiesAndKeepsUnicodeIntact() {
        val html = """
            <html><body><article>
            <p>Caf&eacute; owners said the 3&nbsp;&times;&nbsp;4 metre mural &#8212; painted in 1999 &amp; restored &#x1F600; &#x2014; drew crowds.</p>
            <p>中文读者也会使用阅读模式，这段文字足够长以便被识别为正文内容。</p>
            <p>Invalid entity &#x110000; and &#0; stay literal in the output text without becoming control characters.</p>
            <p>Lone ampersand A & B plus "quotes" and 'apostrophes' are preserved safely in both outputs.</p>
            </article></body></html>
        """.trimIndent()
        val doc = success(html)
        assertTrue(doc.textContent.contains("Caf\u00E9 owners"))
        assertTrue(doc.textContent.contains("3 \u00D7 4 metre"))
        assertTrue(doc.textContent.contains("\u2014 painted in 1999 & restored"))
        assertTrue(doc.textContent.contains("\uD83D\uDE00"))
        assertTrue(doc.textContent.contains("中文读者也会使用阅读模式"))
        assertTrue(doc.textContent.contains("A & B"))
        assertTrue(doc.textContent.contains("Invalid entity &#x110000;"))
        assertFalse(doc.textContent.any { it < ' ' && it != '\n' })

        // HTML output escapes the decoded text instead of emitting raw markup.
        assertTrue(doc.sanitizedHtml.contains("Caf\u00E9"))
        assertTrue(doc.sanitizedHtml.contains("A &amp; B"))
        assertFalse(doc.sanitizedHtml.contains("\u0000"))
    }

    @Test
    fun stripsDangerousMarkupAndAttributes() {
        val html = """
            <html><body><article>
            <p onclick="steal()" style="color:red">First paragraph is long enough to be counted as real article text here.</p>
            <p>Second paragraph includes a <a href="javascript:alert(1)">bad link</a> and a <a href="https://example.com/ok" onmouseover="x()">good link</a>.</p>
            <p>Third paragraph has <img src="https://tracker.example/pixel.png" alt="tracker"> images and <iframe src="https://evil.example/"></iframe> frames removed.</p>
            <p>Fourth paragraph embeds <span data-x="1">inline spans</span> and <strong>strong text</strong> safely.</p>
            <script>alert("xss")</script><style>body{display:none}</style>
            </article></body></html>
        """.trimIndent()
        val doc = success(html)
        val out = doc.sanitizedHtml
        assertFalse(out.contains("javascript:"))
        assertFalse(out.contains("onclick"))
        assertFalse(out.contains("onmouseover"))
        assertFalse(out.contains("style="))
        assertFalse(out.contains("<script"))
        assertFalse(out.contains("<style"))
        assertFalse(out.contains("<img"))
        assertFalse(out.contains("<iframe"))
        assertFalse(out.contains("data-x"))
        assertTrue(out.contains("href=\"https://example.com/ok\""))
        assertTrue(out.contains("<strong>strong text</strong>"))
        assertTrue(out.contains("bad link"))
        assertTrue(doc.textContent.contains("bad link"))
    }

    @Test
    fun hiddenElementsAreSkipped() {
        val html = """
            <html><body><article>
            <p>Visible paragraph one is long enough to count as article content for the extractor.</p>
            <p hidden>Hidden attribute paragraph should be ignored even though it is long and wordy.</p>
            <p aria-hidden="true">Aria hidden paragraph should also be ignored despite its length.</p>
            <p style="display: none">Display none paragraph is hidden from readers and must not appear.</p>
            <p>Visible paragraph two continues the article with additional meaningful commentary.</p>
            </article></body></html>
        """.trimIndent()
        val doc = success(html)
        assertTrue(doc.textContent.contains("Visible paragraph one"))
        assertTrue(doc.textContent.contains("Visible paragraph two"))
        assertFalse(doc.textContent.contains("Hidden attribute"))
        assertFalse(doc.textContent.contains("Aria hidden"))
        assertFalse(doc.textContent.contains("Display none"))
    }

    @Test
    fun rendersListsQuotesAndCodeInOrder() {
        val html = """
            <html><head><title>Structured</title></head><body><article>
            <p>Intro paragraph with enough words to mark the article's beginning for the extractor.</p>
            <ul><li>First bullet item</li><li>Second bullet item</li></ul>
            <ol><li>Step one</li><li>Step two</li><li>Step three</li></ol>
            <blockquote><p>Quoted line that adds a voice to the structured article content.</p></blockquote>
            <pre>fn main() {
    println!("hello");
}</pre>
            <p>Closing paragraph after the structured elements to keep the article long enough.</p>
            </article></body></html>
        """.trimIndent()
        val doc = success(html)

        val text = doc.textContent
        assertTrue(text.contains("\u2022 First bullet item"))
        assertTrue(text.contains("1. Step one\n2. Step two\n3. Step three"))
        assertTrue(text.contains("Quoted line"))
        assertTrue(text.contains("fn main() {\n    println!(\"hello\");\n}"))
        assertTrue(text.indexOf("Intro paragraph") < text.indexOf("Step one"))
        assertTrue(text.indexOf("Step three") < text.indexOf("Quoted line"))

        val htmlOut = doc.sanitizedHtml
        assertTrue(htmlOut.contains("<ul><li>First bullet item</li><li>Second bullet item</li></ul>"))
        assertTrue(htmlOut.contains("<ol><li>Step one</li><li>Step two</li><li>Step three</li></ol>"))
        assertTrue(htmlOut.contains("<blockquote><p>Quoted line"))
        assertTrue(htmlOut.contains("<pre>fn main() {"))
    }

    @Test
    fun linkHeavyBlocksAreNotChosenAsMainContent() {
        val links = (1..12).joinToString("") { "<div class='item'><a href='/p/$it'>Headline number $it about something happening today</a></div>" }
        val html = """
            <html><body>
              <div class="links">$links</div>
              <article><p>The actual article paragraph contains several sentences of meaningful prose that should win the scoring.</p>
              <p>It continues here with more detail so that its accumulated text length clearly beats the link list.</p>
              <p>And a third paragraph reinforces the choice of the article over navigation-like link blocks.</p></article>
            </body></html>
        """.trimIndent()
        val doc = success(html)
        assertTrue(doc.textContent.contains("The actual article paragraph"))
        assertFalse(doc.textContent.contains("Headline number 5"))
    }

    @Test
    fun largeDocumentExtractsWithoutExceedingBudgets() {
        val body = StringBuilder()
        body.append("<html><head><title>Big</title></head><body><article>")
        for (i in 1..4000) {
            body.append("<p>Paragraph number $i carries a sentence with several words, a comma, and enough length to count.</p>")
        }
        body.append("</article></body></html>")
        val html = body.toString()
        assertTrue(html.length < ReaderExtractor.MAX_INPUT_CHARS)

        val doc = success(html)
        assertTrue(doc.wordCount > 4000)
        assertTrue(doc.sanitizedHtml.length <= ReaderSanitizer.MAX_OUTPUT_CHARS)
        assertTrue(doc.textContent.contains("Paragraph number 4000"))
    }

    @Test
    fun deepNestingAndNodeBudgetDegradeGracefully() {
        val deep = "<div>".repeat(400) + "<p>Deeply nested paragraph with plenty of words to be considered article content here.</p>" + "</div>".repeat(400)
        val doc = success("<html><body>$deep</body></html>")
        assertTrue(doc.textContent.contains("Deeply nested paragraph"))

        val manyNodes = buildString {
            append("<html><body>")
            repeat(5_000) { append("<span>x</span>") }
            append("<p>Trailing paragraph with enough words to make an extractable article after many nodes.</p>")
            append("</body></html>")
        }
        val result = ReaderExtractor.extract(manyNodes)
        assertTrue(result is ReaderExtractionResult.Success || result is ReaderExtractionResult.Failure)
    }

    @Test
    fun plainTextExportIncludesTitleMetadataAndBody() {
        val html = """
            <html><head>
              <meta name="author" content="A. Writer">
              <meta property="og:site_name" content="Site">
              <meta property="article:published_time" content="2026-01-02">
            </head><body><article><h1>Export Title</h1>
            <p>First body paragraph is long enough to be extracted as the main readable article content.</p>
            <p>Second body paragraph adds more text to satisfy the minimum length requirement comfortably.</p>
            </article></body></html>
        """.trimIndent()
        val doc = success(html)
        val plain = doc.toPlainText()
        assertTrue(plain.startsWith("Export Title\n\n"))
        assertTrue(plain.contains("A. Writer | Site | 2026-01-02"))
        assertTrue(plain.endsWith("Second body paragraph adds more text to satisfy the minimum length requirement comfortably."))
        assertFalse(plain.contains("<p>"))
        assertEquals(plain, ReaderPlainText.export(doc))
        assertFalse(ReaderPlainText.export(doc, includeMetadata = false).contains("A. Writer"))
    }

    @Test
    fun hostExtractionNeverLeaksPathOrCredentials() {
        assertNull(ReaderExtractor.hostOf(null))
        assertNull(ReaderExtractor.hostOf(""))
        assertNull(ReaderExtractor.hostOf("not a url"))
        assertNull(ReaderExtractor.hostOf("javascript:alert(1)"))
        assertNull(ReaderExtractor.hostOf("file:///etc/passwd"))
        assertNull(ReaderExtractor.hostOf("https://[::1]/secret"))
        assertNull(ReaderExtractor.hostOf("https://exa mple.com/x"))
        assertEquals("example.com", ReaderExtractor.hostOf("HTTPS://user:pass@www.Example.COM:8443/path?token=abc#frag"))
        assertEquals("sub.example.org", ReaderExtractor.hostOf("http://sub.example.org/"))
    }

    @Test
    fun wordCountHandlesMixedScripts() {
        assertEquals(0, ReaderTextStats.countWords(""))
        assertEquals(0, ReaderTextStats.countWords("   !!! ...   "))
        assertEquals(3, ReaderTextStats.countWords("one two three"))
        assertEquals(2, ReaderTextStats.countWords("don't stop"))
        assertEquals(6, ReaderTextStats.countWords("中文阅读模式"))
        assertEquals(0, ReaderTextStats.readingTimeMinutes(0))
        assertEquals(1, ReaderTextStats.readingTimeMinutes(1))
        assertEquals(1, ReaderTextStats.readingTimeMinutes(200))
        assertEquals(2, ReaderTextStats.readingTimeMinutes(201))
    }
}
