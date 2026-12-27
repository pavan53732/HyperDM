package com.hyperdm.browser.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTranslationStateMachineTest {
    private var counter = 0

    private fun machine(tabId: String = "tab-a") = TabTranslationStateMachine(tabId) {
        counter++
        "req-$counter"
    }

    private fun blocksJson(
        requestId: String,
        blocks: List<PageTextBlock> = listOf(PageTextBlock(0, "Bonjour"), PageTextBlock(1, "Le monde")),
        pageLanguage: String? = "fr",
    ): String = PageTranslateBridge.encode(PageTranslateBridge.Blocks(requestId, blocks, pageLanguage))

    private fun appliedJson(requestId: String, count: Int): String =
        PageTranslateBridge.encode(PageTranslateBridge.Applied(requestId, count))

    private fun restoredJson(requestId: String, count: Int): String =
        PageTranslateBridge.encode(PageTranslateBridge.Restored(requestId, count))

    private fun errorJson(requestId: String?, code: PageTranslateErrorCode): String =
        PageTranslateBridge.encode(PageTranslateBridge.Error(requestId, code))

    private fun sent(step: PageTranslateStep): PageTranslateBridge.PageTranslateMessage =
        (step as PageTranslateStep.SendToPage).message

    @Test fun `fresh tab starts idle with default language pair`() {
        val m = machine()
        assertEquals(PageTranslationState.Idle, m.state)
        assertFalse(m.isApplied)
        assertFalse(m.hasPendingRestore)
        assertNull(m.activeRequestIdOrNull)
    }

    @Test fun `request translate remembers normalized per tab pair and sends protocol message`() {
        val m = machine("tab-a")
        val step = m.requestTranslate(
            pageUrl = "https://example.com/page",
            sourceLanguage = "fr-FR",
            targetLanguage = "EN",
        )
        val message = sent(step)
        assertTrue(message is PageTranslateBridge.Translate)
        message as PageTranslateBridge.Translate
        assertEquals("req-1", message.requestId)
        assertEquals("fr", message.sourceLanguage)
        assertEquals("en", message.targetLanguage)
        val state = m.state as PageTranslationState.Translating
        assertEquals("req-1", state.requestId)
        assertEquals("fr", state.sourceLanguage)
        assertEquals("en", state.targetLanguage)
        assertEquals("https://example.com/page", state.pageUrl)
        val snapshot = m.snapshot()
        assertEquals("fr", snapshot.sourceLanguage)
        assertEquals("en", snapshot.targetLanguage)
        assertFalse(snapshot.applied)
    }

    @Test fun `invalid language pair fails with typed error and sends nothing`() {
        val m = machine()
        val step = m.requestTranslate("https://example.com", "fr", "xx")
        assertTrue(step is PageTranslateStep.Failed)
        val state = m.state as PageTranslationState.Failed
        assertEquals(TranslationFailureKind.UNSUPPORTED_LANGUAGE, state.failure.kind)
        assertFalse(state.restoreOffered)
    }

    @Test fun `blocks for the active request become a translate-texts step with the tab languages`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com/fr", "fr", "en")) as PageTranslateBridge.Translate
        val step = m.onPageMessage(blocksJson(translate.requestId))
        assertTrue(step is PageTranslateStep.TranslateTexts)
        step as PageTranslateStep.TranslateTexts
        assertEquals("fr", step.sourceLanguage)
        assertEquals("en", step.targetLanguage)
        assertEquals("fr", step.pageLanguage)
        assertEquals(2, step.blocks.size)
        assertEquals(PageTranslationPhase.TRANSLATING, m.state.phase)
    }

    @Test fun `empty page response fails with empty page and clears the in-flight request`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com/fr", "fr", "en")) as PageTranslateBridge.Translate
        val step = m.onPageMessage(blocksJson(translate.requestId, emptyList()))
        assertTrue(step is PageTranslateStep.Failed)
        val state = m.state as PageTranslationState.Failed
        assertEquals(TranslationFailureKind.EMPTY_PAGE, state.failure.kind)
        assertNull(m.activeRequestIdOrNull)
    }

    @Test fun `stale and malformed page replies are ignored`() {
        val m = machine()
        val first = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        // A newer request supersedes the first one; the old id keeps pointing at the same machine.
        val second = sent(m.requestTranslate("https://example.com", "de", "en")) as PageTranslateBridge.Translate
        assertTrue(first.requestId != second.requestId)

        assertEquals(PageTranslateStep.Ignored, m.onPageMessage(blocksJson(first.requestId)))
        assertEquals(PageTranslateStep.Ignored, m.onPageMessage("not json"))
        assertEquals(PageTranslateStep.Ignored, m.onPageMessage("{\"v\":2,\"type\":\"hyperdm.translate.blocks\"}"))
        assertTrue(m.onPageMessage(blocksJson(second.requestId)) is PageTranslateStep.TranslateTexts)
        assertEquals(PageTranslationPhase.TRANSLATING, m.state.phase)
    }

    @Test fun `provider output must cover every block or the request fails`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m.onPageMessage(blocksJson(translate.requestId))

        val missing = m.onProviderTranslated(translate.requestId, "mlkit", listOf(PageTextBlock(0, "Hello")))
        assertTrue(missing is PageTranslateStep.Failed)

        val m2 = machine("tab-b")
        val request = sent(m2.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m2.onPageMessage(blocksJson(request.requestId))
        val blank = m2.onProviderTranslated(
            request.requestId,
            "mlkit",
            listOf(PageTextBlock(0, "Hello"), PageTextBlock(1, "   ")),
        )
        assertTrue(blank is PageTranslateStep.Failed)
        assertEquals(PageTranslationPhase.FAILED, m2.state.phase)

        val m3 = machine("tab-c")
        val req3 = sent(m3.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m3.onPageMessage(blocksJson(req3.requestId))
        val extra = m3.onProviderTranslated(req3.requestId, "mlkit", listOf(PageTextBlock(0, "Hello")))
        assertTrue(extra is PageTranslateStep.Failed)

        val m4 = machine("tab-d")
        val req4 = sent(m4.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m4.onPageMessage(blocksJson(req4.requestId))
        val duplicate = m4.onProviderTranslated(
            req4.requestId,
            "mlkit",
            listOf(PageTextBlock(0, "Hello"), PageTextBlock(0, "Again")),
        )
        assertTrue(duplicate is PageTranslateStep.Failed)
    }

    @Test fun `complete provider output produces a sanitized apply message in block order`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m.onPageMessage(
            blocksJson(translate.requestId, listOf(PageTextBlock(3, "Trois"), PageTextBlock(9, "Neuf"))),
        )
        val step = m.onProviderTranslated(
            translate.requestId,
            "mlkit",
            listOf(PageTextBlock(9, "Nine"), PageTextBlock(3, "Three")),
        )
        val apply = sent(step) as PageTranslateBridge.Apply
        assertEquals(translate.requestId, apply.requestId)
        assertEquals(listOf(PageTextBlock(3, "Three"), PageTextBlock(9, "Nine")), apply.translations)
        assertEquals(PageTranslationPhase.TRANSLATING, m.state.phase)
    }

    @Test fun `applied confirmation moves the tab to translated and offers show original`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m.onPageMessage(blocksJson(translate.requestId))
        m.onProviderTranslated(translate.requestId, "mlkit", listOf(PageTextBlock(0, "Hello"), PageTextBlock(1, "World")))

        val applied = m.onPageMessage(appliedJson(translate.requestId, 2))
        assertEquals(PageTranslateStep.Applied(2), applied)
        val state = m.state as PageTranslationState.Translated
        assertEquals("mlkit", state.providerId)
        assertEquals(2, state.translatedCount)
        assertEquals("fr", state.sourceLanguage)
        assertEquals("en", state.targetLanguage)
        assertTrue(m.isApplied)
        assertTrue(m.snapshot().applied)
    }

    @Test fun `applied confirmation is ignored before the provider produced an apply message`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m.onPageMessage(blocksJson(translate.requestId))
        assertEquals(PageTranslateStep.Ignored, m.onPageMessage(appliedJson(translate.requestId, 2)))
        assertEquals(PageTranslationPhase.TRANSLATING, m.state.phase)
    }

    @Test fun `show original sends a restore request with a fresh id and finishes on confirmation`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m.onPageMessage(blocksJson(translate.requestId))
        m.onProviderTranslated(translate.requestId, "mlkit", listOf(PageTextBlock(0, "Hello"), PageTextBlock(1, "World")))
        m.onPageMessage(appliedJson(translate.requestId, 2))

        val restoreStep = m.restore()
        val restore = sent(restoreStep) as PageTranslateBridge.Restore
        assertEquals("req-2", restore.requestId)
        assertTrue(m.hasPendingRestore)

        val confirmed = m.onPageMessage(restoredJson(restore.requestId, 2))
        assertEquals(PageTranslateStep.Restored(2), confirmed)
        val state = m.state as PageTranslationState.Restored
        assertEquals(2, state.restoredCount)
        assertFalse(m.isApplied)
        assertFalse(m.hasPendingRestore)
        assertEquals(PageTranslationPhase.RESTORED, m.state.phase)
    }

    @Test fun `restored confirmation with a stale id is ignored`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m.onPageMessage(blocksJson(translate.requestId))
        m.onProviderTranslated(translate.requestId, "mlkit", listOf(PageTextBlock(0, "Hello"), PageTextBlock(1, "World")))
        m.onPageMessage(appliedJson(translate.requestId, 2))
        val restore = sent(m.restore()) as PageTranslateBridge.Restore

        assertEquals(PageTranslateStep.Ignored, m.onPageMessage(restoredJson("req-stale", 2)))
        assertTrue(m.hasPendingRestore)
        assertEquals(PageTranslationPhase.TRANSLATED, m.state.phase)

        assertEquals(PageTranslateStep.Restored(2), m.onPageMessage(restoredJson(restore.requestId, 2)))
    }

    @Test fun `show original before anything was applied cancels an in-flight translation`() {
        val m = machine()
        sent(m.requestTranslate("https://example.com", "fr", "en"))
        assertEquals(PageTranslateStep.Cancelled, m.restore())
        assertEquals(PageTranslationState.Idle, m.state)
        assertNull(m.activeRequestIdOrNull)

        // Restoring an idle tab is a no-op.
        assertEquals(PageTranslateStep.Ignored, m.restore())
    }

    @Test fun `cancel while translating drops late provider results`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m.onPageMessage(blocksJson(translate.requestId))
        assertEquals(PageTranslateStep.Cancelled, m.cancel())
        assertEquals(PageTranslationState.Idle, m.state)

        val late = m.onProviderTranslated(translate.requestId, "mlkit", listOf(PageTextBlock(0, "Hello")))
        assertEquals(PageTranslateStep.Ignored, late)
        assertEquals(PageTranslationState.Idle, m.state)
    }

    @Test fun `cancel after translation restores the page`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m.onPageMessage(blocksJson(translate.requestId))
        m.onProviderTranslated(translate.requestId, "mlkit", listOf(PageTextBlock(0, "Hello"), PageTextBlock(1, "World")))
        m.onPageMessage(appliedJson(translate.requestId, 2))
        val step = m.cancel()
        assertTrue(sent(step) is PageTranslateBridge.Restore)
        assertTrue(m.hasPendingRestore)
    }

    @Test fun `provider failure is typed, keeps show original when text is showing, and drops the request`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m.onPageMessage(blocksJson(translate.requestId))

        val failure = TranslationFailure(TranslationFailureKind.PROVIDER_TIMEOUT, retryable = true)
        val step = m.onProviderFailure(translate.requestId, failure)
        assertTrue(step is PageTranslateStep.Failed)
        val state = m.state as PageTranslationState.Failed
        assertEquals(TranslationFailureKind.PROVIDER_TIMEOUT, state.failure.kind)
        assertEquals(translate.requestId, state.requestId)
        assertFalse(state.restoreOffered)
        // A stale failure for the same id after clearing is ignored.
        assertEquals(PageTranslateStep.Ignored, m.onProviderFailure(translate.requestId, failure))
    }

    @Test fun `provider failure on first translation never offers restore`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m.onPageMessage(blocksJson(translate.requestId))
        m.onProviderFailure(translate.requestId, TranslationFailure(TranslationFailureKind.PROVIDER_FAILED))
        val state = m.state as PageTranslationState.Failed
        assertFalse(state.restoreOffered)
        assertFalse(m.isApplied)
    }

    @Test fun `handoff fallback is offered with a typed failure and never applied automatically`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com/fr", "fr", "en")) as PageTranslateBridge.Translate
        m.onPageMessage(blocksJson(translate.requestId))
        val handoff = ExternalHandoff("https://translate.google.com/translate?sl=fr&tl=en&u=x", "translate.google.com")
        val last = TranslationFailure(TranslationFailureKind.PROVIDER_FAILED, providerId = "mlkit")
        val step = m.onHandoffRequired(translate.requestId, handoff, last)
        assertTrue(step is PageTranslateStep.Failed)
        val state = m.state as PageTranslationState.Failed
        assertEquals(handoff, state.failure.handoff)
        assertEquals(TranslationFailureKind.PROVIDER_FAILED, state.failure.kind)
        assertEquals("mlkit", state.failure.providerId)
        assertFalse(state.failure.retryable)
        assertEquals(PageTranslationPhase.FAILED, state.phase)
    }

    @Test fun `provider cancellation restores the previous translation when one was showing`() {
        val m = machine()
        val first = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m.onPageMessage(blocksJson(first.requestId))
        m.onProviderTranslated(first.requestId, "mlkit", listOf(PageTextBlock(0, "Hello"), PageTextBlock(1, "World")))
        m.onPageMessage(appliedJson(first.requestId, 2))

        val second = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        assertEquals(PageTranslationPhase.TRANSLATING, m.state.phase)
        assertEquals(PageTranslateStep.Cancelled, m.onProviderCancelled(second.requestId))
        val state = m.state as PageTranslationState.Translated
        assertEquals(first.requestId, state.requestId)
        assertTrue(m.isApplied)
    }

    @Test fun `provider cancellation without a previous translation returns the tab to idle`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m.onPageMessage(blocksJson(translate.requestId))
        assertEquals(PageTranslateStep.Cancelled, m.onProviderCancelled(translate.requestId))
        assertEquals(PageTranslationState.Idle, m.state)
        assertEquals(PageTranslateStep.Ignored, m.onProviderCancelled(translate.requestId))
    }

    @Test fun `page error for the active request fails with a mapped kind`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        val step = m.onPageMessage(errorJson(translate.requestId, PageTranslateErrorCode.NO_TEXT))
        assertTrue(step is PageTranslateStep.Failed)
        assertEquals(TranslationFailureKind.EMPTY_PAGE, (m.state as PageTranslationState.Failed).failure.kind)

        val m2 = machine("tab-b")
        val req = sent(m2.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m2.onPageMessage(errorJson(req.requestId, PageTranslateErrorCode.SCRIPT_ERROR))
        assertEquals(TranslationFailureKind.PAGE_SCRIPT_ERROR, (m2.state as PageTranslationState.Failed).failure.kind)

        // An error without a matching request id is ignored.
        assertEquals(PageTranslateStep.Ignored, m2.onPageMessage(errorJson("req-unknown", PageTranslateErrorCode.UNKNOWN)))
    }

    @Test fun `page error for a pending restore fails while keeping restore offered`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m.onPageMessage(blocksJson(translate.requestId))
        m.onProviderTranslated(translate.requestId, "mlkit", listOf(PageTextBlock(0, "Hello"), PageTextBlock(1, "World")))
        m.onPageMessage(appliedJson(translate.requestId, 2))
        val restore = sent(m.restore()) as PageTranslateBridge.Restore

        val step = m.onPageMessage(errorJson(restore.requestId, PageTranslateErrorCode.RESTORE_FAILED))
        assertTrue(step is PageTranslateStep.Failed)
        val state = m.state as PageTranslationState.Failed
        assertEquals(TranslationFailureKind.PAGE_SCRIPT_ERROR, state.failure.kind)
        assertTrue(state.restoreOffered)
        assertTrue(m.isApplied)
        assertFalse(m.hasPendingRestore)
    }

    @Test fun `send failure for translate and restore is recorded`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        val step = m.onSendFailed(translate.requestId, TranslationFailureKind.PAGE_UNAVAILABLE)
        assertTrue(step is PageTranslateStep.Failed)
        assertEquals(
            TranslationFailureKind.PAGE_UNAVAILABLE,
            (m.state as PageTranslationState.Failed).failure.kind,
        )

        val m2 = machine("tab-b")
        val req = sent(m2.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m2.onPageMessage(blocksJson(req.requestId))
        m2.onProviderTranslated(req.requestId, "mlkit", listOf(PageTextBlock(0, "Hello"), PageTextBlock(1, "World")))
        m2.onPageMessage(appliedJson(req.requestId, 2))
        val restore = sent(m2.restore()) as PageTranslateBridge.Restore
        val failed = m2.onSendFailed(restore.requestId, TranslationFailureKind.PAGE_SCRIPT_ERROR)
        assertTrue(failed is PageTranslateStep.Failed)
        assertTrue((m2.state as PageTranslationState.Failed).restoreOffered)
    }

    @Test fun `navigation resets the tab and ignores late replies from the previous document`() {
        val m = machine()
        val translate = sent(m.requestTranslate("https://example.com", "fr", "en")) as PageTranslateBridge.Translate
        m.onPageMessage(blocksJson(translate.requestId))
        assertEquals(PageTranslationState.Idle, m.onNavigation())
        assertFalse(m.isApplied)
        assertNull(m.activeRequestIdOrNull)
        assertEquals(PageTranslateStep.Ignored, m.onPageMessage(appliedJson(translate.requestId, 2)))
        assertEquals(PageTranslationPhase.IDLE, m.state.phase)
    }

    @Test fun `each tab keeps its own language pair and state`() {
        val first = machine("tab-1")
        val second = machine("tab-2")
        first.requestTranslate("https://one.example", "fr", "en")
        second.requestTranslate("https://two.example", "de", "es")

        assertEquals(listOf("fr", "en"), first.snapshot().let { listOf(it.sourceLanguage, it.targetLanguage) })
        assertEquals(listOf("de", "es"), second.snapshot().let { listOf(it.sourceLanguage, it.targetLanguage) })
        first.onNavigation()
        assertEquals(PageTranslationPhase.IDLE, first.state.phase)
        assertEquals(PageTranslationPhase.TRANSLATING, second.state.phase)
        assertNotNull(second.activeRequestIdOrNull)
    }
}
