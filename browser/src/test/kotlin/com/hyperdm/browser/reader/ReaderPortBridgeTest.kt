package com.hyperdm.browser.reader

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPortBridgeTest {

    @Test
    fun correlatesMatchingRequestAndResponsePerTab() = runTest {
        val bridge = ReaderPortBridge(timeoutMillis = 2_000L, requestId = { "req-1" })
        bridge.register("tab-a") { message ->
            val parsed = ReaderJson.parse(message) as? Map<*, *>
            assertEquals("req-1", parsed?.get("id"))
            val ok = """{"kind":"readerResult","type":"reader-extract-result","v":1,"id":"req-1","ok":true,"title":"Hello","host":"example.com","blocks":[{"k":"p","t":"This is a complete paragraph of readable article text long enough to satisfy the reader extraction protocol checks cleanly."}]}"""
            bridge.onMessage("tab-a", ok)
            true
        }
        val outcome = bridge.extract("tab-a")
        assertTrue(outcome is ReaderPortOutcome.Response)
        val response = (outcome as ReaderPortOutcome.Response).response
        assertTrue(response is ReaderBridgeProtocol.Response.Extracted)
        assertEquals("Hello", (response as ReaderBridgeProtocol.Response.Extracted).document.title)
    }

    @Test
    fun ignoresReplyFromDifferentTab() = runTest {
        val bridge = ReaderPortBridge(timeoutMillis = 150L, requestId = { "req-cross" })
        bridge.register("tab-a") {
            val ok = """{"kind":"readerResult","type":"reader-extract-result","v":1,"id":"req-cross","ok":true,"title":"Spoof","host":"evil.example","blocks":[{"kind":"p","text":"Spoofed content"}]}"""
            bridge.onMessage("tab-b", ok)
            true
        }
        val outcome = bridge.extract("tab-a")
        assertEquals(ReaderPortOutcome.Timeout, outcome)
    }

    @Test
    fun unavailableWhenDisconnectedOrPostFails() = runTest {
        val bridge = ReaderPortBridge(timeoutMillis = 500L)
        assertFalse(bridge.isConnected("tab-missing"))
        assertEquals(ReaderPortOutcome.Unavailable, bridge.extract("tab-missing"))

        bridge.register("tab-fail") { false }
        assertTrue(bridge.isConnected("tab-fail"))
        assertEquals(ReaderPortOutcome.Unavailable, bridge.extract("tab-fail"))
    }

    @Test
    fun unregisterReleasesPendingRequestImmediately() = runTest {
        val bridge = ReaderPortBridge(timeoutMillis = 5_000L, requestId = { "req-close" })
        bridge.register("tab-a") { true }
        val deferred = async { bridge.extract("tab-a") }
        testScheduler.runCurrent()
        bridge.unregister("tab-a")
        val outcome = deferred.await()
        assertTrue(outcome is ReaderPortOutcome.Response)
        assertTrue((outcome as ReaderPortOutcome.Response).response is ReaderBridgeProtocol.Response.Invalid)
        assertFalse(bridge.isConnected("tab-a"))
    }

    @Test
    fun enforcesConcurrencyCapOfEight() = runTest {
        var seq = 0
        val bridge = ReaderPortBridge(timeoutMillis = 5_000L, requestId = { "req-${++seq}" })
        bridge.register("tab-a") { true }
        val pending = (1..8).map { async { bridge.extract("tab-a") } }
        testScheduler.runCurrent()
        val ninth = bridge.extract("tab-a")
        assertEquals(ReaderPortOutcome.Unavailable, ninth)
        bridge.unregister("tab-a")
        val results = pending.awaitAll()
        assertEquals(8, results.size)
        assertTrue(results.all { it is ReaderPortOutcome.Response })
    }
}
