package com.hyperdm.browser.translate

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class MutableModelEngine(
    override val id: String = "mlkit-translate",
    override val supportedLanguages: Set<String> = setOf("en", "fr", "de"),
    override val supportsAutoDetectSource: Boolean = false,
    var available: Boolean = true,
    var modelReady: Boolean = true,
    var downloadSucceeds: Boolean = true,
    var downloadEnablesModel: Boolean = true,
    var translateResult: List<String>? = null,
) : OnDeviceTranslationEngine {
    var downloads: Int = 0
    var translateCalls: Int = 0
    var closeCalls: Int = 0
    var lastTargetDownloaded: String? = null

    override suspend fun isAvailable(): Boolean = available

    override suspend fun isModelReady(targetLanguage: String): Boolean = modelReady

    override suspend fun downloadModel(targetLanguage: String): Boolean {
        downloads++
        lastTargetDownloaded = targetLanguage
        if (downloadSucceeds && downloadEnablesModel) modelReady = true
        return downloadSucceeds
    }

    override suspend fun translate(
        sourceLanguage: String,
        targetLanguage: String,
        texts: List<String>,
    ): List<String> {
        translateCalls++
        return translateResult ?: texts.map { "[$sourceLanguage->$targetLanguage] $it" }
    }

    override fun close() {
        closeCalls++
    }
}

class MlKitTranslationProviderTest {
    private fun request(
        source: String = "fr",
        target: String = "en",
        texts: List<String> = listOf("bonjour"),
    ) = ProviderTranslationRequest(sourceLanguage = source, targetLanguage = target, texts = texts)

    @Test fun `provider declares free on device metadata from the engine`() {
        val engine = MutableModelEngine(supportsAutoDetectSource = true)
        val provider = MlKitTranslationProvider(engine)
        assertEquals("mlkit-translate", provider.id)
        assertEquals(ProviderCost.FREE, provider.cost)
        assertEquals(ProviderPrivacy.ON_DEVICE, provider.privacy)
        assertTrue(provider.handlesPageText)
        assertTrue(provider.supportsAutoDetectSource)
        assertTrue(provider.displayName.isNotBlank())
    }

    @Test fun `availability follows the engine without downloading models`() = runTest {
        val engine = MutableModelEngine(available = true)
        assertEquals(ProviderAvailability.Ready, MlKitTranslationProvider(engine).availability())

        engine.available = false
        val unavailable = MlKitTranslationProvider(engine).availability()
        assertTrue(unavailable is ProviderAvailability.Unavailable)
        assertEquals(0, engine.downloads)
    }

    @Test fun `prepare is ready when the target model is installed and downloads nothing`() = runTest {
        val engine = MutableModelEngine()
        val result = MlKitTranslationProvider(engine).prepare(request())
        assertEquals(ProviderPrepareResult.Ready, result)
        assertEquals(0, engine.downloads)
    }

    @Test fun `prepare downloads the target model once when allowed`() = runTest {
        val engine = MutableModelEngine(modelReady = false, downloadSucceeds = true, downloadEnablesModel = true)
        val result = MlKitTranslationProvider(engine, allowModelDownload = true).prepare(request(target = "de"))
        assertEquals(ProviderPrepareResult.Ready, result)
        assertEquals(1, engine.downloads)
        assertEquals("de", engine.lastTargetDownloaded)
    }

    @Test fun `prepare refuses to download when model download is disabled`() = runTest {
        val engine = MutableModelEngine(modelReady = false)
        val result = MlKitTranslationProvider(engine, allowModelDownload = false).prepare(request())
        val notReady = result as ProviderPrepareResult.NotReady
        assertEquals(TranslationFailureKind.MODEL_DOWNLOAD_REQUIRED, notReady.failure.kind)
        assertFalse(notReady.failure.retryable)
        assertEquals(0, engine.downloads)
    }

    @Test fun `prepare reports failed download and unready model as retryable model download failure`() = runTest {
        val failing = MutableModelEngine(modelReady = false, downloadSucceeds = false)
        val failedResult = MlKitTranslationProvider(failing).prepare(request()) as ProviderPrepareResult.NotReady
        assertEquals(TranslationFailureKind.MODEL_DOWNLOAD_FAILED, failedResult.failure.kind)
        assertTrue(failedResult.failure.retryable)

        val unready = MutableModelEngine(modelReady = false, downloadSucceeds = true, downloadEnablesModel = false)
        val unreadyResult = MlKitTranslationProvider(unready).prepare(request()) as ProviderPrepareResult.NotReady
        assertEquals(TranslationFailureKind.MODEL_DOWNLOAD_FAILED, unreadyResult.failure.kind)
        assertTrue(unreadyResult.failure.retryable)
    }

    @Test fun `prepare throws no failure with unsupported languages or auto source`() = runTest {
        val engine = MutableModelEngine()
        val provider = MlKitTranslationProvider(engine)

        val unsupported = provider.prepare(request(source = "ja", target = "en")) as ProviderPrepareResult.NotReady
        assertEquals(TranslationFailureKind.UNSUPPORTED_LANGUAGE, unsupported.failure.kind)
        val unsupportedTarget = provider.prepare(request(source = "fr", target = "ja")) as ProviderPrepareResult.NotReady
        assertEquals(TranslationFailureKind.UNSUPPORTED_LANGUAGE, unsupportedTarget.failure.kind)
        val auto = provider.prepare(request(source = "auto")) as ProviderPrepareResult.NotReady
        assertEquals(TranslationFailureKind.SOURCE_LANGUAGE_REQUIRED, auto.failure.kind)

        engine.supportsAutoDetectSource.let { }
        val autoDetecting = MutableModelEngine(supportsAutoDetectSource = true)
        val autoResult = MlKitTranslationProvider(autoDetecting).prepare(request(source = "auto"))
        assertTrue(autoResult is ProviderPrepareResult.NotReady)
        assertEquals(0, engine.downloads)
    }

    @Test fun `prepare reports engine unavailable before touching models`() = runTest {
        val engine = MutableModelEngine(available = false, modelReady = false)
        val result = MlKitTranslationProvider(engine).prepare(request()) as ProviderPrepareResult.NotReady
        assertEquals(TranslationFailureKind.ENGINE_UNAVAILABLE, result.failure.kind)
        assertEquals(0, engine.downloads)
    }

    @Test fun `translate returns engine output for a supported pair`() = runTest {
        val engine = MutableModelEngine()
        val outcome = MlKitTranslationProvider(engine).translate(request(texts = listOf("bonjour", "monde")))
        val translated = outcome as ProviderOutcome.Translated
        assertEquals(listOf("[fr->en] bonjour", "[fr->en] monde"), translated.texts)
        assertEquals(1, engine.translateCalls)
    }

    @Test fun `translate rejects auto and unsupported pairs without calling the engine`() = runTest {
        val engine = MutableModelEngine()
        val provider = MlKitTranslationProvider(engine)
        val auto = provider.translate(request(source = "auto")) as ProviderOutcome.Failed
        assertEquals(TranslationFailureKind.UNSUPPORTED_LANGUAGE, auto.failure.kind)
        val unknown = provider.translate(request(target = "ja")) as ProviderOutcome.Failed
        assertEquals(TranslationFailureKind.UNSUPPORTED_LANGUAGE, unknown.failure.kind)
        assertEquals(0, engine.translateCalls)
    }

    @Test fun `close releases the engine`() {
        val engine = MutableModelEngine()
        MlKitTranslationProvider(engine).close()
        assertEquals(1, engine.closeCalls)
    }

    @Test fun `registry with working engine translates on device and does not hand off`() = runTest {
        val engine = MutableModelEngine()
        val registry = TranslateProviders.default(engine)
        val result = registry.translate(
            TranslationJob("fr", "en", listOf("bonjour"), "https://example.org/a"),
        )
        val translated = result as TranslationResult.Translated
        assertEquals("mlkit-translate", translated.providerId)
        assertEquals(listOf("[fr->en] bonjour"), translated.texts)
        assertEquals(0, engine.downloads)
    }

    @Test fun `registry falls back to handoff when engine is unavailable or download fails`() = runTest {
        val unavailableEngine = MutableModelEngine(available = false)
        val first = TranslateProviders.default(unavailableEngine)
            .translate(TranslationJob("fr", "en", listOf("bonjour"), "https://example.org/a"))
        assertTrue(first is TranslationResult.HandoffRequired)
        assertEquals(
            listOf("mlkit-translate", ExternalHandoffProvider.ID),
            (first as TranslationResult.HandoffRequired).attemptedProviderIds,
        )

        val failingDownload = MutableModelEngine(modelReady = false, downloadSucceeds = false)
        val second = TranslateProviders.default(failingDownload)
            .translate(TranslationJob("fr", "en", listOf("bonjour"), "https://example.org/a"))
        val required = second as TranslationResult.HandoffRequired
        assertEquals(TranslationFailureKind.MODEL_DOWNLOAD_FAILED, required.lastFailure?.kind)
        assertEquals(1, failingDownload.downloads)
    }

    @Test fun `registry falls back to handoff when the engine throws`() = runTest {
        val engine = MutableModelEngine()
        engine.translateResult = null
        val throwing = object : OnDeviceTranslationEngine {
            override val id: String = "throwing-mlkit"
            override val supportedLanguages: Set<String> = setOf("en", "fr")
            override val supportsAutoDetectSource: Boolean = false
            override suspend fun isAvailable(): Boolean = true
            override suspend fun isModelReady(targetLanguage: String): Boolean = true
            override suspend fun downloadModel(targetLanguage: String): Boolean = true
            override suspend fun translate(
                sourceLanguage: String,
                targetLanguage: String,
                texts: List<String>,
            ): List<String> = throw IllegalStateException("native crash")
        }
        val result = TranslateProviders.default(throwing)
            .translate(TranslationJob("fr", "en", listOf("bonjour"), "https://example.org/a"))
        val required = result as TranslationResult.HandoffRequired
        assertEquals(TranslationFailureKind.PROVIDER_FAILED, required.lastFailure?.kind)
        assertFalse(required.toString().contains("native crash"))
    }

    @Test fun `on device translation of a multi block page keeps order and block count`() = runTest {
        val engine = MutableModelEngine()
        val registry = TranslateProviders.default(engine)
        val result = registry.translate(
            TranslationJob("fr", "en", listOf("un", "deux", "trois")),
        ) as TranslationResult.Translated
        assertEquals(listOf("[fr->en] un", "[fr->en] deux", "[fr->en] trois"), result.texts)
    }
}
