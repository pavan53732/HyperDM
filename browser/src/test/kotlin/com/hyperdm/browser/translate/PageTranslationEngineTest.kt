package com.hyperdm.browser.translate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class RecordingSender(
    private val failWith: Throwable? = null,
) : PageMessageSender {
    val sent = ArrayList<Pair<String, PageTranslateBridge.PageTranslateMessage>>()

    override suspend fun send(tabId: String, message: PageTranslateBridge.PageTranslateMessage) {
        failWith?.let { throw it }
        sent += tabId to message
    }

    fun messagesFor(tabId: String): List<PageTranslateBridge.PageTranslateMessage> =
        sent.filter { it.first == tabId }.map { it.second }

    fun lastTranslate(tabId: String): PageTranslateBridge.Translate =
        messagesFor(tabId).filterIsInstance<PageTranslateBridge.Translate>().last()

    fun lastApply(tabId: String): PageTranslateBridge.Apply =
        messagesFor(tabId).filterIsInstance<PageTranslateBridge.Apply>().last()

    fun lastRestore(tabId: String): PageTranslateBridge.Restore =
        messagesFor(tabId).filterIsInstance<PageTranslateBridge.Restore>().last()
}

private class EngineTextProvider(
    override val id: String = "on-device",
    private val available: Boolean = true,
    private val behavior: suspend (ProviderTranslationRequest) -> ProviderOutcome = { request ->
        ProviderOutcome.Translated(request.texts.map { "T:" + it })
    },
) : TranslationProvider {
    override val displayName: String = "Engine fake $id"
    override val cost: ProviderCost = ProviderCost.FREE
    override val privacy: ProviderPrivacy = ProviderPrivacy.ON_DEVICE
    override val handlesPageText: Boolean = true
    override val supportsAutoDetectSource: Boolean = false
    var translateCalls: Int = 0
    var lastRequest: ProviderTranslationRequest? = null

    override suspend fun availability(): ProviderAvailability =
        if (available) ProviderAvailability.Ready else ProviderAvailability.Unavailable(ProviderUnavailableReason.ENGINE_ERROR)

    override suspend fun translate(request: ProviderTranslationRequest): ProviderOutcome {
        translateCalls++
        lastRequest = request
        return behavior(request)
    }
}

private class RecordingHandoffProvider(
    override val id: String = ExternalHandoffProvider.ID,
    private val fail: Boolean = false,
) : TranslationProvider {
    override val displayName: String = "Recording handoff"
    override val cost: ProviderCost = ProviderCost.FREE
    override val privacy: ProviderPrivacy = ProviderPrivacy.EXTERNAL_HANDOFF
    override val handlesPageText: Boolean = false
    var lastRequest: HandoffRequest? = null
    var handoffCalls: Int = 0

    override suspend fun availability(): ProviderAvailability = ProviderAvailability.Ready

    override suspend fun handoff(request: HandoffRequest): ProviderOutcome {
        handoffCalls++
        lastRequest = request
        if (fail) {
            return ProviderOutcome.Failed(translationFailure(TranslationFailureKind.HANDOFF_NOT_SUPPORTED))
        }
        val built = ExternalHandoffBuilder.handoffUrl(request.pageUrl, request.sourceLanguage, request.targetLanguage)
            ?: return ProviderOutcome.Failed(translationFailure(TranslationFailureKind.PAGE_UNAVAILABLE))
        return ProviderOutcome.Handoff(built)
    }
}

class PageTranslationEngineTest {
    private val pageUrl = "https://example.com/fr/article"

    private fun blocksFor(translate: PageTranslateBridge.Translate, blocks: List<PageTextBlock>): String =
        PageTranslateBridge.encode(PageTranslateBridge.Blocks(translate.requestId, blocks, "fr"))

    private fun appliedFor(translate: PageTranslateBridge.Translate, count: Int): String =
        PageTranslateBridge.encode(PageTranslateBridge.Applied(translate.requestId, count))

    private fun restoredFor(restore: PageTranslateBridge.Restore, count: Int): String =
        PageTranslateBridge.encode(PageTranslateBridge.Restored(restore.requestId, count))

    private fun engine(
        registry: TranslationProviderRegistry,
        sender: RecordingSender,
        preferences: SiteTranslationPreferences = InMemorySiteTranslationPreferences(),
        providerTimeoutMs: Long = TranslationProviderRegistry.DEFAULT_PROVIDER_TIMEOUT_MS,
    ) = PageTranslationEngine(registry, sender, preferences, providerTimeoutMs)

    @Test fun `translation flow applies provider output and confirms show original`() = runTest {
        val sender = RecordingSender()
        val provider = EngineTextProvider()
        val engine = engine(TranslationProviderRegistry(listOf(provider, RecordingHandoffProvider())), sender)

        val state = engine.startTranslation("tab-1", pageUrl, "fr", "en")
        assertEquals(PageTranslationPhase.TRANSLATING, state.phase)
        val translate = sender.lastTranslate("tab-1")
        assertEquals("fr", translate.sourceLanguage)
        assertEquals("en", translate.targetLanguage)

        val blocks = listOf(PageTextBlock(0, "Bonjour"), PageTextBlock(1, "Le monde"))
        engine.onPageMessage("tab-1", blocksFor(translate, blocks))
        val apply = sender.lastApply("tab-1")
        assertEquals(translate.requestId, apply.requestId)
        assertEquals(listOf("T:Bonjour", "T:Le monde"), apply.translations.map { it.text })
        assertEquals(1, provider.translateCalls)

        val finalState = engine.onPageMessage("tab-1", appliedFor(translate, 2)) as PageTranslationState.Translated
        assertEquals("on-device", finalState.providerId)
        assertEquals(2, finalState.translatedCount)
        assertEquals("fr", finalState.sourceLanguage)
        assertEquals("en", finalState.targetLanguage)

        val restoreState = engine.showOriginal("tab-1")
        val restore = sender.lastRestore("tab-1")
        assertEquals(PageTranslationPhase.TRANSLATED, restoreState.phase)
        val restored = engine.onPageMessage("tab-1", restoredFor(restore, 2)) as PageTranslationState.Restored
        assertEquals(2, restored.restoredCount)
        assertEquals(PageTranslationPhase.RESTORED, engine.state("tab-1").phase)
    }

    @Test fun `on device failure falls back to external handoff without sending page text`() = runTest {
        val sender = RecordingSender()
        val provider = EngineTextProvider {
            ProviderOutcome.Failed(translationFailure(TranslationFailureKind.PROVIDER_FAILED, retryable = true))
        }
        val handoff = RecordingHandoffProvider()
        val engine = engine(TranslationProviderRegistry(listOf(provider, handoff)), sender)

        engine.startTranslation("tab-1", pageUrl, "fr", "en")
        val translate = sender.lastTranslate("tab-1")
        val state = engine.onPageMessage(
            "tab-1",
            blocksFor(translate, listOf(PageTextBlock(0, "Secret page text"))),
        ) as PageTranslationState.Failed

        assertEquals(PageTranslationPhase.FAILED, state.phase)
        assertEquals(TranslationFailureKind.PROVIDER_FAILED, state.failure.kind)
        assertEquals("on-device", state.failure.providerId)
        assertNotNull(state.failure.handoff)
        assertEquals("translate.google.com", state.failure.handoff!!.serviceHost)
        assertTrue(state.failure.handoff!!.url.startsWith("https://translate.google.com/translate?"))
        assertTrue(state.failure.handoff!!.url.contains("u=https%3A%2F%2Fexample.com%2Ffr%2Farticle"))
        assertEquals(1, handoff.handoffCalls)
        val handoffRequest = handoff.lastRequest!!
        assertEquals(pageUrl, handoffRequest.pageUrl)
        assertEquals("fr", handoffRequest.sourceLanguage)
        assertEquals("en", handoffRequest.targetLanguage)
        assertFalse(handoff.lastRequest.toString().contains("Secret page text"))
        // The handoff is offered in a typed failure; the page never receives an apply message.
        assertTrue(sender.messagesFor("tab-1").none { it is PageTranslateBridge.Apply })
    }

    @Test fun `provider timeout falls through to handoff and reports the timeout kind`() = runTest {
        val sender = RecordingSender()
        val slow = EngineTextProvider {
            delay(60_000)
            ProviderOutcome.Translated(it.texts)
        }
        val handoff = RecordingHandoffProvider()
        val engine = engine(
            registry = TranslationProviderRegistry(listOf(slow, handoff)),
            sender = sender,
            providerTimeoutMs = 50L,
        )

        engine.startTranslation("tab-1", pageUrl, "fr", "en")
        val translate = sender.lastTranslate("tab-1")
        val state = engine.onPageMessage("tab-1", blocksFor(translate, listOf(PageTextBlock(0, "Bonjour"))))
            as PageTranslationState.Failed
        assertEquals(TranslationFailureKind.PROVIDER_TIMEOUT, state.failure.kind)
        assertTrue(state.failure.retryable)
        assertNotNull(state.failure.handoff)
        assertEquals(1, handoff.handoffCalls)
    }

    @Test fun `handoff failure produces a typed failure without a handoff url`() = runTest {
        val sender = RecordingSender()
        val provider = EngineTextProvider(available = false)
        val handoff = RecordingHandoffProvider(fail = true)
        val engine = engine(TranslationProviderRegistry(listOf(provider, handoff)), sender)

        engine.startTranslation("tab-1", pageUrl, "fr", "en")
        val translate = sender.lastTranslate("tab-1")
        val state = engine.onPageMessage("tab-1", blocksFor(translate, listOf(PageTextBlock(0, "Bonjour"))))
            as PageTranslationState.Failed
        assertEquals(TranslationFailureKind.HANDOFF_NOT_SUPPORTED, state.failure.kind)
        assertNull(state.failure.handoff)
        assertFalse(state.failure.retryable)
    }

    @Test fun `empty provider registry fails with no provider available`() = runTest {
        val sender = RecordingSender()
        val engine = engine(TranslationProviderRegistry(emptyList()), sender)
        engine.startTranslation("tab-1", pageUrl, "fr", "en")
        val translate = sender.lastTranslate("tab-1")
        val state = engine.onPageMessage("tab-1", blocksFor(translate, listOf(PageTextBlock(0, "Bonjour"))))
            as PageTranslationState.Failed
        assertEquals(TranslationFailureKind.NO_PROVIDER_AVAILABLE, state.failure.kind)
        assertNull(state.failure.handoff)
    }

    @Test fun `unsupported target language fails before any page message`() = runTest {
        val sender = RecordingSender()
        val engine = engine(TranslationProviderRegistry(listOf(EngineTextProvider())), sender)
        val state = engine.startTranslation("tab-1", pageUrl, "fr", "zz")
        assertEquals(PageTranslationPhase.FAILED, state.phase)
        assertEquals(TranslationFailureKind.UNSUPPORTED_LANGUAGE, (state as PageTranslationState.Failed).failure.kind)
        assertTrue(sender.messagesFor("tab-1").isEmpty())
    }

    @Test fun `send failure while delivering translate fails the tab`() = runTest {
        val sender = RecordingSender(failWith = IllegalStateException("port closed"))
        val engine = engine(TranslationProviderRegistry(listOf(EngineTextProvider())), sender)
        val state = engine.startTranslation("tab-1", pageUrl, "fr", "en") as PageTranslationState.Failed
        assertEquals(TranslationFailureKind.PAGE_UNAVAILABLE, state.failure.kind)
    }

    @Test fun `auto translate policy applies per site preference`() = runTest {
        val preferences = InMemorySiteTranslationPreferences()
        preferences.set(
            "example.com",
            SiteTranslationPreference(
                mode = AutoTranslateMode.ALWAYS,
                sourceLanguage = TranslationLanguages.AUTO,
                targetLanguage = "en",
            ),
        )
        val sender = RecordingSender()
        val engine = engine(
            registry = TranslationProviderRegistry(listOf(EngineTextProvider(), RecordingHandoffProvider())),
            sender = sender,
            preferences = preferences,
        )

        val outcome = engine.startAutoTranslate("tab-1", pageUrl, "fr")
        assertTrue(outcome.decision is AutoTranslateDecision.Translate)
        assertEquals("fr", (outcome.decision as AutoTranslateDecision.Translate).sourceLanguage)
        assertEquals("en", outcome.decision.targetLanguage)
        assertEquals(PageTranslationPhase.TRANSLATING, outcome.state.phase)
        val translate = sender.lastTranslate("tab-1")
        assertEquals("fr", translate.sourceLanguage)
        assertEquals("en", translate.targetLanguage)

        // Another site keeps the default OFF policy.
        val otherSite = engine.startAutoTranslate("tab-2", "https://other.example/page", "fr")
        assertEquals(AutoTranslateDecision.DoNotTranslate, otherSite.decision)
        assertEquals(PageTranslationPhase.IDLE, otherSite.state.phase)
        assertTrue(sender.messagesFor("tab-2").isEmpty())
    }

    @Test fun `ask mode prompts and never translates automatically`() = runTest {
        val preferences = InMemorySiteTranslationPreferences()
        preferences.set("example.com", SiteTranslationPreference(mode = AutoTranslateMode.ASK, targetLanguage = "en"))
        val sender = RecordingSender()
        val engine = engine(
            registry = TranslationProviderRegistry(listOf(EngineTextProvider())),
            sender = sender,
            preferences = preferences,
        )
        val outcome = engine.startAutoTranslate("tab-1", pageUrl, "fr")
        assertEquals(AutoTranslateDecision.Prompt("en"), outcome.decision)
        assertEquals(PageTranslationPhase.IDLE, outcome.state.phase)
        assertTrue(sender.messagesFor("tab-1").isEmpty())

        // Unknown page language cannot be auto-translated on device.
        assertEquals(
            AutoTranslateDecision.DoNotTranslate,
            engine.decideAutoTranslate(pageUrl, null),
        )
    }

    @Test fun `provider cancellation propagates to the caller and drops the in-flight request`() = runTest {
        val sender = RecordingSender()
        val gate = CompletableDeferred<ProviderOutcome>()
        val provider = EngineTextProvider { gate.await() }
        val engine = engine(TranslationProviderRegistry(listOf(provider, RecordingHandoffProvider())), sender)

        engine.startTranslation("tab-1", pageUrl, "fr", "en")
        val translate = sender.lastTranslate("tab-1")
        val blocks = blocksFor(translate, listOf(PageTextBlock(0, "Bonjour")))

        var cancelled = false
        val job = launch {
            try {
                engine.onPageMessage("tab-1", blocks)
            } catch (expected: CancellationException) {
                cancelled = true
                throw expected
            }
        }
        runCurrent()
        assertTrue(provider.translateCalls == 1)
        job.cancelAndJoin()
        advanceUntilIdle()

        assertTrue(cancelled)
        assertEquals(PageTranslationState.Idle, engine.state("tab-1"))
        assertTrue(sender.messagesFor("tab-1").none { it is PageTranslateBridge.Apply })
    }

    @Test fun `late page reply after cancel is ignored`() = runTest {
        val sender = RecordingSender()
        val provider = EngineTextProvider()
        val engine = engine(TranslationProviderRegistry(listOf(provider, RecordingHandoffProvider())), sender)

        engine.startTranslation("tab-1", pageUrl, "fr", "en")
        val translate = sender.lastTranslate("tab-1")
        assertEquals(PageTranslationPhase.IDLE, engine.cancel("tab-1").phase)
        val state = engine.onPageMessage("tab-1", blocksFor(translate, listOf(PageTextBlock(0, "Bonjour"))))
        assertEquals(PageTranslationPhase.IDLE, state.phase)
        assertEquals(0, provider.translateCalls)
    }

    @Test fun `navigation resets the tab and forgetTab drops its state`() = runTest {
        val sender = RecordingSender()
        val provider = EngineTextProvider()
        val engine = engine(TranslationProviderRegistry(listOf(provider)), sender)
        engine.startTranslation("tab-1", pageUrl, "fr", "en")
        assertEquals(PageTranslationPhase.TRANSLATING, engine.state("tab-1").phase)
        assertEquals(PageTranslationPhase.IDLE, engine.onNavigation("tab-1").phase)
        engine.forgetTab("tab-1")
        assertEquals(PageTranslationPhase.IDLE, engine.state("tab-1").phase)
    }

    @Test fun `show original on an idle tab sends nothing`() = runTest {
        val sender = RecordingSender()
        val engine = engine(TranslationProviderRegistry(listOf(EngineTextProvider())), sender)
        assertEquals(PageTranslationPhase.IDLE, engine.showOriginal("tab-1").phase)
        assertTrue(sender.messagesFor("tab-1").isEmpty())
    }
}
