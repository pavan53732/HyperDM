package com.hyperdm.browser.autofill

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Per-tab port binding used as the bridge's [AutofillTransport]. */
class AutofillPortTransportTest {

    @Test fun `post fails when no port is bound for the tab`() = runTest {
        val transport = AutofillPortTransport()
        assertFalse(transport.post("tab-1", "{\"type\":\"fill\"}"))
        assertFalse(transport.isAttached("tab-1"))
    }

    @Test fun `bound port receives the exact bridge message for its own tab only`() = runTest {
        val transport = AutofillPortTransport()
        val first = mutableListOf<String>()
        val second = mutableListOf<String>()
        transport.attach("tab-1") { message -> first += message; true }
        transport.attach("tab-2") { message -> second += message; true }

        assertTrue(transport.post("tab-1", "message-for-one"))
        assertTrue(transport.post("tab-2", "message-for-two"))

        assertEquals(listOf("message-for-one"), first)
        assertEquals(listOf("message-for-two"), second)
    }

    @Test fun `a downstream failure or exception is reported as not delivered`() = runTest {
        val transport = AutofillPortTransport()
        transport.attach("tab-1") { false }
        assertFalse(transport.post("tab-1", "message"))

        transport.attach("tab-1") { throw IllegalStateException("port gone") }
        assertFalse(transport.post("tab-1", "message"))
    }

    @Test fun `a new port supersedes the previous binding and stale detach is ignored`() = runTest {
        val transport = AutofillPortTransport()
        val oldSink: (String) -> Boolean = { true }
        val newMessages = mutableListOf<String>()
        val newSink: (String) -> Boolean = { message -> newMessages += message; true }

        transport.attach("tab-1", oldSink)
        transport.attach("tab-1", newSink)

        // The superseded port disconnecting must not remove the new binding.
        assertFalse(transport.detach("tab-1", oldSink))
        assertTrue(transport.isAttached("tab-1"))
        assertTrue(transport.post("tab-1", "after-reconnect"))
        assertEquals(listOf("after-reconnect"), newMessages)
    }

    @Test fun `detaching the current port stops delivery and is idempotent`() = runTest {
        val transport = AutofillPortTransport()
        val delivered = mutableListOf<String>()
        val sink: (String) -> Boolean = { message -> delivered += message; true }
        transport.attach("tab-1", sink)
        assertTrue(transport.post("tab-1", "first"))
        assertTrue(transport.detach("tab-1", sink))
        assertFalse(transport.detach("tab-1", sink))
        assertFalse(transport.isAttached("tab-1"))
        assertFalse(transport.post("tab-1", "second"))
        assertEquals(listOf("first"), delivered)
    }

    @Test fun `clear unbinds every tab`() = runTest {
        val transport = AutofillPortTransport()
        transport.attach("tab-1") { true }
        transport.attach("tab-2") { true }
        transport.clear()
        assertFalse(transport.isAttached("tab-1"))
        assertFalse(transport.isAttached("tab-2"))
        assertFalse(transport.post("tab-1", "message"))
    }

    @Test fun `autofill port name is the fixed protocol constant`() {
        assertEquals("hyperdm-autofill", AutofillProtocol.PORT_NAME)
    }
}
