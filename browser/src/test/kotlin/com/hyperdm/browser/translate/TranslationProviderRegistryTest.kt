package com.hyperdm.browser.translate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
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

private class FakeTextProvider(
    override val id: String = "fake-on-device",
    override val supportsAutoDetectSource: Boolean = false,
    private val availabilityBlock: suspend () -> ProviderAvailability = { ProviderAvailability.Ready },
    private val prepareBlock: suspend (ProviderTranslationRequest) -> ProviderPrepareResult = { ProviderPrepareResult.Ready },
    private val translateBlock: suspend (ProviderTranslationRequest) -> ProviderOutcome = { request ->
        ProviderOutcome.Translated(request.texts.map { it.uppercase() })
    },
) : TranslationProvider {
    override val displayName: String = "Fake $id"
    override val cost: ProviderCost = ProviderCost.FREE
    override val privacy: ProviderPrivacy = ProviderPrivacy.ON_DEVICE
    override val handlesPageText: Boolean = true
    var translateCalls: Int = 0
    var prepareCalls: Int = 0
    var lastRequest: ProviderTranslationRequest? = null

    override suspend fun availability(): ProviderAvailability = availabilityBlock()

    override suspend fun prepare(request: ProviderTranslationRequest): ProviderPrepareResult {
        prepareCalls++
        return prepareBlock(request)
    }

    override suspend fun translate(request: ProviderTranslationRequest): ProviderOutcome {
        translateCalls++
        lastRequest = request
        return translateBlock(request)
    }
}

private class FakeHandoffProvider(
    override val id: String = ExternalHandoffProvider.ID,
    private val handoffBlock: suspend (HandoffRequest) -> ProviderOutcome = { request ->
        ProviderOutcome.Handoff(
            ExternalHandoff(
                url = "https://translate.google.com/translate?sl=auto&tl=en&u=" + (request.pageUrl ?: ""),
                serviceHost = ExternalHandoffBuilder.ALLOWED_HOST,
            ),
        )
    },
) : TranslationProvider {
    override val displayName: String = "Fake handoff"
    override val cost: ProviderCost = ProviderCost.FREE
    override val privacy: ProviderPrivacy = ProviderPrivacy.EXTERNAL_HANDOFF
    override val handlesPageText: Boolean = false
    var handoffCalls: Int = 0
    var lastRequest: HandoffRequest? = null

    override suspend fun availability(): ProviderAvailability = ProviderAvailability.Ready

    override suspend fun handoff(request: HandoffRequest): ProviderOutcome {
        handoffCalls++
        lastRequest = request
        return handoffBlock(request)
    }
}

private class PaidProvider : TranslationProvider {
    override val id: String = "paid"
    override val displayName: String = "Paid"
    override val cost: ProviderCost = ProviderCost.PAID
    override val privacy: ProviderPrivacy = ProviderPrivacy.ON_DEVICE
    override val handlesPageText: Boolean = true
    override suspend fun availability(): ProviderAvailability = ProviderAvailability.Ready
}

private class MislabeledHandoffProvider : TranslationProvider {
    override val id: String = "mislabeled"
    override val displayName: String = "Mislabeled"
    override val cost: ProviderCost = ProviderCost.FREE
    override val privacy: ProviderPrivacy = ProviderPrivacy.EXTERNAL_HANDOFF
    override val handlesPageText: Boolean = true
    override suspend fun availability(): ProviderAvailability = ProviderAvailability.Ready
}

class TranslationProviderRegistryTest {
    private fun job(
        texts: List<String> = listOf("hello world"),
        source: String = "fr",
        target: String = "en",
        pageUrl: String? = "https://example.org/article?lang=fr",
    ) = TranslationJob(sourceLanguage = source, targetLanguage = target, texts = texts, pageUrl = pageUrl)

    @Test fun `registry rejects paid providers duplicate ids blank ids and mislabeled handoff`() {
        assertTrue(runCatching { TranslationProviderRegistry(listOf(PaidProvider())) }.isFailure)
        assertTrue(
            runCatching {
                TranslationProviderRegistry(listOf(FakeTextProvider("same"), FakeTextProvider("same")))
            }.isFailure,
        )
        assertTrue(
            runCatching { TranslationProviderRegistry(listOf(FakeTextProvider("  "))) }.isFailure,
        )
        assertTrue(
            runCatching { TranslationProviderRegistry(listOf(MislabeledHandoffProvider())) }.isFailure,
        )
    }

    @Test fun `on device success returns translated text and never calls the handoff provider`() = runTest {
        val text = FakeTextProvider()
        val handoff = FakeHandoffProvider()
        val result = TranslationProviderRegistry(listOf(text, handoff)).translate(job(listOf("bonjour", "le monde")))
        val translated = result as TranslationResult.Translated
        assertEquals(listOf("BONJOUR", "LE MONDE"), translated.texts)
        assertEquals("fake-on-device", translated.providerId)
        assertEquals(1, text.translateCalls)
        assertEquals(0, handoff.handoffCalls)
        val request = text.lastRequest!!
        assertEquals("fr", request.sourceLanguage)
        assertEquals("en", request.targetLanguage)
        assertEquals(listOf("bonjour", "le monde"), request.texts)
    }

    @Test fun `on device failure falls back to the external handoff`() = runTest {
        val text = FakeTextProvider(
            translateBlock = { ProviderOutcome.Failed(translationFailure(TranslationFailureKind.PROVIDER_FAILED, retryable = true)) },
        )
        val handoff = FakeHandoffProvider()
        val result = TranslationProviderRegistry(listOf(text, handoff)).translate(job())
        val required = result as TranslationResult.HandoffRequired
        assertEquals(listOf("fake-on-device", ExternalHandoffProvider.ID), required.attemptedProviderIds)
        assertEquals(TranslationFailureKind.PROVIDER_FAILED, required.lastFailure?.kind)
        assertEquals(1, text.translateCalls)
        assertEquals(1, handoff.handoffCalls)
        assertEquals(ExternalHandoffBuilder.ALLOWED_HOST, required.handoff.serviceHost)
        // The handoff request gets the page URL and language pair, never page text.
        val handoffRequest = handoff.lastRequest!!
        assertEquals("https://example.org/article?lang=fr", handoffRequest.pageUrl)
        assertEquals("fr", handoffRequest.sourceLanguage)
        assertEquals("en", handoffRequest.targetLanguage)
        assertFalse(required.handoff.url.contains("hello"))
    }

    @Test fun `unavailable on device engine falls back to the external handoff`() = runTest {
        val text = FakeTextProvider(
            availabilityBlock = { ProviderAvailability.Unavailable(ProviderUnavailableReason.ENGINE_ERROR) },
        )
        val handoff = FakeHandoffProvider()
        val result = TranslationProviderRegistry(listOf(text, handoff)).translate(job())
        val required = result as TranslationResult.HandoffRequired
        assertEquals(0, text.translateCalls)
        assertEquals(TranslationFailureKind.ENGINE_UNAVAILABLE, required.lastFailure?.kind)
        assertEquals(1, handoff.handoffCalls)
    }

    @Test fun `on device timeout falls back to the external handoff`() = runTest {
        val text = FakeTextProvider(
            translateBlock = { request ->
                delay(30_000)
                ProviderOutcome.Translated(request.texts)
            },
        )
        val handoff = FakeHandoffProvider()
        val result = TranslationProviderRegistry(listOf(text, handoff)).translate(job(), providerTimeoutMs = 50)
        val required = result as TranslationResult.HandoffRequired
        assertEquals(TranslationFailureKind.PROVIDER_TIMEOUT, required.lastFailure?.kind)
        assertTrue(required.lastFailure?.retryable == true)
        assertEquals(1, handoff.handoffCalls)
    }

    @Test fun `slow but in budget on device provider succeeds`() = runTest {
        val text = FakeTextProvider(
            translateBlock = { request ->
                delay(10)
                ProviderOutcome.Translated(request.texts.map { it.reversed() })
            },
        )
        val handoff = FakeHandoffProvider()
        val result = TranslationProviderRegistry(listOf(text, handoff)).translate(job(listOf("abc")), providerTimeoutMs = 500)
        assertEquals(listOf("cba"), (result as TranslationResult.Translated).texts)
        assertEquals(0, handoff.handoffCalls)
    }

    @Test fun `invalid on device output falls back`() = runTest {
        val wrongCount = FakeTextProvider(
            translateBlock = { ProviderOutcome.Translated(listOf("only one")) },
        )
        val handoff = FakeHandoffProvider()
        val first = TranslationProviderRegistry(listOf(wrongCount, handoff)).translate(job(listOf("a", "b")))
        assertTrue(first is TranslationResult.HandoffRequired)

        val blankOutput = FakeTextProvider(
            translateBlock = { ProviderOutcome.Translated(listOf("   ")) },
        )
        val second = TranslationProviderRegistry(listOf(blankOutput, FakeHandoffProvider()))
            .translate(job(listOf("a")))
        assertTrue(second is TranslationResult.HandoffRequired)
        assertEquals(TranslationFailureKind.PROVIDER_FAILED, (second as TranslationResult.HandoffRequired).lastFailure?.kind)
    }

    @Test fun `throwing on device provider falls back without leaking the exception`() = runTest {
        val throwing = FakeTextProvider(
            translateBlock = { throw IllegalStateException("internal engine detail") },
        )
        val handoff = FakeHandoffProvider()
        val result = TranslationProviderRegistry(listOf(throwing, handoff)).translate(job())
        val required = result as TranslationResult.HandoffRequired
        assertEquals(TranslationFailureKind.PROVIDER_FAILED, required.lastFailure?.kind)
        assertFalse(required.toString().contains("internal engine detail"))
        assertEquals(1, handoff.handoffCalls)
    }

    @Test fun `prepare returning not ready skips translate and falls back`() = runTest {
        val text = FakeTextProvider(
            prepareBlock = {
                ProviderPrepareResult.NotReady(translationFailure(TranslationFailureKind.MODEL_DOWNLOAD_FAILED, retryable = true))
            },
        )
        val handoff = FakeHandoffProvider()
        val result = TranslationProviderRegistry(listOf(text, handoff)).translate(job())
        val required = result as TranslationResult.HandoffRequired
        assertEquals(0, text.translateCalls)
        assertEquals(TranslationFailureKind.MODEL_DOWNLOAD_FAILED, required.lastFailure?.kind)
        assertEquals("fake-on-device", required.lastFailure?.providerId)
        assertEquals(1, handoff.handoffCalls)
    }

    @Test fun `auto source without auto detection falls back and reports that a source is required`() = runTest {
        val text = FakeTextProvider(supportsAutoDetectSource = false)
        val handoff = FakeHandoffProvider()
        val result = TranslationProviderRegistry(listOf(text, handoff)).translate(job(source = "auto"))
        val required = result as TranslationResult.HandoffRequired
        assertEquals(0, text.translateCalls)
        assertEquals(TranslationFailureKind.SOURCE_LANGUAGE_REQUIRED, required.lastFailure?.kind)
        assertEquals(1, handoff.handoffCalls)
    }

    @Test fun `auto source with an auto detecting provider translates on device`() = runTest {
        val text = FakeTextProvider(supportsAutoDetectSource = true)
        val handoff = FakeHandoffProvider()
        val result = TranslationProviderRegistry(listOf(text, handoff)).translate(job(source = "auto"))
        val translated = result as TranslationResult.Translated
        assertEquals(listOf("HELLO WORLD"), translated.texts)
        assertEquals("auto", text.lastRequest?.sourceLanguage)
        assertEquals(0, handoff.handoffCalls)
    }

    @Test fun `text providers run before handoff providers regardless of registration order`() = runTest {
        val text = FakeTextProvider()
        val handoff = FakeHandoffProvider()
        val result = TranslationProviderRegistry(listOf(handoff, text)).translate(job())
        val translated = result as TranslationResult.Translated
        assertEquals("fake-on-device", translated.providerId)
        assertEquals(0, handoff.handoffCalls)
    }

    @Test fun `first succeeding text provider wins and later text providers are not called`() = runTest {
        val first = FakeTextProvider(id = "first")
        val second = FakeTextProvider(id = "second")
        val result = TranslationProviderRegistry(listOf(first, second, FakeHandoffProvider())).translate(job())
        assertEquals("first", (result as TranslationResult.Translated).providerId)
        assertEquals(0, second.translateCalls)
    }

    @Test fun `all providers failing returns a typed failure with attempted provider ids`() = runTest {
        val text = FakeTextProvider(
            translateBlock = { ProviderOutcome.Failed(translationFailure(TranslationFailureKind.ENGINE_UNAVAILABLE)) },
        )
        val handoff = FakeHandoffProvider(
            handoffBlock = { ProviderOutcome.Failed(translationFailure(TranslationFailureKind.PAGE_UNAVAILABLE)) },
        )
        val result = TranslationProviderRegistry(listOf(text, handoff)).translate(job())
        val failed = result as TranslationResult.Failed
        assertEquals(TranslationFailureKind.PAGE_UNAVAILABLE, failed.failure.kind)
        assertEquals("external-handoff", failed.failure.providerId)
        assertEquals(listOf("fake-on-device", ExternalHandoffProvider.ID), failed.attemptedProviderIds)
        assertNull(failed.failure.handoff)
    }

    @Test fun `no providers returns no provider available`() = runTest {
        val result = TranslationProviderRegistry(emptyList()).translate(job())
        val failed = result as TranslationResult.Failed
        assertEquals(TranslationFailureKind.NO_PROVIDER_AVAILABLE, failed.failure.kind)
        assertTrue(failed.attemptedProviderIds.isEmpty())
    }

    @Test fun `invalid language and empty page text fail before any provider is called`() = runTest {
        val text = FakeTextProvider()
        val registry = TranslationProviderRegistry(listOf(text, FakeHandoffProvider()))

        val badSource = registry.translate(job(source = "xx")) as TranslationResult.Failed
        assertEquals(TranslationFailureKind.INVALID_REQUEST, badSource.failure.kind)
        val badTarget = registry.translate(job(target = "auto")) as TranslationResult.Failed
        assertEquals(TranslationFailureKind.INVALID_REQUEST, badTarget.failure.kind)
        val empty = registry.translate(job(texts = emptyList())) as TranslationResult.Failed
        assertEquals(TranslationFailureKind.EMPTY_PAGE, empty.failure.kind)
        assertEquals(0, text.translateCalls)
    }

    @Test fun `caller cancellation propagates and never triggers the fallback`() = runTest {
        val text = FakeTextProvider(translateBlock = { awaitCancellation() })
        val handoff = FakeHandoffProvider()
        val registry = TranslationProviderRegistry(listOf(text, handoff))
        var cancelled = false
        val job = launch {
            try {
                registry.translate(job())
            } catch (expected: CancellationException) {
                cancelled = true
                throw expected
            }
        }
        runCurrent()
        assertEquals(1, text.translateCalls)
        job.cancel()
        advanceUntilIdle()
        assertTrue(job.isCancelled)
        assertTrue(cancelled)
        assertEquals(0, handoff.handoffCalls)
    }

    @Test fun `handoff outcome from a text provider is surfaced without starting another provider`() = runTest {
        val handoffValue = ExternalHandoff("https://translate.google.com/translate?sl=fr&tl=en&u=x", "translate.google.com")
        val text = FakeTextProvider(translateBlock = { ProviderOutcome.Handoff(handoffValue) })
        val handoff = FakeHandoffProvider()
        val result = TranslationProviderRegistry(listOf(text, handoff)).translate(job())
        val required = result as TranslationResult.HandoffRequired
        assertEquals(handoffValue, required.handoff)
        assertEquals(0, handoff.handoffCalls)
    }

    @Test fun `timeout of availability check is treated as unavailable and falls back`() = runTest {
        val text = FakeTextProvider(availabilityBlock = { awaitCancellation() })
        val handoff = FakeHandoffProvider()
        val result = TranslationProviderRegistry(listOf(text, handoff)).translate(job(), providerTimeoutMs = 50)
        assertTrue(result is TranslationResult.HandoffRequired)
        assertEquals(0, text.translateCalls)
        assertEquals(1, handoff.handoffCalls)
    }

    @Test fun `default chain puts on device first then external handoff and has no paid provider`() {
        val engine = FakeEngine()
        val withEngine = TranslateProviders.default(engine)
        assertEquals(listOf(engine.id, ExternalHandoffProvider.ID), withEngine.providerIds)
        assertTrue(withEngine.providers().all { it.cost == ProviderCost.FREE })
        assertTrue(withEngine.supportsAutoDetectSource == engine.supportsAutoDetectSource)

        val handoffOnly = TranslateProviders.default(null)
        assertEquals(listOf(ExternalHandoffProvider.ID), handoffOnly.providerIds)
        assertEquals(ProviderPrivacy.EXTERNAL_HANDOFF, handoffOnly.providers().single().privacy)
        assertNotNull(handoffOnly.providers().single())
    }

    @Test fun `registry close closes providers without throwing`() {
        var closed = 0
        val provider = object : TranslationProvider {
            override val id: String = "closable"
            override val displayName: String = "Closable"
            override val cost: ProviderCost = ProviderCost.FREE
            override val privacy: ProviderPrivacy = ProviderPrivacy.ON_DEVICE
            override val handlesPageText: Boolean = true
            override suspend fun availability(): ProviderAvailability = ProviderAvailability.Ready
            override fun close() {
                closed++
            }
        }
        TranslationProviderRegistry(listOf(provider)).close()
        assertEquals(1, closed)
    }
}

/** Minimal engine fake shared by registry tests. */
internal class FakeEngine(
    override val id: String = "fake-mlkit",
    override val supportedLanguages: Set<String> = TranslationLanguages.ON_DEVICE,
    override val supportsAutoDetectSource: Boolean = false,
    private val available: Boolean = true,
    private val modelReady: Boolean = true,
    private val downloadResult: Boolean = true,
    private val translateBlock: suspend (String, String, List<String>) -> List<String> = { _, _, texts ->
        texts.map { it.uppercase() }
    },
) : OnDeviceTranslationEngine {
    var downloads: Int = 0
    var translateCalls: Int = 0

    override suspend fun isAvailable(): Boolean = available

    override suspend fun isModelReady(targetLanguage: String): Boolean = modelReady

    override suspend fun downloadModel(targetLanguage: String): Boolean {
        downloads++
        return downloadResult
    }

    override suspend fun translate(
        sourceLanguage: String,
        targetLanguage: String,
        texts: List<String>,
    ): List<String> {
        translateCalls++
        return translateBlock(sourceLanguage, targetLanguage, texts)
    }
}
