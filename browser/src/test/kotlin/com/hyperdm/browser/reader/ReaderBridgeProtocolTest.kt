package com.hyperdm.browser.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderBridgeProtocolTest {

    private fun response(id: String = "r1", blocksJson: String, extra: String = ""): String =
        """{"kind":"readerResult","type":"reader-extract-result","v":1,"id":"$id","ok":true,
            "title":"Bridge Title","byline":"Bridge Author","siteName":"Bridge Site",
            "publishedTime":"2026-05-01","host":"www.example.org","blocks":[$blocksJson]$extra}""".trimIndent()

    @Test
    fun requestJsonIsWellFormedAndBounded() {
        val json = ReaderBridgeProtocol.buildRequestJson(ReaderBridgeProtocol.Request("req-1", 100_000))
        val parsed = ReaderJson.parse(json) as Map<*, *>
        assertEquals(ReaderBridgeProtocol.MESSAGE_REQUEST, parsed["type"])
        assertEquals(1L, parsed["v"])
        assertEquals("req-1", parsed["id"])
        assertEquals(ReaderBridgeProtocol.MAX_BLOCKS.toLong(), parsed["maxBlocks"])

        val clamped = ReaderJson.parse(
            ReaderBridgeProtocol.buildRequestJson(ReaderBridgeProtocol.Request("r", 999_999)),
        ) as Map<*, *>
        assertEquals(ReaderBridgeProtocol.MAX_BLOCKS.toLong(), clamped["maxBlocks"])

        val escaped = ReaderBridgeProtocol.buildRequestJson(ReaderBridgeProtocol.Request("a\"b\\c\n"))
        val roundTrip = ReaderJson.parse(escaped) as Map<*, *>
        assertEquals("a\"b\\c\n", roundTrip["id"])

        assertEquals(
            "globalThis.__hyperdmReaderExtract&&globalThis.__hyperdmReaderExtract(\"req-1\")",
            ReaderBridgeProtocol.buildTriggerScript("req-1"),
        )
    }

    @Test
    fun validResponseBuildsSanitizedDocument() {
        val raw = response(
            blocksJson = """
                {"k":"h1","t":"Bridge Title"},
                {"k":"p","t":"First <script>alert(1)</script> paragraph with enough words to count."},
                {"k":"li","t":"Item one"},
                {"k":"oli","t":"Step one"},
                {"k":"quote","t":"Quoted sentence here."},
                {"k":"code","t":"line1\nline2 <tag>"}
            """.trimIndent(),
        )
        val result = ReaderBridgeProtocol.parseResponseJson(raw)
        assertTrue(result is ReaderBridgeProtocol.Response.Extracted)
        val extracted = result as ReaderBridgeProtocol.Response.Extracted
        assertEquals("r1", extracted.requestId)
        val doc = extracted.document
        assertEquals("Bridge Title", doc.title)
        assertEquals("Bridge Author", doc.byline)
        assertEquals("Bridge Site", doc.siteName)
        assertEquals("2026-05-01", doc.publishedTime)
        assertEquals("example.org", doc.sourceHost)
        assertTrue(doc.textContent.contains("First <script>alert(1)</script> paragraph"))
        assertTrue(doc.textContent.contains("\u2022 Item one"))
        assertTrue(doc.textContent.contains("1. Step one"))
        assertTrue(doc.textContent.contains("Quoted sentence here."))
        assertTrue(doc.textContent.contains("line1\nline2 <tag>"))
        assertTrue(doc.sanitizedHtml.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertFalse(doc.sanitizedHtml.contains("<script>"))
        assertTrue(doc.sanitizedHtml.contains("<ol><li>Step one</li></ol>"))
        assertTrue(doc.sanitizedHtml.contains("<ul><li>Item one</li></ul>"))
        assertTrue(doc.sanitizedHtml.contains("<pre>line1\nline2 &lt;tag&gt;</pre>"))
        assertEquals(ReaderTextStats.countWords(doc.textContent), doc.wordCount)
        assertTrue(doc.readingTimeMinutes >= 1)
    }

    @Test
    fun unknownBlockKindsAndEmptyBlocksAreDropped() {
        val raw = response(
            blocksJson = """
                {"k":"script","t":"alert(1)"},
                {"k":"p","t":"   "},
                {"k":"iframe","t":"https://evil.example"},
                {"k":"p","t":"Real paragraph text that survives the allowlist and is long enough."}
            """.trimIndent(),
        )
        val result = ReaderBridgeProtocol.parseResponseJson(raw) as ReaderBridgeProtocol.Response.Extracted
        val doc = result.document
        assertFalse(doc.textContent.contains("alert(1)"))
        assertFalse(doc.sanitizedHtml.contains("iframe"))
        assertTrue(doc.sanitizedHtml.contains("Real paragraph text"))
        assertEquals(1, doc.sanitizedHtml.split("<p>").size - 1)
    }

    @Test
    fun failedResponseMapsKnownAndUnknownFailureIds() {
        val failed = ReaderBridgeProtocol.parseResponseJson(
            """{"type":"reader-extract-result","id":"r2","ok":false,"errorId":"no-content"}""",
        )
        assertTrue(failed is ReaderBridgeProtocol.Response.Failed)
        failed as ReaderBridgeProtocol.Response.Failed
        assertEquals("r2", failed.requestId)
        assertEquals(ReaderFailure.NO_CONTENT, failed.failure)

        val unknown = ReaderBridgeProtocol.parseResponseJson(
            """{"type":"reader-extract-result","id":"r3","ok":false,"errorId":"weird"}""",
        ) as ReaderBridgeProtocol.Response.Failed
        assertEquals(ReaderFailure.MALFORMED, unknown.failure)

        val tooLarge = ReaderBridgeProtocol.parseResponseJson(
            """{"type":"reader-extract-result","ok":false,"errorId":"too-large"}""",
        ) as ReaderBridgeProtocol.Response.Failed
        assertEquals(ReaderFailure.TOO_LARGE, tooLarge.failure)
        assertEquals(null, tooLarge.requestId)
    }

    @Test
    fun malformedOrForeignMessagesAreInvalidNotExceptions() {
        val cases = listOf(
            null, "", "   ", "not json", "[]", "\"str\"", "{",
            """{"type":"other","ok":true}""",
            """{"type":"reader-extract-result","ok":true}""",
            """{"type":"reader-extract-result","ok":true,"blocks":"nope"}""",
            """{"type":"reader-extract-result","ok":true,"blocks":[{"k":"p","t":5}]}""",
            """{"type":"reader-extract-result","ok":"true","blocks":[]}""",
            ReaderJsonTest.DEEP_JSON,
        )
        for (case in cases) {
            val parsed = ReaderBridgeProtocol.parseResponseJson(case)
            assertTrue("expected Invalid for $case, got $parsed", parsed is ReaderBridgeProtocol.Response.Invalid)
        }
    }

    @Test
    fun emptyBlockListIsReportedAsNoContent() {
        val raw = """{"type":"reader-extract-result","id":"x","ok":true,"blocks":[]}"""
        val result = ReaderBridgeProtocol.parseResponseJson(raw)
        assertTrue(result is ReaderBridgeProtocol.Response.Failed)
        assertEquals(ReaderFailure.NO_CONTENT, (result as ReaderBridgeProtocol.Response.Failed).failure)
    }

    @Test
    fun boundsBlockCountBlockSizeAndTotalLength() {
        val tooMany = response(blocksJson = (0..ReaderBridgeProtocol.MAX_BLOCKS).joinToString(",") { """{"k":"p","t":"x$it"}""" })
        assertTrue(ReaderBridgeProtocol.parseResponseJson(tooMany) is ReaderBridgeProtocol.Response.Invalid)

        val oversizedBlock = response(blocksJson = """{"k":"p","t":"${"a".repeat(ReaderBridgeProtocol.MAX_BLOCK_CHARS + 1)}"}""")
        assertTrue(ReaderBridgeProtocol.parseResponseJson(oversizedBlock) is ReaderBridgeProtocol.Response.Invalid)

        val block = """{"k":"p","t":"${"b".repeat(ReaderBridgeProtocol.MAX_BLOCK_CHARS - 10)}"}"""
        val manyBlocks = (0..40).joinToString(",") { block }
        val result = ReaderBridgeProtocol.parseResponseJson(response(blocksJson = manyBlocks))
        assertTrue("expected Invalid for total overflow, got $result", result is ReaderBridgeProtocol.Response.Invalid)
    }

    @Test
    fun metadataIsSanitizedAndBounded() {
        val raw = """{"type":"reader-extract-result","id":"meta","ok":true,
            "title":"${"T".repeat(1000)} \u0007 early","byline":"${"A".repeat(500)}",
            "siteName":"${"S".repeat(500)}","publishedTime":"${"P".repeat(500)}",
            "host":"https://evil.example/path?token=1",
            "blocks":[{"k":"p","t":"Body block long enough to produce a valid reader document for metadata tests."}]}""".trimIndent()
        val doc = (ReaderBridgeProtocol.parseResponseJson(raw) as ReaderBridgeProtocol.Response.Extracted).document
        assertEquals(ReaderBridgeProtocol.MAX_TITLE_CHARS, doc.title.length)
        assertEquals(ReaderExtractor.MAX_BYLINE_CHARS, doc.byline!!.length)
        assertEquals(ReaderExtractor.MAX_SITE_CHARS, doc.siteName!!.length)
        assertEquals(ReaderExtractor.MAX_TIME_CHARS, doc.publishedTime!!.length)
        assertEquals(null, doc.sourceHost) // host must be a host name, not a URL
        assertFalse(doc.title.contains("\u0007"))
    }

    @Test
    fun documentWithoutTitleFallsBackToFirstHeadingThenUntitled() {
        val withHeading = """{"type":"reader-extract-result","id":"h","ok":true,
            "blocks":[{"k":"h2","t":"Heading Wins"},{"k":"p","t":"A paragraph that is long enough to make a valid reader document."}]}"""
        val doc = (ReaderBridgeProtocol.parseResponseJson(withHeading) as ReaderBridgeProtocol.Response.Extracted).document
        assertEquals("Heading Wins", doc.title)

        val withoutTitle = """{"type":"reader-extract-result","id":"h","ok":true,
            "blocks":[{"k":"p","t":"A paragraph that is long enough to make a valid reader document with no title."}]}"""
        val untitled = (ReaderBridgeProtocol.parseResponseJson(withoutTitle) as ReaderBridgeProtocol.Response.Extracted).document
        assertEquals("Untitled", untitled.title)
    }
}

/** Shared JSON edge-case fixtures and codec tests. */
class ReaderJsonTest {
    companion object {
    const val DEEP_JSON: String = "{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":" +
        "{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":" +
        "{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":" +
        "{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}}"

    }

    @Test
    fun jsonCodecParsesNestedValuesAndRejectsGarbage() {
        val parsed = ReaderJson.parse("""{"a":[1,2.5,true,false,null,"s\n\u0041"],"b":{"c":"d"}}""") as Map<*, *>
        assertEquals(listOf(1L, 2.5, true, false, null, "s\nA"), parsed["a"])
        assertEquals("d", (parsed["b"] as Map<*, *>)["c"])

        assertEquals(null, ReaderJson.parse("{bad"))
        assertEquals(null, ReaderJson.parse("{\"a\":}"))
        assertEquals(null, ReaderJson.parse("{\"a\":1,}"))
        assertEquals(null, ReaderJson.parse("\"unterminated"))
        assertEquals(null, ReaderJson.parse("{\"a\":1} trailing"))
        assertEquals(null, ReaderJson.parse(DEEP_JSON)) // depth limit
        assertEquals(null, ReaderJson.parse("{\"a\":" + "\u0001".repeat(10) + "}"))
    }

    @Test
    fun jsonQuotingEscapesControlCharacters() {
        assertEquals("\"a\\\"b\\\\c\\n\\t\"", ReaderJson.quote("a\"b\\c\n\t"))
        assertEquals("\"\\u0001\"", ReaderJson.quote("\u0001"))
    }
}
