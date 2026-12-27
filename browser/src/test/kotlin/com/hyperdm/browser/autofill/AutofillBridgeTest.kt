package com.hyperdm.browser.autofill

import com.hyperdm.core.vault.VaultEntry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bridge behaviour: origin strictness, document identity, fill targeting and fixed-token errors. */
class AutofillBridgeTest {

    private class Fixture(
        entries: List<VaultEntry> = listOf(AutofillFixtures.entry()),
        requestIds: List<String> = listOf("req-1", "req-2", "req-3"),
    ) {
        val vault = FakeVault(entries)
        val transport = RecordingTransport()
        private val ids = requestIds.iterator()
        val bridge = AutofillBridge(
            vault = vault,
            transport = transport,
            requestIdSource = { ids.next() },
            clock = { FIXED_CLOCK },
        )

        companion object {
            const val FIXED_CLOCK = 1_700_000_000_000L
        }
    }

    private val context = AutofillFixtures.context()

    @Test fun `handshake registers the top-level https document`() = runTest {
        val fixture = Fixture()
        val outcome = fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context).getOrNull()
        assertEquals(
            AutofillInboundOutcome.DocumentRegistered(
                AutofillDocumentRegistered(
                    tabId = AutofillFixtures.tabId,
                    documentToken = AutofillFixtures.documentToken,
                    origin = AutofillOrigin("https", "example.com", 443),
                ),
            ),
            outcome,
        )
        assertEquals(emptyList<String>(), fixture.transport.messages())
        assertEquals(
            listOf("entry-1"),
            fixture.bridge.credentialCandidates(AutofillFixtures.tabId).getOrNull()?.map { it.id },
        )
    }

    @Test fun `insecure or malformed page origins never register a document`() = runTest {
        val fixture = Fixture()
        for (url in listOf(
            "http://example.com/login",
            "file:///sdcard/login.html",
            "https://user:secret@example.com/login",
            "",
        )) {
            val result = fixture.bridge.handleInbound(
                AutofillFixtures.documentReady(),
                AutofillFixtures.context(pageUrl = url),
            )
            assertEquals("url=$url", AutofillError.ORIGIN_NOT_ELIGIBLE, result.errorOrNull())
        }
        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.credentialCandidates(AutofillFixtures.tabId).errorOrNull(),
        )
        val rejected = fixture.transport.messages()
        assertEquals(4, rejected.size)
        assertTrue(rejected.all { it.contains("\"type\":\"rejected\"") })
        assertTrue(rejected.none { it.contains("example.com") })
    }

    @Test fun `subframe senders are always rejected`() = runTest {
        val fixture = Fixture()
        val subframe = AutofillFixtures.context(isTopLevel = false)
        assertEquals(
            AutofillError.FRAME_NOT_TOP_LEVEL,
            fixture.bridge.handleInbound(AutofillFixtures.documentReady(), subframe).errorOrNull(),
        )
        assertEquals(
            AutofillError.FRAME_NOT_TOP_LEVEL,
            fixture.bridge.handleInbound(AutofillFixtures.formDetected(), subframe).errorOrNull(),
        )
        assertEquals(
            AutofillError.FRAME_NOT_TOP_LEVEL,
            fixture.bridge.handleInbound(AutofillFixtures.fillAcknowledged(requestId = "req-1"), subframe).errorOrNull(),
        )
    }

    @Test fun `form detection before a handshake is refused and reports only a fixed token`() = runTest {
        val fixture = Fixture()
        val result = fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        assertEquals(AutofillError.NO_ACTIVE_DOCUMENT, result.errorOrNull())
        val rejection = fixture.transport.lastMessage()
        assertEquals(
            """{"protocol":"hyperdm-autofill","v":1,"type":"rejected","reason":"NO_ACTIVE_DOCUMENT"}""",
            rejection,
        )
        assertFalse(rejection.contains("example.com"))
        assertFalse(rejection.contains(AutofillFixtures.PASSWORD))
    }

    @Test fun `invalid bridge messages are rejected with fixed tokens and never throw`() = runTest {
        val fixture = Fixture()
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        val garbage = listOf(
            "" to AutofillError.MALFORMED_JSON,
            "{" to AutofillError.MALFORMED_JSON,
            "[]" to AutofillError.INVALID_ENVELOPE,
            """{"protocol":"other","v":1,"type":"documentReady","documentToken":"${AutofillFixtures.documentToken}"}""" to AutofillError.UNSUPPORTED_PROTOCOL,
            """{"protocol":"hyperdm-autofill","v":9,"type":"documentReady","documentToken":"${AutofillFixtures.documentToken}"}""" to AutofillError.UNSUPPORTED_VERSION,
            """{"protocol":"hyperdm-autofill","v":1,"type":"grantAccess","documentToken":"${AutofillFixtures.documentToken}"}""" to AutofillError.UNKNOWN_TYPE,
            AutofillFixtures.documentReady("short") to AutofillError.INVALID_TOKEN,
            AutofillFixtures.formDetected(
                formsJson = """[{"formId":"fm1","fields":[{"fieldId":"af1","kind":"pin"}]}]""",
            ) to AutofillError.INVALID_FIELD_KIND,
        )
        for ((raw, expected) in garbage) {
            val result = fixture.bridge.handleInbound(raw, context)
            assertEquals("raw=$raw", expected, result.errorOrNull())
        }
        // The valid handshake is still active; rejections did not disturb document state.
        assertTrue(fixture.bridge.credentialCandidates(AutofillFixtures.tabId).isSuccess)
        // Every rejection posted to the page is a fixed-token message with no page data.
        val rejected = fixture.transport.messagesOfType("rejected")
        assertEquals(garbage.size, rejected.size)
        val shape = Regex("""^\{"protocol":"hyperdm-autofill","v":1,"type":"rejected","reason":"[A-Z_]+"\}$""")
        for (message in rejected) {
            assertTrue("message=$message", shape.matches(message))
            assertFalse(message.contains("example.com"))
            assertFalse(message.contains(AutofillFixtures.PASSWORD))
        }
    }

    @Test fun `invalid tab ids are rejected before any parsing`() = runTest {
        val fixture = Fixture()
        for (tabId in listOf("", " ", "tab\n1", "t".repeat(AutofillProtocol.MAX_TAB_ID_CHARS + 1))) {
            val result = fixture.bridge.handleInbound(
                AutofillFixtures.documentReady(),
                AutofillFixtures.context(tabId = tabId),
            )
            assertEquals("tab=$tabId", AutofillError.INVALID_TOKEN, result.errorOrNull())
        }
        assertEquals(
            AutofillError.INVALID_TOKEN,
            fixture.bridge.fill("", AutofillFixtures.documentToken, "entry-1").errorOrNull(),
        )
        assertEquals(
            AutofillError.INVALID_TOKEN,
            fixture.bridge.credentialCandidates("tab\u0000").errorOrNull(),
        )
        assertEquals(emptyList<String>(), fixture.transport.messages())
    }

    @Test fun `form detection from a stale document token is rejected`() = runTest {
        val fixture = Fixture()
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        val staleToken = "doc-ZZZZZZZZZZZZZZZZZZZZZZZZ"
        val result = fixture.bridge.handleInbound(AutofillFixtures.formDetected(token = staleToken), context)
        assertEquals(AutofillError.DOCUMENT_MISMATCH, result.errorOrNull())
    }

    @Test fun `form detection after the native page origin changed is rejected`() = runTest {
        val fixture = Fixture()
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        val otherHost = AutofillFixtures.context(pageUrl = "https://other.example.com/login")
        assertEquals(
            AutofillError.DOCUMENT_MISMATCH,
            fixture.bridge.handleInbound(AutofillFixtures.formDetected(), otherHost).errorOrNull(),
        )
        val otherPort = AutofillFixtures.context(pageUrl = "https://example.com:8443/login")
        assertEquals(
            AutofillError.DOCUMENT_MISMATCH,
            fixture.bridge.handleInbound(AutofillFixtures.formDetected(), otherPort).errorOrNull(),
        )
        // The untouched tab document still accepts its own detection.
        assertTrue(fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context).isSuccess)
    }

    @Test fun `the same document token cannot claim a second origin`() = runTest {
        val fixture = Fixture()
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        val moved = AutofillFixtures.context(pageUrl = "https://evil.example/login")
        assertEquals(
            AutofillError.DOCUMENT_MISMATCH,
            fixture.bridge.handleInbound(AutofillFixtures.documentReady(), moved).errorOrNull(),
        )
        // The original document stays active and usable.
        assertTrue(fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context).isSuccess)
    }

    @Test fun `a repeated handshake for the same document resets detected forms`() = runTest {
        val fixture = Fixture()
        assertTrue(fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context).isSuccess)
        assertTrue(fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context).isSuccess)
        assertTrue(fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context).isSuccess)
        // A fresh handshake drops the previous form report until the script reports forms again.
        assertEquals(
            AutofillError.NO_FILL_TARGETS,
            fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "entry-1").errorOrNull(),
        )
    }

    @Test fun `form detection offers only same-origin vault entries in a stable order`() = runTest {
        val entries = listOf(
            AutofillFixtures.entry(id = "e-exact", site = "https://example.com"),
            AutofillFixtures.entry(id = "e-bare", site = "example.com"),
            AutofillFixtures.entry(id = "e-bare-default-port", site = "example.com:443"),
            AutofillFixtures.entry(id = "e-sub", site = "https://login.example.com"),
            AutofillFixtures.entry(id = "e-www", site = "https://www.example.com"),
            AutofillFixtures.entry(id = "e-port", site = "https://example.com:8443"),
            AutofillFixtures.entry(id = "e-http", site = "http://example.com"),
            AutofillFixtures.entry(id = "e-other", site = "https://example.org"),
            AutofillFixtures.entry(id = "e-empty", site = "https://example.com", username = "", password = ""),
            AutofillFixtures.entry(id = "e-user-only", site = "https://example.com", password = ""),
        )
        val fixture = Fixture(entries = entries)
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        val outcome = fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context).getOrNull()
            as? AutofillInboundOutcome.FormDetection ?: error("expected a form detection outcome")
        assertEquals(AutofillFixtures.tabId, outcome.detection.tabId)
        assertEquals(AutofillOrigin("https", "example.com", 443), outcome.detection.origin)
        assertEquals(
            listOf("e-bare", "e-bare-default-port", "e-exact", "e-user-only"),
            outcome.detection.candidates.map { it.id },
        )
        assertEquals(
            listOf("e-bare", "e-bare-default-port", "e-exact", "e-user-only"),
            fixture.bridge.credentialCandidates(AutofillFixtures.tabId).getOrNull()?.map { it.id },
        )
    }

    @Test fun `vault lookup failure is contained as an internal error token`() = runTest {
        val fixture = Fixture()
        fixture.vault.failMatching = true
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        val result = fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        assertEquals(AutofillError.INTERNAL_ERROR, result.errorOrNull())
    }

    @Test fun `fill writes username and current password but never newPassword`() = runTest {
        val fixture = Fixture()
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        val forms = """[{"formId":"fm1","fields":[{"fieldId":"af1","kind":"username"},""" +
            """{"fieldId":"af2","kind":"password"},{"fieldId":"af3","kind":"newPassword"}]}]"""
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(formsJson = forms), context)

        val outcome = fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "entry-1")
            .getOrNull() ?: error("expected fill success")
        assertEquals("req-1", outcome.requestId)
        assertEquals(AutofillFixtures.tabId, outcome.tabId)
        assertEquals(AutofillFixtures.documentToken, outcome.documentToken)
        assertEquals(AutofillOrigin("https", "example.com", 443), outcome.origin)
        assertEquals("entry-1", outcome.entryId)
        assertEquals(listOf(AutofillFieldKind.USERNAME, AutofillFieldKind.PASSWORD), outcome.filledKinds)

        val wire = fixture.transport.messagesOfType("fill").single()
        val payload = AutofillJson.parse(wire).getOrNull() as? Map<*, *> ?: error("expected object")
        assertEquals("hyperdm-autofill", payload["protocol"])
        assertEquals(1L, payload["v"])
        assertEquals("req-1", payload["requestId"])
        assertEquals(AutofillFixtures.documentToken, payload["documentToken"])
        val fields = payload["fields"] as List<*>
        assertEquals(2, fields.size)
        assertEquals(mapOf("fieldId" to "af1", "value" to AutofillFixtures.USERNAME), fields[0])
        assertEquals(mapOf("fieldId" to "af2", "value" to AutofillFixtures.PASSWORD), fields[1])
        // The newPassword field id never appears in the fill payload.
        assertFalse(wire.contains("af3"))
        // Usage was recorded for the real entry.
        assertEquals(listOf("entry-1" to Fixture.FIXED_CLOCK), fixture.vault.usedMarks)

        val ack = fixture.bridge.handleInbound(
            AutofillFixtures.fillAcknowledged(requestId = "req-1", filled = 2, skipped = 0),
            context,
        ).getOrNull() as? AutofillInboundOutcome.FillAcknowledged ?: error("expected ack success")
        assertEquals(2, ack.filled)
        assertEquals(0, ack.skipped)
        // The acknowledgement settles the pending request exactly once.
        assertEquals(
            AutofillError.UNKNOWN_REQUEST,
            fixture.bridge.handleInbound(AutofillFixtures.fillAcknowledged(requestId = "req-1"), context).errorOrNull(),
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `fill outcome and events never expose credential values or page urls`() = runTest {
        val fixture = Fixture()
        val events = mutableListOf<AutofillEvent>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.bridge.events.collect { events += it }
        }
        runCurrent()
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        val outcome = fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "entry-1")
            .getOrNull() ?: error("expected fill success")
        fixture.bridge.handleInbound(AutofillFixtures.fillAcknowledged(requestId = "req-1"), context)
        job.cancel()

        val rendered = buildString {
            append(outcome.toString())
            events.forEach { append(it.toString()) }
            append(fixture.bridge.credentialCandidates(AutofillFixtures.tabId).toString())
        }
        assertFalse(rendered.contains(AutofillFixtures.PASSWORD))
        assertFalse(rendered.contains(AutofillFixtures.USERNAME))
        assertFalse(rendered.contains("/login"))
        assertFalse(rendered.contains("next="))
        assertEquals(3, events.size)
        assertTrue(events[0] is AutofillEvent.FormDetected)
        assertTrue(events[1] is AutofillEvent.FillDispatched)
        assertTrue(events[2] is AutofillEvent.FillAcknowledged)
    }

    @Test fun `a cross-origin entry can never be filled even if requested directly`() = runTest {
        val entries = listOf(
            AutofillFixtures.entry(id = "e-exact", site = "https://example.com"),
            AutofillFixtures.entry(id = "e-sub", site = "https://login.example.com"),
            AutofillFixtures.entry(id = "e-www", site = "https://www.example.com"),
            AutofillFixtures.entry(id = "e-parent", site = "example.org"),
            AutofillFixtures.entry(id = "e-port", site = "https://example.com:8443"),
            AutofillFixtures.entry(id = "e-http", site = "http://example.com"),
        )
        val fixture = Fixture(entries = entries, requestIds = listOf("req-1", "req-2", "req-3", "req-4"))
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        for (entryId in listOf("e-sub", "e-www", "e-parent", "e-port", "e-http")) {
            val result = fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, entryId)
            assertEquals("entry=$entryId", AutofillError.ORIGIN_MISMATCH, result.errorOrNull())
        }
        assertEquals(
            AutofillError.ENTRY_NOT_FOUND,
            fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "missing").errorOrNull(),
        )
        assertTrue(fixture.transport.messagesOfType("fill").isEmpty())
        // The exact-origin entry still fills.
        assertTrue(fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "e-exact").isSuccess)
        assertEquals(1, fixture.transport.messagesOfType("fill").size)
    }

    @Test fun `fill requires the active document token and an active document`() = runTest {
        val fixture = Fixture()
        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "entry-1").errorOrNull(),
        )
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        val wrongToken = "doc-ZZZZZZZZZZZZZZZZZZZZZZZZ"
        assertEquals(
            AutofillError.DOCUMENT_MISMATCH,
            fixture.bridge.fill(AutofillFixtures.tabId, wrongToken, "entry-1").errorOrNull(),
        )
        assertEquals(
            AutofillError.INVALID_TOKEN,
            fixture.bridge.fill(AutofillFixtures.tabId, "short", "entry-1").errorOrNull(),
        )
        assertEquals(
            AutofillError.INVALID_TOKEN,
            fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "").errorOrNull(),
        )
        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.fill("tab-other", AutofillFixtures.documentToken, "entry-1").errorOrNull(),
        )
        assertTrue(fixture.transport.messagesOfType("fill").isEmpty())
    }

    @Test fun `fill refuses when there is no eligible target field`() = runTest {
        // Only a new-password field: never filled with a saved credential.
        val newPassword = Fixture()
        newPassword.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        newPassword.bridge.handleInbound(
            AutofillFixtures.formDetected(
                formsJson = """[{"formId":"fm1","fields":[{"fieldId":"af1","kind":"newPassword"}]}]""",
            ),
            context,
        )
        assertEquals(
            AutofillError.NO_FILL_TARGETS,
            newPassword.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "entry-1").errorOrNull(),
        )
        assertTrue(newPassword.transport.messagesOfType("fill").isEmpty())

        // A password field but the entry stores no password.
        val emptyPassword = Fixture(entries = listOf(AutofillFixtures.entry(id = "e-nopass", password = "")))
        emptyPassword.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        emptyPassword.bridge.handleInbound(
            AutofillFixtures.formDetected(
                formsJson = """[{"formId":"fm1","fields":[{"fieldId":"af1","kind":"password"}]}]""",
            ),
            context,
        )
        assertEquals(
            AutofillError.NO_FILL_TARGETS,
            emptyPassword.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "e-nopass").errorOrNull(),
        )
        assertTrue(emptyPassword.transport.messagesOfType("fill").isEmpty())

        // A username-only entry fills the username field only.
        val usernameOnly = Fixture(entries = listOf(AutofillFixtures.entry(id = "e-user", password = "")))
        usernameOnly.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        usernameOnly.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        val outcome = usernameOnly.bridge
            .fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "e-user")
            .getOrNull() ?: error("expected username fill")
        assertEquals(listOf(AutofillFieldKind.USERNAME), outcome.filledKinds)
        assertFalse(usernameOnly.transport.messagesOfType("fill").single().contains("\"af2\""))
    }

    @Test fun `fill is bounded to the maximum fill field count`() = runTest {
        val fields = (1..AutofillProtocol.MAX_FILL_FIELDS + 4).joinToString(",", "[", "]") {
            """{"fieldId":"af$it","kind":"password"}"""
        }
        val fixture = Fixture(entries = listOf(AutofillFixtures.entry(id = "e-exact", site = "https://example.com")))
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(
            AutofillFixtures.formDetected(formsJson = """[{"formId":"fm1","fields":$fields}]"""),
            context,
        )
        val outcome = fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "e-exact")
            .getOrNull() ?: error("expected fill success")
        assertEquals(AutofillProtocol.MAX_FILL_FIELDS, outcome.filledKinds.size)
        val wire = fixture.transport.messagesOfType("fill").single()
        val parsed = AutofillJson.parse(wire).getOrNull() as? Map<*, *> ?: error("expected object")
        assertEquals(AutofillProtocol.MAX_FILL_FIELDS, (parsed["fields"] as List<*>).size)
    }

    @Test fun `oversized stored credentials are refused before dispatch`() = runTest {
        val fixture = Fixture(
            entries = listOf(
                AutofillFixtures.entry(
                    id = "e-long",
                    password = "p".repeat(AutofillProtocol.MAX_PASSWORD_CHARS + 1),
                ),
            ),
        )
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        assertEquals(
            AutofillError.INVALID_VALUE,
            fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "e-long").errorOrNull(),
        )
        assertTrue(fixture.transport.messagesOfType("fill").isEmpty())
    }

    @Test fun `navigation drops the document and pending fills`() = runTest {
        val fixture = Fixture(requestIds = listOf("req-1", "req-2"))
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        assertTrue(fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "entry-1").isSuccess)

        fixture.bridge.onNavigationStarted(AutofillFixtures.tabId)

        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.credentialCandidates(AutofillFixtures.tabId).errorOrNull(),
        )
        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "entry-1").errorOrNull(),
        )
        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context).errorOrNull(),
        )
        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.handleInbound(AutofillFixtures.fillAcknowledged(requestId = "req-1"), context).errorOrNull(),
        )
        assertEquals(1, fixture.transport.messagesOfType("fill").size)
    }

    @Test fun `new document handshake replaces the old document and clears its pending fills`() = runTest {
        val fixture = Fixture(requestIds = listOf("req-1", "req-2"))
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        assertTrue(fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "entry-1").isSuccess)

        val nextToken = "doc-NEXTNEXTNEXTNEXTNEXTNEXT"
        assertTrue(fixture.bridge.handleInbound(AutofillFixtures.documentReady(nextToken), context).isSuccess)

        // The previous document can no longer acknowledge its fill or fill again.
        assertEquals(
            AutofillError.DOCUMENT_MISMATCH,
            fixture.bridge.handleInbound(AutofillFixtures.fillAcknowledged(requestId = "req-1"), context).errorOrNull(),
        )
        assertEquals(
            AutofillError.DOCUMENT_MISMATCH,
            fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "entry-1").errorOrNull(),
        )
        // The new document cannot settle a request issued to the previous document.
        assertEquals(
            AutofillError.UNKNOWN_REQUEST,
            fixture.bridge.handleInbound(
                AutofillFixtures.fillAcknowledged(token = nextToken, requestId = "req-1"),
                context,
            ).errorOrNull(),
        )
        // The new document must report its own forms before it can be filled.
        assertEquals(
            AutofillError.NO_FILL_TARGETS,
            fixture.bridge.fill(AutofillFixtures.tabId, nextToken, "entry-1").errorOrNull(),
        )
    }

    @Test fun `tab close forgets the document`() = runTest {
        val fixture = Fixture()
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.onTabClosed(AutofillFixtures.tabId)
        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.credentialCandidates(AutofillFixtures.tabId).errorOrNull(),
        )
        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context).errorOrNull(),
        )
    }

    @Test fun `clear drops every tracked document`() = runTest {
        val fixture = Fixture()
        fixture.bridge.handleInbound(
            AutofillFixtures.documentReady(),
            AutofillFixtures.context(tabId = "tab-1"),
        )
        fixture.bridge.handleInbound(
            AutofillFixtures.documentReady(),
            AutofillFixtures.context(tabId = "tab-2"),
        )
        fixture.bridge.clear()
        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.credentialCandidates("tab-1").errorOrNull(),
        )
        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.credentialCandidates("tab-2").errorOrNull(),
        )
    }

    @Test fun `transport delivery failure is reported and leaves no pending fill`() = runTest {
        val fixture = Fixture(requestIds = listOf("req-1", "req-2"))
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        fixture.transport.failNext = true
        assertEquals(
            AutofillError.DELIVERY_FAILED,
            fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "entry-1").errorOrNull(),
        )
        assertEquals(
            AutofillError.UNKNOWN_REQUEST,
            fixture.bridge.handleInbound(AutofillFixtures.fillAcknowledged(requestId = "req-1"), context).errorOrNull(),
        )
        assertTrue(fixture.vault.usedMarks.isEmpty())
    }

    @Test fun `a throwing transport never escapes as an exception`() = runTest {
        val fixture = Fixture(requestIds = listOf("req-1", "req-2"))
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        fixture.transport.throwNext = true
        assertEquals(
            AutofillError.DELIVERY_FAILED,
            fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "entry-1").errorOrNull(),
        )
        // A throwing rejection path is also contained.
        fixture.transport.throwNext = true
        assertEquals(
            AutofillError.MALFORMED_JSON,
            fixture.bridge.handleInbound("not json", context).errorOrNull(),
        )
    }

    @Test fun `acknowledgement for another tab or token cannot settle this tab's fill`() = runTest {
        val fixture = Fixture(requestIds = listOf("req-1", "req-2"))
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        assertTrue(fixture.bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "entry-1").isSuccess)
        val otherTab = AutofillFixtures.context(tabId = "tab-2")
        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.handleInbound(AutofillFixtures.fillAcknowledged(requestId = "req-1"), otherTab).errorOrNull(),
        )
        val wrongToken = AutofillFixtures.fillAcknowledged(
            token = "doc-ZZZZZZZZZZZZZZZZZZZZZZZZ",
            requestId = "req-1",
        )
        assertEquals(AutofillError.DOCUMENT_MISMATCH, fixture.bridge.handleInbound(wrongToken, context).errorOrNull())
        // The genuine acknowledgement still settles the request.
        assertTrue(fixture.bridge.handleInbound(AutofillFixtures.fillAcknowledged(requestId = "req-1"), context).isSuccess)
    }

    @Test fun `tracked tabs are bounded to the configured maximum`() = runTest {
        val bridge = AutofillBridge(
            vault = FakeVault(emptyList()),
            transport = RecordingTransport(),
            maxTrackedTabs = 2,
        )
        for (index in 1..5) {
            assertTrue(
                bridge.handleInbound(
                    AutofillFixtures.documentReady(),
                    AutofillFixtures.context(tabId = "tab-$index"),
                ).isSuccess,
            )
        }
        // Only the two most recently handshaked tabs remain tracked.
        for (evicted in 1..3) {
            assertEquals(
                AutofillError.NO_ACTIVE_DOCUMENT,
                bridge.credentialCandidates("tab-$evicted").errorOrNull(),
            )
        }
        assertTrue(bridge.credentialCandidates("tab-4").isSuccess)
        assertTrue(bridge.credentialCandidates("tab-5").isSuccess)
    }

    @Test fun `tracked pending fills are bounded to the configured maximum`() = runTest {
        var counter = 0
        val bridge = AutofillBridge(
            vault = FakeVault(listOf(AutofillFixtures.entry())),
            transport = RecordingTransport(),
            requestIdSource = { "req-${++counter}" },
            maxPendingFills = 2,
        )
        bridge.handleInbound(AutofillFixtures.documentReady(), context)
        bridge.handleInbound(AutofillFixtures.formDetected(), context)
        // Three unacknowledged fills with a two-entry pending cap: the eldest is evicted.
        for (expectedRequestId in listOf("req-1", "req-2", "req-3")) {
            val outcome = bridge.fill(AutofillFixtures.tabId, AutofillFixtures.documentToken, "entry-1")
                .getOrNull() ?: error("expected fill success")
            assertEquals(expectedRequestId, outcome.requestId)
        }
        assertEquals(
            AutofillError.UNKNOWN_REQUEST,
            bridge.handleInbound(AutofillFixtures.fillAcknowledged(requestId = "req-1"), context).errorOrNull(),
        )
        assertTrue(bridge.handleInbound(AutofillFixtures.fillAcknowledged(requestId = "req-2"), context).isSuccess)
        assertTrue(bridge.handleInbound(AutofillFixtures.fillAcknowledged(requestId = "req-3"), context).isSuccess)
    }

    @Test fun `bridge rejects impossible constructor bounds`() {
        val vault = FakeVault()
        val transport = RecordingTransport()
        val tabsError = runCatching {
            AutofillBridge(vault = vault, transport = transport, maxTrackedTabs = 0)
        }.exceptionOrNull()
        assertTrue(tabsError is IllegalArgumentException)
        val fillsError = runCatching {
            AutofillBridge(vault = vault, transport = transport, maxPendingFills = 0)
        }.exceptionOrNull()
        assertTrue(fillsError is IllegalArgumentException)
    }

    @Test fun `candidate lookup before any handshake is refused`() = runTest {
        val fixture = Fixture()
        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.credentialCandidates(AutofillFixtures.tabId).errorOrNull(),
        )
    }
}
