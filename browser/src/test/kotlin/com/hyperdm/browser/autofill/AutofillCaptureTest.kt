package com.hyperdm.browser.autofill

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Form-submission capture (W13-07 bridge contract consumed by the W13-08 save/update prompt):
 * only a login form the active HTTPS document already reported may hand typed credentials to the
 * app layer, and only through [AutofillBridge.captures], never through events or wire messages.
 */
class AutofillCaptureTest {

    private class Fixture(entries: List<com.hyperdm.core.vault.VaultEntry> = listOf(AutofillFixtures.entry())) {
        val vault = FakeVault(entries)
        val transport = RecordingTransport()
        val bridge = AutofillBridge(vault = vault, transport = transport)
    }

    private val context = AutofillFixtures.context()

    private fun formSubmitted(
        token: String = AutofillFixtures.documentToken,
        formId: String = "fm1",
        username: String = AutofillFixtures.USERNAME,
        password: String = AutofillFixtures.PASSWORD,
    ): String =
        """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"formSubmitted",""" +
            """"documentToken":"$token","formId":"$formId","username":"$username","password":"$password"}"""

    private fun newPasswordSubmitted(
        token: String = AutofillFixtures.documentToken,
        formId: String = "fm1",
        username: String = AutofillFixtures.USERNAME,
        password: String = AutofillFixtures.PASSWORD,
    ): String =
        """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"newPasswordSubmitted",""" +
            """"documentToken":"$token","formId":"$formId","username":"$username","password":"$password"}"""

    private val signupForms = """[{"formId":"fm1","fields":[{"fieldId":"af1","kind":"username"},""" +
        """{"fieldId":"af2","kind":"password"},{"fieldId":"af3","kind":"newPassword"}]}]"""

    private val changePasswordForms = """[{"formId":"fm1","fields":[{"fieldId":"af1","kind":"username"},""" +
        """{"fieldId":"af2","kind":"newPassword"},{"fieldId":"af3","kind":"newPassword"}]}]"""

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `login form submission captures the typed credential for the exact origin`() = runTest {
        val fixture = Fixture()
        val captures = mutableListOf<AutofillCapture>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.bridge.captures.collect { captures += it }
        }
        runCurrent()
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        val outcome = fixture.bridge.handleInbound(formSubmitted(), context).getOrNull()
            ?: error("expected capture success")
        job.cancel()

        val captured = outcome as? AutofillInboundOutcome.CredentialCaptured
            ?: error("expected CredentialCaptured, got $outcome")
        assertEquals(AutofillFixtures.tabId, captured.tabId)
        assertEquals(AutofillOrigin("https", "example.com", 443), captured.origin)
        assertEquals("fm1", captured.formId)
        assertEquals(1, captures.size)
        val capture = captures.single()
        assertEquals(AutofillFixtures.tabId, capture.tabId)
        assertEquals(AutofillOrigin("https", "example.com", 443), capture.origin)
        assertEquals(AutofillFixtures.USERNAME, capture.username)
        assertEquals(AutofillFixtures.PASSWORD, capture.revealPassword())
        assertTrue(capture.hasPassword)
        // Redaction: the outcome, capture and its string form never expose the secret.
        assertFalse(captured.toString().contains(AutofillFixtures.USERNAME))
        assertFalse(captured.toString().contains(AutofillFixtures.PASSWORD))
        assertFalse(capture.toString().contains(AutofillFixtures.USERNAME))
        assertFalse(capture.toString().contains(AutofillFixtures.PASSWORD))
        // The bridge never echoes a capture back over the wire.
        assertTrue(fixture.transport.messagesOfType("formSubmitted").isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `signup form accepts only the new-password submission path`() = runTest {
        val fixture = Fixture()
        val captures = mutableListOf<AutofillCapture>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.bridge.captures.collect { captures += it }
        }
        runCurrent()
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(formsJson = signupForms), context)
        // A signup form is not a login form: the login capture message is refused.
        val refused = fixture.bridge.handleInbound(formSubmitted(), context)
        assertEquals(AutofillError.CAPTURE_NOT_ELIGIBLE, refused.errorOrNull())
        assertTrue(captures.isEmpty())

        // The page-side new-password capture (W13-12) is the only accepted source.
        val outcome = fixture.bridge.handleInbound(newPasswordSubmitted(), context).getOrNull()
            ?: error("expected new-password capture success")
        job.cancel()
        val captured = outcome as? AutofillInboundOutcome.CredentialCaptured
            ?: error("expected CredentialCaptured, got $outcome")
        assertEquals(AutofillCaptureKind.NEW_PASSWORD, captured.kind)
        assertEquals("fm1", captured.formId)
        assertEquals(AutofillOrigin("https", "example.com", 443), captured.origin)
        assertEquals(1, captures.size)
        val capture = captures.single()
        assertEquals(AutofillCaptureKind.NEW_PASSWORD, capture.kind)
        assertEquals(AutofillFixtures.USERNAME, capture.username)
        assertEquals(AutofillFixtures.PASSWORD, capture.revealPassword())
        assertTrue(capture.hasPassword)
        // Redaction: the outcome, capture and its string form never expose the secret.
        assertFalse(captured.toString().contains(AutofillFixtures.USERNAME))
        assertFalse(captured.toString().contains(AutofillFixtures.PASSWORD))
        assertFalse(capture.toString().contains(AutofillFixtures.USERNAME))
        assertFalse(capture.toString().contains(AutofillFixtures.PASSWORD))
        // The bridge never echoes a capture back over the wire.
        assertTrue(fixture.transport.messagesOfType("newPasswordSubmitted").isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `change-password form with two newPassword fields is captured`() = runTest {
        val fixture = Fixture()
        val captures = mutableListOf<AutofillCapture>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.bridge.captures.collect { captures += it }
        }
        runCurrent()
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(formsJson = changePasswordForms), context)
        val outcome = fixture.bridge.handleInbound(newPasswordSubmitted(), context).getOrNull()
            ?: error("expected change-password capture success")
        job.cancel()
        assertEquals(
            AutofillCaptureKind.NEW_PASSWORD,
            (outcome as AutofillInboundOutcome.CredentialCaptured).kind,
        )
        assertEquals(1, captures.size)
        assertEquals(AutofillFixtures.PASSWORD, captures.single().revealPassword())
        assertEquals(AutofillCaptureKind.NEW_PASSWORD, captures.single().kind)
    }

    @Test fun `login form refuses the new-password capture message`() = runTest {
        val fixture = Fixture()
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        assertEquals(
            AutofillError.CAPTURE_NOT_ELIGIBLE,
            fixture.bridge.handleInbound(newPasswordSubmitted(), context).errorOrNull(),
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `new-password capture enforces the same document, origin and token gates`() = runTest {
        val fixture = Fixture()
        val captures = mutableListOf<AutofillCapture>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.bridge.captures.collect { captures += it }
        }
        runCurrent()
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(formsJson = signupForms), context)
        assertEquals(
            AutofillError.DOCUMENT_MISMATCH,
            fixture.bridge.handleInbound(
                newPasswordSubmitted(token = "doc-OTHERTOKEN12345678901234"),
                context,
            ).errorOrNull(),
        )
        assertEquals(
            AutofillError.UNKNOWN_FORM,
            fixture.bridge.handleInbound(newPasswordSubmitted(formId = "fm9"), context).errorOrNull(),
        )
        assertEquals(
            AutofillError.FRAME_NOT_TOP_LEVEL,
            fixture.bridge.handleInbound(
                newPasswordSubmitted(),
                AutofillFixtures.context(isTopLevel = false),
            ).errorOrNull(),
        )
        val insecure = AutofillFixtures.context(pageUrl = "http://example.com/signup")
        assertEquals(
            AutofillError.ORIGIN_NOT_ELIGIBLE,
            fixture.bridge.handleInbound(newPasswordSubmitted(), insecure).errorOrNull(),
        )
        assertEquals(
            AutofillError.INVALID_VALUE,
            fixture.bridge.handleInbound(newPasswordSubmitted(password = ""), context).errorOrNull(),
        )
        fixture.bridge.onNavigationStarted(AutofillFixtures.tabId)
        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.handleInbound(newPasswordSubmitted(), context).errorOrNull(),
        )
        job.cancel()
        assertTrue(captures.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `submission is refused for unreported forms, stale tokens, subframes and after navigation`() = runTest {
        val fixture = Fixture()
        val captures = mutableListOf<AutofillCapture>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.bridge.captures.collect { captures += it }
        }
        runCurrent()

        // No handshake yet.
        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.handleInbound(formSubmitted(), context).errorOrNull(),
        )
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        // Handshake without a reported form.
        assertEquals(
            AutofillError.UNKNOWN_FORM,
            fixture.bridge.handleInbound(formSubmitted(), context).errorOrNull(),
        )
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        // Wrong document token.
        assertEquals(
            AutofillError.DOCUMENT_MISMATCH,
            fixture.bridge.handleInbound(formSubmitted(token = "doc-OTHERTOKEN12345678901234"), context)
                .errorOrNull(),
        )
        // Unknown form id on the active document.
        assertEquals(
            AutofillError.UNKNOWN_FORM,
            fixture.bridge.handleInbound(formSubmitted(formId = "fm9"), context).errorOrNull(),
        )
        // Subframe sender.
        assertEquals(
            AutofillError.FRAME_NOT_TOP_LEVEL,
            fixture.bridge.handleInbound(
                formSubmitted(),
                AutofillFixtures.context(isTopLevel = false),
            ).errorOrNull(),
        )
        // Navigation drops the active document.
        fixture.bridge.onNavigationStarted(AutofillFixtures.tabId)
        assertEquals(
            AutofillError.NO_ACTIVE_DOCUMENT,
            fixture.bridge.handleInbound(formSubmitted(), context).errorOrNull(),
        )
        job.cancel()
        assertTrue(captures.isEmpty())
    }

    @Test fun `malformed credential values are rejected without touching the vault`() = runTest {
        val fixture = Fixture()
        fixture.bridge.handleInbound(AutofillFixtures.documentReady(), context)
        fixture.bridge.handleInbound(AutofillFixtures.formDetected(), context)
        assertEquals(
            AutofillError.INVALID_VALUE,
            fixture.bridge.handleInbound(formSubmitted(password = ""), context).errorOrNull(),
        )
        assertEquals(
            AutofillError.INVALID_VALUE,
            fixture.bridge.handleInbound(
                formSubmitted(password = "x".repeat(AutofillProtocol.MAX_PASSWORD_CHARS + 1)),
                context,
            ).errorOrNull(),
        )
        assertEquals(
            AutofillError.INVALID_ENVELOPE,
            fixture.bridge.handleInbound(
                """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"formSubmitted",""" +
                    """"documentToken":"${AutofillFixtures.documentToken}","formId":"fm1","password":"x"}""",
                context,
            ).errorOrNull(),
        )
        // A malformed message still never throws and only reports a fixed token.
        val last = fixture.transport.lastMessage()
        assertNotNull(last)
        assertTrue(last.contains("\"type\":\"rejected\""))
        assertFalse(last.contains("example.com"))
        assertTrue(fixture.vault.usedMarks.isEmpty())
    }
}
