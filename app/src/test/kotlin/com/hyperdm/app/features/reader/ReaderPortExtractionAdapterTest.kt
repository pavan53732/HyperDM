package com.hyperdm.app.features.reader

import com.hyperdm.browser.reader.ReaderFailure
import com.hyperdm.browser.reader.ReaderPortBridge
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPortExtractionAdapterTest {

    @Test
    fun mapsExtractedResponseWithRawEnvelope() = runTest {
        val bridge = ReaderPortBridge(timeoutMillis = 1_000L, requestId = { "r-ok" })
        val raw = """{"kind":"readerResult","type":"reader-extract-result","v":1,"id":"r-ok","ok":true,"title":"Article","host":"example.com","blocks":[{"k":"p","t":"This is a complete paragraph of readable article text long enough to satisfy the reader extraction protocol checks cleanly."}]}"""
        bridge.register("t1") {
            bridge.onMessage("t1", raw)
            true
        }
        val adapter = ReaderPortExtractionAdapter(bridge)
        val outcome = adapter.extract("t1")
        assertTrue(outcome is ReaderExtractionOutcome.Extracted)
        val extracted = outcome as ReaderExtractionOutcome.Extracted
        assertEquals("Article", extracted.document.title)
        assertEquals(raw, extracted.rawMessage)
    }

    @Test
    fun mapsFailedResponseAndPreservesFailureReason() = runTest {
        val bridge = ReaderPortBridge(timeoutMillis = 1_000L, requestId = { "r-fail" })
        val raw = """{"kind":"readerResult","type":"reader-extract-result","v":1,"id":"r-fail","ok":false,"errorId":"no-content"}"""
        bridge.register("t1") {
            bridge.onMessage("t1", raw)
            true
        }
        val adapter = ReaderPortExtractionAdapter(bridge)
        val outcome = adapter.extract("t1")
        assertTrue(outcome is ReaderExtractionOutcome.Failed)
        val failed = outcome as ReaderExtractionOutcome.Failed
        assertEquals(ReaderFailure.NO_CONTENT, failed.failure)
        assertEquals(raw, failed.rawMessage)
    }

    @Test
    fun mapsUnavailableAndTimeoutToMalformedWithNullRaw() = runTest {
        val bridge = ReaderPortBridge(timeoutMillis = 100L, requestId = { "r-timeout" })
        val adapter = ReaderPortExtractionAdapter(bridge)
        val unavailable = adapter.extract("missing")
        assertTrue(unavailable is ReaderExtractionOutcome.Failed)
        assertEquals(ReaderFailure.MALFORMED, (unavailable as ReaderExtractionOutcome.Failed).failure)
        assertNull(unavailable.rawMessage)

        bridge.register("t-slow") { true }
        val timeout = adapter.extract("t-slow")
        assertTrue(timeout is ReaderExtractionOutcome.Failed)
        assertEquals(ReaderFailure.MALFORMED, (timeout as ReaderExtractionOutcome.Failed).failure)
        assertNull(timeout.rawMessage)
    }
}
