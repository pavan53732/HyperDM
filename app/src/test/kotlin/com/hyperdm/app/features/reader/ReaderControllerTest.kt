package com.hyperdm.app.features.reader

import com.hyperdm.browser.reader.ReaderFailure
import com.hyperdm.browser.reader.ReaderSaveOutcome
import com.hyperdm.browser.reader.ReaderSaveRequest
import com.hyperdm.browser.reader.ReaderSaveSink
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderControllerTest {

    private val article = """
        <html><head>
          <title>Harbour Notes</title>
          <meta name="author" content="Mira Solano">
          <meta property="article:published_time" content="2026-03-04">
        </head><body>
        <nav><a href="/">Home</a></nav>
        <article>
          <h1>Harbour Notes</h1>
          <p>The harbour woke slowly this morning as the fog lifted off the water in grey ribbons.</p>
          <p>Fishermen checked their nets while gulls argued over the pier and the keeper wrote his log.</p>
          <p>By noon the market stalls were full of voices, and the smell of fried fish drifted home.</p>
        </article>
        <footer>Copyright</footer>
        </body></html>
    """.trimIndent()

    private class FakeSink(var result: ReaderSaveOutcome = ReaderSaveOutcome.Saved) : ReaderSaveSink {
        val requests = ArrayList<ReaderSaveRequest>()
        var calls = 0
        var throwOnSave = false

        override suspend fun save(request: ReaderSaveRequest): ReaderSaveOutcome {
            calls++
            requests.add(request)
            if (throwOnSave) throw IllegalStateException("disk full")
            return result
        }
    }

    private fun controller(sink: ReaderSaveSink? = FakeSink(), clock: () -> Long = { 1_700_000_000_000L }) =
        ReaderController(saveSink = sink, clock = clock)

    @Test
    fun openSuccessPublishesReadyDocument() {
        val c = controller()
        assertEquals(ReaderUiStatus.CLOSED, c.state.value.status)

        val state = c.open("tab-1", article, "https://www.example.com/harbour")
        assertEquals(ReaderUiStatus.READY, state.status)
        assertEquals("tab-1", state.tabId)
        val doc = state.document
        assertNotNull(doc)
        assertEquals("Harbour Notes", doc!!.title)
        assertEquals("Mira Solano", doc.byline)
        assertEquals("2026-03-04", doc.publishedTime)
        assertEquals("example.com", doc.sourceHost)
        assertTrue(doc.textContent.contains("By noon the market stalls"))
        assertFalse(doc.textContent.contains("Copyright"))
        assertTrue(state.find.matchCount == 0)
        assertEquals(ReaderSaveState.IDLE, state.saveState)
        assertFalse(state.savedToLibrary)
        assertEquals(doc.textContent, c.textForSpeech())
    }

    @Test
    fun openFailurePublishesErrorWithGenericDetail() {
        val c = controller()
        val state = c.open("tab-1", "<html><body><nav><a href='/'>Home</a></nav></body></html>")
        assertEquals(ReaderUiStatus.ERROR, state.status)
        assertEquals(ReaderFailure.NO_CONTENT, state.failure)
        assertEquals("no-content", state.failureDetail)
        assertNull(state.document)
        assertNull(c.textForSpeech())

        val empty = c.open("tab-2", "")
        assertEquals(ReaderFailure.EMPTY_INPUT, empty.failure)
        assertEquals("empty", empty.failureDetail)

        val malformed = c.open("tab-3", "<p>ok</p>")
        assertEquals(ReaderFailure.NO_CONTENT, malformed.failure)
    }

    @Test
    fun closeResetsOnlyTheMatchingTab() {
        val c = controller()
        c.open("tab-1", article)
        c.open("tab-2", article)
        assertEquals("tab-2", c.state.value.tabId)

        c.close("tab-1")
        assertEquals("tab-2", c.state.value.tabId)
        assertEquals(ReaderUiStatus.READY, c.state.value.status)

        c.close("tab-2")
        assertEquals(ReaderUiStatus.CLOSED, c.state.value.status)
        assertNull(c.state.value.document)
    }

    @Test
    fun findAndNavigationCycleThroughMatches() {
        val c = controller()
        c.open("tab-1", article)
        val doc = c.state.value.document!!
        val expected = Regex("harbour", RegexOption.IGNORE_CASE).findAll(doc.textContent).count()
        assertTrue(expected >= 2)

        assertEquals(expected, c.find("harbour"))
        assertEquals(0, c.state.value.find.currentIndex)
        val first = c.state.value.find.current!!
        assertEquals("harbour", doc.textContent.substring(first.start, first.end).lowercase())

        assertEquals(1, c.nextMatch())
        assertEquals(1, c.state.value.find.currentIndex)
        assertEquals(0, c.previousMatch())
        assertEquals(expected - 1, c.previousMatch()) // wraps to the last match
        assertEquals(expected - 1, c.state.value.find.currentIndex)
        assertEquals(0, c.nextMatch())

        assertEquals(0, c.find("not-in-the-article"))
        assertEquals(0, c.nextMatch())
        assertEquals(0, c.previousMatch())

        c.clearFind()
        assertEquals(0, c.state.value.find.matchCount)
        assertEquals("", c.state.value.find.query)
    }

    @Test
    fun saveWritesDocumentAndMarksSavedOnce() = runTest {
        val sink = FakeSink()
        val c = controller(sink)
        c.open("tab-1", article, "https://example.com/harbour")

        val outcome = c.save(sourceUrl = "https://example.com/harbour")
        assertEquals(ReaderSaveOutcome.Saved, outcome)
        assertEquals(1, sink.calls)
        val request = sink.requests.single()
        assertEquals("tab-1", request.tabId)
        assertEquals("https://example.com/harbour", request.sourceUrl)
        assertEquals("Harbour Notes", request.title)
        assertTrue(request.plainText.startsWith("Harbour Notes"))
        assertTrue(request.plainText.contains("By noon the market stalls"))
        assertTrue(request.sanitizedHtml.contains("<p>"))
        assertEquals(c.state.value.document!!.wordCount, request.wordCount)
        assertEquals(1_700_000_000_000L, request.savedAtMillis)

        assertEquals(ReaderSaveState.SAVED, c.state.value.saveState)
        assertTrue(c.state.value.savedToLibrary)

        // A second save is a no-op and does not call the sink again.
        assertEquals(ReaderSaveOutcome.AlreadySaved, c.save())
        assertEquals(1, sink.calls)
    }

    @Test
    fun saveAlreadySavedOutcomeStillMarksTheDocumentSaved() = runTest {
        val sink = FakeSink(result = ReaderSaveOutcome.AlreadySaved)
        val c = controller(sink)
        c.open("tab-1", article)
        assertEquals(ReaderSaveOutcome.AlreadySaved, c.save())
        assertEquals(ReaderSaveState.SAVED, c.state.value.saveState)
        assertTrue(c.state.value.savedToLibrary)
    }

    @Test
    fun saveFailureStateReturnsToIdleAndCanRetry() = runTest {
        val sink = FakeSink(result = ReaderSaveOutcome.Failed("disk-full"))
        val c = controller(sink)
        c.open("tab-1", article)

        val failed = c.save()
        assertEquals(ReaderSaveOutcome.Failed("disk-full"), failed)
        assertEquals(ReaderSaveState.FAILED, c.state.value.saveState)
        assertFalse(c.state.value.savedToLibrary)

        sink.result = ReaderSaveOutcome.Saved
        assertEquals(ReaderSaveOutcome.Saved, c.save())
        assertEquals(ReaderSaveState.SAVED, c.state.value.saveState)
        assertTrue(c.state.value.savedToLibrary)
        assertEquals(2, sink.calls)
    }

    @Test
    fun saveEdgeCasesReturnFailuresWithoutCrashing() = runTest {
        val sink = FakeSink()
        val c = controller(sink)
        // Not ready yet.
        assertEquals(ReaderSaveOutcome.Failed("not-ready"), c.save())
        assertEquals(0, sink.calls)

        c.open("tab-1", article)
        sink.throwOnSave = true
        assertEquals(ReaderSaveOutcome.Failed("write-failed"), c.save())
        assertEquals(ReaderSaveState.FAILED, c.state.value.saveState)

        // No sink configured at all.
        val noSink = controller(sink = null)
        noSink.open("tab-1", article)
        assertEquals(ReaderSaveOutcome.Failed("unavailable"), noSink.save())
        assertEquals(ReaderSaveState.IDLE, noSink.state.value.saveState)
        assertFalse(noSink.state.value.savedToLibrary)
    }

    @Test
    fun scrollIsIgnoredUnlessReady() {
        val c = controller()
        c.updateScroll(10)
        assertEquals(0, c.state.value.scrollPosition)
        c.open("tab-1", article)
        c.updateScroll(250)
        assertEquals(250, c.state.value.scrollPosition)
        c.updateScroll(-5)
        assertEquals(0, c.state.value.scrollPosition)
    }

    @Test
    fun bridgeResponseAppliesOnlyForCurrentToken() {
        val c = controller()
        val token = c.beginBridgeExtraction("tab-1")
        assertEquals(ReaderUiStatus.LOADING, c.state.value.status)
        assertEquals("tab-1", c.state.value.tabId)
        assertNull(c.textForSpeech())

        val stale = c.applyBridgeResponse("tab-1", token + 99, null)
        assertEquals(ReaderUiStatus.LOADING, stale.status)

        val raw = """{"kind":"readerResult","type":"reader-extract-result","v":1,"id":"r1","ok":true,
            "title":"Bridged","host":"blog.example.org",
            "blocks":[{"k":"h1","t":"Bridged"},{"k":"p","t":"A bridged paragraph that is long enough to be a valid article block."}]}"""
        val state = c.applyBridgeResponse("tab-1", token, raw)
        assertEquals(ReaderUiStatus.READY, state.status)
        assertEquals("Bridged", state.document!!.title)
        assertEquals("blog.example.org", state.document!!.sourceHost)
        assertEquals("blog.example.org", state.document!!.siteName)

        // Late duplicate response is ignored once READY.
        val afterDuplicate = c.applyBridgeResponse("tab-1", token, raw)
        assertEquals(ReaderUiStatus.READY, afterDuplicate.status)
    }

    @Test
    fun bridgeFailureAndInvalidResponsesBecomeErrors() {
        val c1 = controller()
        val t1 = c1.beginBridgeExtraction("tab-1")
        val failed = c1.applyBridgeResponse("tab-1", t1, """{"type":"reader-extract-result","ok":false,"errorId":"too-large"}""")
        assertEquals(ReaderUiStatus.ERROR, failed.status)
        assertEquals(ReaderFailure.TOO_LARGE, failed.failure)
        assertEquals("too-large", failed.failureDetail)

        val c2 = controller()
        val t2 = c2.beginBridgeExtraction("tab-2")
        val invalid = c2.applyBridgeResponse("tab-2", t2, "not json")
        assertEquals(ReaderUiStatus.ERROR, invalid.status)
        assertEquals(ReaderFailure.MALFORMED, invalid.failure)
    }
}
