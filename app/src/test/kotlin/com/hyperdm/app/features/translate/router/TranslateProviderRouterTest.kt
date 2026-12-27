package com.hyperdm.app.features.translate.router

import com.google.common.truth.Truth.assertThat
import com.hyperdm.browser.translate.ExternalHandoffProvider
import com.hyperdm.browser.translate.MlKitTranslationProvider
import com.hyperdm.browser.translate.PageTextBlock
import com.hyperdm.browser.translate.TranslationFailureKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

class TranslateProviderRouterTest {

    private fun router(
        engine: FakeTranslationEngine? = null,
        modelStatus: MlKitModelStatus? = engine?.let { EngineMlKitModelStatus(it) },
        config: TranslateRouterConfig = TranslateRouterConfig(),
        includeHandoff: Boolean = true,
    ): TranslateProviderRouter = TranslateProviderRouter(
        config = config,
        onDeviceProvider = engine?.let {
            MlKitTranslationProvider(it, allowModelDownload = config.allowModelDownload)
        },
        handoffProvider = if (includeHandoff) ExternalHandoffProvider() else null,
        modelStatus = modelStatus,
    )

    // --- Route selection ---------------------------------------------------------------

    @Test
    fun `on-device route is selected when the target model is available`() = runTest {
        val engine = FakeTranslationEngine().apply { readyLanguages += "de" }
        val router = router(engine)

        val route = router.refreshRoute("de")

        assertThat(route).isInstanceOf(TranslateRoute.OnDevice::class.java)
        val onDevice = route as TranslateRoute.OnDevice
        assertThat(onDevice.provider.id).isEqualTo("mlkit-on-device")
        assertThat(onDevice.provider.displayName).isEqualTo(TranslateProviderLabels.ON_DEVICE)
        assertThat(onDevice.provider.onDevice).isTrue()
        assertThat(onDevice.model).isEqualTo(ModelAvailability.Available)
        val state = router.state.value
        assertThat(state.route).isEqualTo(route)
        assertThat(state.targetLanguage).isEqualTo("de")
        assertThat(state.modelAvailability["de"]).isEqualTo(ModelAvailability.Available)
        assertThat(state.providers.map { it.id })
            .containsExactly("mlkit-on-device", "external-handoff").inOrder()
    }

    @Test
    fun `needs-download falls back to external handoff and exposes model state`() = runTest {
        val engine = FakeTranslationEngine()
        val router = router(engine)

        val route = router.refreshRoute("de")

        assertThat(route).isInstanceOf(TranslateRoute.ExternalHandoff::class.java)
        val handoff = route as TranslateRoute.ExternalHandoff
        assertThat(handoff.provider.id).isEqualTo("external-handoff")
        assertThat(handoff.provider.displayName).isEqualTo(TranslateProviderLabels.EXTERNAL_HANDOFF)
        assertThat(handoff.provider.onDevice).isFalse()
        assertThat(handoff.model).isEqualTo(ModelAvailability.NeedsDownload)
        assertThat(router.state.value.modelAvailability["de"]).isEqualTo(ModelAvailability.NeedsDownload)
    }

    @Test
    fun `model availability query caches per language without disturbing the active route`() = runTest {
        val engine = FakeTranslationEngine().apply { readyLanguages += "de" }
        val status = FakeMlKitModelStatus().apply {
            availabilityByLanguage["de"] = ModelAvailability.Available
            availabilityByLanguage["fr"] = ModelAvailability.NeedsDownload
        }
        val router = router(engine = engine, modelStatus = status)
        router.refreshRoute("de")

        val availability = router.modelAvailability("fr")

        assertThat(availability).isEqualTo(ModelAvailability.NeedsDownload)
        val state = router.state.value
        assertThat(state.modelAvailability["fr"]).isEqualTo(ModelAvailability.NeedsDownload)
        assertThat(state.targetLanguage).isEqualTo("de")
        assertThat(state.route).isInstanceOf(TranslateRoute.OnDevice::class.java)
    }

    @Test
    fun `invalid target language yields typed invalid language`() = runTest {
        val engine = FakeTranslationEngine().apply { readyLanguages += "de" }
        val router = router(engine)

        val route = router.refreshRoute("zz")
        assertThat(route).isEqualTo(TranslateRoute.Disabled(TranslateUnavailableReason.INVALID_LANGUAGE))

        val result = router.translate("hello", "en", "zz")
        assertThat(result).isEqualTo(
            RouterTranslateResult.Unavailable(
                TranslateUnavailableReason.INVALID_LANGUAGE,
                ModelAvailability.Unknown,
            ),
        )
        val blocks = router.translateBlocks(listOf(PageTextBlock(1, "hello")), "en", "zz")
        assertThat(blocks).isEqualTo(
            RouterBlocksResult.Unavailable(
                TranslateUnavailableReason.INVALID_LANGUAGE,
                ModelAvailability.Unknown,
            ),
        )
        assertThat(engine.translateCalls).isEqualTo(0)
    }

    @Test
    fun `refreshRoute never throws when the model status throws`() = runTest {
        val status = FakeMlKitModelStatus().apply {
            availabilityException = IllegalStateException("engine exploded")
        }
        val router = router(engine = FakeTranslationEngine(), modelStatus = status)

        val route = router.refreshRoute("de")

        assertThat(route).isInstanceOf(TranslateRoute.ExternalHandoff::class.java)
        assertThat((route as TranslateRoute.ExternalHandoff).model)
            .isEqualTo(ModelAvailability.Unavailable(ModelUnavailableReason.ENGINE_UNAVAILABLE))
        assertThat(router.state.value.modelAvailability["de"])
            .isEqualTo(ModelAvailability.Unavailable(ModelUnavailableReason.ENGINE_UNAVAILABLE))
    }

    @Test
    fun `missing model status fails closed to external handoff`() = runTest {
        val engine = FakeTranslationEngine().apply { readyLanguages += "de" }
        val router = router(engine = engine, modelStatus = null)

        val route = router.refreshRoute("de")
        assertThat(route).isInstanceOf(TranslateRoute.ExternalHandoff::class.java)

        val result = router.translate("hello", "en", "de", "https://example.com/a")
        assertThat(result).isInstanceOf(RouterTranslateResult.HandoffRequired::class.java)
        assertThat(engine.translateCalls).isEqualTo(0)
    }

    @Test
    fun `both routes unavailable returns typed disabled and unavailable states`() = runTest {
        val engine = FakeTranslationEngine().apply { available = false }
        val router = router(engine = engine, config = TranslateRouterConfig(externalHandoffEnabled = false))

        val route = router.refreshRoute("de")
        assertThat(route).isEqualTo(
            TranslateRoute.Disabled(TranslateUnavailableReason.ON_DEVICE_UNAVAILABLE),
        )

        val result = router.translate("hello", "en", "de")
        assertThat(result).isEqualTo(
            RouterTranslateResult.Unavailable(
                TranslateUnavailableReason.ON_DEVICE_UNAVAILABLE,
                ModelAvailability.Unavailable(ModelUnavailableReason.ENGINE_UNAVAILABLE),
            ),
        )
        assertThat(engine.translateCalls).isEqualTo(0)
    }

    @Test
    fun `all routes disabled by config returns router disabled`() = runTest {
        val engine = FakeTranslationEngine().apply { readyLanguages += "de" }
        val router = router(
            engine = engine,
            config = TranslateRouterConfig(mlKitEnabled = false, externalHandoffEnabled = false),
        )

        assertThat(router.providers).isEmpty()
        val route = router.refreshRoute("de")
        assertThat(route).isEqualTo(TranslateRoute.Disabled(TranslateUnavailableReason.ROUTER_DISABLED))
        val result = router.translate("hello", "en", "de")
        assertThat(result).isInstanceOf(RouterTranslateResult.Unavailable::class.java)
        assertThat((result as RouterTranslateResult.Unavailable).reason)
            .isEqualTo(TranslateUnavailableReason.ROUTER_DISABLED)
        assertThat(engine.translateCalls).isEqualTo(0)
    }

    @Test
    fun `H6 flag disables ml kit and selects the handoff fallback`() = runTest {
        val engine = FakeTranslationEngine().apply { readyLanguages += "de" }
        val router = router(engine = engine, config = TranslateRouterConfig(mlKitEnabled = false))

        assertThat(router.providers.map { it.id }).containsExactly("external-handoff")

        val route = router.refreshRoute("de")
        assertThat(route).isInstanceOf(TranslateRoute.ExternalHandoff::class.java)

        val result = router.translate("hello", "en", "de", "https://example.com/article")
        assertThat(result).isInstanceOf(RouterTranslateResult.HandoffRequired::class.java)
        val handoff = result as RouterTranslateResult.HandoffRequired
        assertThat(handoff.provider.id).isEqualTo("external-handoff")
        assertThat(handoff.failureKind).isNull()
        assertThat(handoff.handoff.serviceHost).isEqualTo("translate.google.com")
        assertThat(engine.translateCalls).isEqualTo(0)
        assertThat(engine.downloadModelCalls).isEqualTo(0)
    }

    @Test
    fun `descriptors expose provider identity and honor config`() = runTest {
        val engine = FakeTranslationEngine()
        val full = router(engine)
        assertThat(full.providers.map { it.id })
            .containsExactly("mlkit-on-device", "external-handoff").inOrder()
        assertThat(full.descriptorFor("external-handoff")?.displayName)
            .isEqualTo(TranslateProviderLabels.EXTERNAL_HANDOFF)
        assertThat(full.descriptorFor("mlkit-on-device")?.onDevice).isTrue()
        assertThat(full.descriptorFor("missing")).isNull()

        val noHandoff = router(engine, config = TranslateRouterConfig(externalHandoffEnabled = false))
        assertThat(noHandoff.providers.map { it.id }).containsExactly("mlkit-on-device")
        assertThat(noHandoff.descriptorFor("external-handoff")).isNull()

        val noMlKit = router(engine, config = TranslateRouterConfig(mlKitEnabled = false))
        assertThat(noMlKit.providers.map { it.id }).containsExactly("external-handoff")
        assertThat(noMlKit.descriptorFor("mlkit-on-device")).isNull()
    }

    // --- Translation -------------------------------------------------------------------

    @Test
    fun `on-device translate returns translated text and keeps text on device`() = runTest {
        val engine = FakeTranslationEngine().apply { readyLanguages += "de" }
        val router = router(engine)

        val result = router.translate("hello world", "en", "de")

        assertThat(result).isInstanceOf(RouterTranslateResult.Translated::class.java)
        val translated = result as RouterTranslateResult.Translated
        assertThat(translated.texts).containsExactly("T:hello world")
        assertThat(translated.provider.id).isEqualTo("mlkit-on-device")
        assertThat(translated.provider.onDevice).isTrue()
        assertThat(engine.lastTranslatedTexts).containsExactly("hello world")
        assertThat(engine.lastTranslatedSource).isEqualTo("en")
        assertThat(engine.lastTranslatedTarget).isEqualTo("de")
    }

    @Test
    fun `ml kit translation failure falls back to a typed handoff offer without leaking page data`() = runTest {
        val engine = FakeTranslationEngine().apply {
            readyLanguages += "de"
            translateBehaviour = { _, _, _ ->
                throw IllegalStateException("PRIVATE_PAGE_TEXT_123 https://example.com/p?token=super-secret")
            }
        }
        val router = router(engine)

        val result = router.translate(
            text = "PRIVATE_PAGE_TEXT_123",
            sourceLanguage = "en",
            targetLanguage = "de",
            pageUrl = "https://example.com/p?token=super-secret&keep=yes",
        )

        assertThat(result).isInstanceOf(RouterTranslateResult.HandoffRequired::class.java)
        val handoff = result as RouterTranslateResult.HandoffRequired
        assertThat(handoff.provider.id).isEqualTo("external-handoff")
        assertThat(handoff.failureKind).isEqualTo(TranslationFailureKind.PROVIDER_FAILED)
        assertThat(handoff.handoff.url).contains("translate.google.com")
        assertThat(handoff.handoff.url).doesNotContain("super-secret")
        assertThat(handoff.handoff.url).contains("keep%3Dyes")
        assertThat(result.toString()).doesNotContain("PRIVATE_PAGE_TEXT_123")
        assertThat(result.toString()).doesNotContain("super-secret")
    }

    @Test
    fun `ml kit failure with handoff disabled returns a typed failure`() = runTest {
        val engine = FakeTranslationEngine().apply {
            readyLanguages += "de"
            translateBehaviour = { _, _, _ -> throw IllegalStateException("SEKRET_TEXT https://example.com/x") }
        }
        val router = router(engine, config = TranslateRouterConfig(externalHandoffEnabled = false))

        val result = router.translate("SEKRET_TEXT", "en", "de", "https://example.com/x")

        assertThat(result).isInstanceOf(RouterTranslateResult.Failed::class.java)
        val failed = result as RouterTranslateResult.Failed
        assertThat(failed.failure.kind).isEqualTo(TranslationFailureKind.PROVIDER_FAILED)
        assertThat(failed.failure.providerId).isEqualTo("mlkit-on-device")
        assertThat(failed.attemptedProviders.map { it.id }).containsExactly("mlkit-on-device")
        assertThat(result.toString()).doesNotContain("SEKRET_TEXT")
        assertThat(result.toString()).doesNotContain("example.com")
    }

    @Test
    fun `external handoff route never sends page text to the on-device provider`() = runTest {
        val engine = FakeTranslationEngine()
        val router = router(engine)

        val result = router.translate(
            text = "PAGE_BODY_TEXT_SHOULD_NOT_LEAVE_OR_TRANSLATE",
            sourceLanguage = "en",
            targetLanguage = "de",
            pageUrl = "https://example.com/secret-page?token=abc123&lang=en",
        )

        assertThat(result).isInstanceOf(RouterTranslateResult.HandoffRequired::class.java)
        val handoff = result as RouterTranslateResult.HandoffRequired
        assertThat(handoff.provider.id).isEqualTo("external-handoff")
        assertThat(handoff.failureKind).isNull()
        assertThat(handoff.handoff.url).contains("https%3A%2F%2Fexample.com%2Fsecret-page")
        assertThat(handoff.handoff.url).doesNotContain("token")
        assertThat(handoff.handoff.url).doesNotContain("abc123")
        assertThat(result.toString()).doesNotContain("PAGE_BODY_TEXT_SHOULD_NOT_LEAVE_OR_TRANSLATE")
        assertThat(engine.translateCalls).isEqualTo(0)
        assertThat(engine.downloadModelCalls).isEqualTo(0)
    }

    @Test
    fun `invalid source language yields typed invalid request failure`() = runTest {
        val engine = FakeTranslationEngine().apply { readyLanguages += "de" }
        val router = router(engine)

        val result = router.translate("hello", "xx", "de")

        assertThat(result).isInstanceOf(RouterTranslateResult.Failed::class.java)
        val failed = result as RouterTranslateResult.Failed
        assertThat(failed.failure.kind).isEqualTo(TranslationFailureKind.INVALID_REQUEST)
        assertThat(engine.translateCalls).isEqualTo(0)
    }

    @Test
    fun `translations and state never contain page text or raw urls`() = runTest {
        val secretText = "PRIVATE_PAGE_TEXT_123"
        val secretUrl = "https://example.com/private?token=super-secret-token"
        val engine = FakeTranslationEngine().apply {
            readyLanguages += "de"
            translateBehaviour = { _, _, _ -> throw IllegalStateException("$secretText $secretUrl") }
        }
        val router = router(engine, config = TranslateRouterConfig(externalHandoffEnabled = false))

        val route = router.refreshRoute("de")
        val result = router.translate(secretText, "en", "de", secretUrl)

        assertThat(route.toString()).doesNotContain(secretText)
        assertThat(route.toString()).doesNotContain("super-secret-token")
        assertThat(result).isInstanceOf(RouterTranslateResult.Failed::class.java)
        assertThat(result.toString()).doesNotContain(secretText)
        assertThat(result.toString()).doesNotContain("super-secret-token")
        assertThat(result.toString()).doesNotContain("example.com")
        assertThat(router.state.value.toString()).doesNotContain(secretText)
        assertThat(router.state.value.toString()).doesNotContain("super-secret-token")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `translate cancels cooperatively and propagates cancellation`() = runTest {
        val engine = FakeTranslationEngine().apply {
            readyLanguages += "de"
            translateBehaviour = { _, _, _ ->
                delay(5_000)
                listOf("late result")
            }
        }
        val router = router(engine)

        val job = launch { router.translate("hello", "en", "de") }
        runCurrent()
        assertThat(engine.translateCalls).isEqualTo(1)
        assertThat(job.isActive).isTrue()

        job.cancelAndJoin()

        assertThat(job.isCancelled).isTrue()
        assertThat(router.state.value.route).isInstanceOf(TranslateRoute.OnDevice::class.java)
    }

    // --- Model download ----------------------------------------------------------------

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `ensureModel downloads with progress updates state and switches route to on-device`() = runTest {
        val engine = FakeTranslationEngine()
        val status = FakeMlKitModelStatus().apply {
            availabilityByLanguage["de"] = ModelAvailability.NeedsDownload
            onDownloaded = { language -> engine.readyLanguages += language }
        }
        val router = router(engine = engine, modelStatus = status)
        assertThat(router.refreshRoute("de")).isInstanceOf(TranslateRoute.ExternalHandoff::class.java)

        val observed = mutableListOf<ModelAvailability>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            router.state.collect { snapshot ->
                observed += snapshot.modelAvailability["de"] ?: ModelAvailability.Unknown
            }
        }
        val progress = mutableListOf<Int>()

        val outcome = router.ensureModel("de") { progress += it }
        collector.cancelAndJoin()

        assertThat(outcome).isEqualTo(ModelDownloadOutcome.Downloaded)
        assertThat(progress).containsExactly(0, 25, 70, 100).inOrder()
        assertThat(observed).contains(ModelAvailability.Downloading(0))
        assertThat(observed).contains(ModelAvailability.Downloading(25))
        assertThat(observed).contains(ModelAvailability.Downloading(70))
        assertThat(observed).contains(ModelAvailability.Downloading(100))
        assertThat(observed.last()).isEqualTo(ModelAvailability.Available)
        val state = router.state.value
        assertThat(state.modelAvailability["de"]).isEqualTo(ModelAvailability.Available)
        assertThat(state.route).isInstanceOf(TranslateRoute.OnDevice::class.java)
        assertThat(router.translate("hello", "en", "de"))
            .isInstanceOf(RouterTranslateResult.Translated::class.java)
    }

    @Test
    fun `ensureModel returns already available without downloading`() = runTest {
        val engine = FakeTranslationEngine().apply { readyLanguages += "de" }
        val router = router(engine)

        val outcome = router.ensureModel("de")

        assertThat(outcome).isEqualTo(ModelDownloadOutcome.AlreadyAvailable)
        assertThat(engine.downloadModelCalls).isEqualTo(0)
    }

    @Test
    fun `ensureModel download failure reports unavailable and keeps fallback route`() = runTest {
        val engine = FakeTranslationEngine()
        val status = FakeMlKitModelStatus().apply {
            availabilityByLanguage["de"] = ModelAvailability.NeedsDownload
            downloadResult = false
        }
        val router = router(engine = engine, modelStatus = status)
        router.refreshRoute("de")

        val outcome = router.ensureModel("de")

        assertThat(outcome).isEqualTo(
            ModelDownloadOutcome.Unavailable(ModelUnavailableReason.DOWNLOAD_FAILED),
        )
        val state = router.state.value
        assertThat(state.modelAvailability["de"])
            .isEqualTo(ModelAvailability.Unavailable(ModelUnavailableReason.DOWNLOAD_FAILED))
        assertThat(state.route).isInstanceOf(TranslateRoute.ExternalHandoff::class.java)
        assertThat(engine.downloadModelCalls).isEqualTo(0)
    }

    @Test
    fun `ensureModel download failure with handoff disabled disables the route`() = runTest {
        val engine = FakeTranslationEngine()
        val status = FakeMlKitModelStatus().apply {
            availabilityByLanguage["de"] = ModelAvailability.NeedsDownload
            downloadResult = false
        }
        val router = router(
            engine = engine,
            modelStatus = status,
            config = TranslateRouterConfig(externalHandoffEnabled = false),
        )
        assertThat(router.refreshRoute("de"))
            .isEqualTo(TranslateRoute.Disabled(TranslateUnavailableReason.ON_DEVICE_UNAVAILABLE))

        val outcome = router.ensureModel("de")

        assertThat(outcome).isEqualTo(
            ModelDownloadOutcome.Unavailable(ModelUnavailableReason.DOWNLOAD_FAILED),
        )
        assertThat(router.state.value.route)
            .isEqualTo(TranslateRoute.Disabled(TranslateUnavailableReason.ON_DEVICE_UNAVAILABLE))
    }

    @Test
    fun `ensureModel rejects unsupported languages`() = runTest {
        val status = FakeMlKitModelStatus(supportedLanguages = setOf("en", "de"))
        val router = router(engine = FakeTranslationEngine(), modelStatus = status)

        assertThat(router.ensureModel("zz"))
            .isEqualTo(ModelDownloadOutcome.Unavailable(ModelUnavailableReason.LANGUAGE_NOT_SUPPORTED))
        assertThat(router.ensureModel("fr"))
            .isEqualTo(ModelDownloadOutcome.Unavailable(ModelUnavailableReason.LANGUAGE_NOT_SUPPORTED))
        assertThat(status.downloadCalls).isEqualTo(0)
    }

    @Test
    fun `ensureModel refuses when ml kit is disabled or downloads are not allowed`() = runTest {
        val engine = FakeTranslationEngine()
        val status = FakeMlKitModelStatus()
        val disabled = router(
            engine = engine,
            modelStatus = status,
            config = TranslateRouterConfig(mlKitEnabled = false),
        )
        assertThat(disabled.ensureModel("de"))
            .isEqualTo(ModelDownloadOutcome.Unavailable(ModelUnavailableReason.MLKIT_DISABLED))

        val noDownload = router(
            engine = engine,
            modelStatus = status,
            config = TranslateRouterConfig(allowModelDownload = false),
        )
        assertThat(noDownload.ensureModel("de"))
            .isEqualTo(ModelDownloadOutcome.Unavailable(ModelUnavailableReason.DOWNLOAD_NOT_ALLOWED))
        assertThat(status.downloadCalls).isEqualTo(0)
    }

    @Test
    fun `ensureModel propagates cancellation and restores needs download`() = runTest {
        val status = FakeMlKitModelStatus().apply {
            availabilityByLanguage["de"] = ModelAvailability.NeedsDownload
            downloadException = CancellationException("cancelled")
        }
        val router = router(engine = FakeTranslationEngine(), modelStatus = status)
        router.refreshRoute("de")

        val error = runCatching { router.ensureModel("de") }.exceptionOrNull()

        assertThat(error).isInstanceOf(CancellationException::class.java)
        assertThat(router.state.value.modelAvailability["de"]).isEqualTo(ModelAvailability.NeedsDownload)
    }

    // --- Chunked page translation ------------------------------------------------------

    @Test
    fun `translateBlocks chunks long blocks and preserves whitespace`() = runTest {
        val engine = FakeTranslationEngine().apply {
            readyLanguages += "de"
            translateBehaviour = { _, _, texts -> texts.map { "[$it]" } }
        }
        val router = router(engine)
        val longText = (1..400).joinToString(" ") { "word$it" }
        val shortText = " Hello   world  "
        val blocks = listOf(PageTextBlock(1, shortText), PageTextBlock(2, longText))

        val result = router.translateBlocks(blocks, "en", "de")

        assertThat(result).isInstanceOf(RouterBlocksResult.Translated::class.java)
        val translated = result as RouterBlocksResult.Translated
        assertThat(translated.provider.id).isEqualTo("mlkit-on-device")
        assertThat(translated.blocks.map { it.id }).containsExactly(1, 2).inOrder()
        assertThat(translated.blocks[0].text).isEqualTo("[ Hello   world  ]")
        val longResult = translated.blocks[1].text
        assertThat(longResult.replace("[", "").replace("]", "")).isEqualTo(longText)
        assertThat(longResult.count { it == '[' }).isGreaterThan(1)
    }

    @Test
    fun `translateBlocks batches under the block limit`() = runTest {
        val engine = FakeTranslationEngine().apply { readyLanguages += "de" }
        val router = router(engine)
        val blocks = (1..40).map { PageTextBlock(it, "block $it") }

        val result = router.translateBlocks(blocks, "en", "de")

        assertThat(result).isInstanceOf(RouterBlocksResult.Translated::class.java)
        val translated = result as RouterBlocksResult.Translated
        assertThat(translated.blocks.map { it.id }).isEqualTo((1..40).toList())
        assertThat(engine.lastBatchSizes).containsExactly(32, 8).inOrder()
    }

    @Test
    fun `translateBlocks on the handoff route returns a handoff without sending text`() = runTest {
        val engine = FakeTranslationEngine()
        val router = router(engine)
        val blocks = listOf(PageTextBlock(1, "BLOCK_SECRET_TEXT"))

        val result = router.translateBlocks(
            blocks = blocks,
            sourceLanguage = "en",
            targetLanguage = "de",
            pageUrl = "https://example.com/article?token=hidden",
        )

        assertThat(result).isInstanceOf(RouterBlocksResult.HandoffRequired::class.java)
        val handoff = result as RouterBlocksResult.HandoffRequired
        assertThat(handoff.provider.id).isEqualTo("external-handoff")
        assertThat(handoff.handoff.serviceHost).isEqualTo("translate.google.com")
        assertThat(handoff.handoff.url).doesNotContain("hidden")
        assertThat(result.toString()).doesNotContain("BLOCK_SECRET_TEXT")
        assertThat(engine.translateCalls).isEqualTo(0)
    }

    @Test
    fun `translateBlocks returns a typed failure when the provider fails and handoff is disabled`() = runTest {
        val engine = FakeTranslationEngine().apply {
            readyLanguages += "de"
            translateBehaviour = { _, _, _ -> throw IllegalStateException("engine failed") }
        }
        val router = router(engine, config = TranslateRouterConfig(externalHandoffEnabled = false))

        val result = router.translateBlocks(
            listOf(PageTextBlock(1, "hello")),
            "en",
            "de",
        )

        assertThat(result).isInstanceOf(RouterBlocksResult.Failed::class.java)
        val failed = result as RouterBlocksResult.Failed
        assertThat(failed.failure.kind).isEqualTo(TranslationFailureKind.PROVIDER_FAILED)
        assertThat(failed.attemptedProviders.map { it.id }).containsExactly("mlkit-on-device")
    }

    @Test
    fun `translateBlocks empty page returns a typed empty page failure`() = runTest {
        val engine = FakeTranslationEngine().apply { readyLanguages += "de" }
        val router = router(engine)

        val result = router.translateBlocks(emptyList(), "en", "de")

        assertThat(result).isInstanceOf(RouterBlocksResult.Failed::class.java)
        assertThat((result as RouterBlocksResult.Failed).failure.kind)
            .isEqualTo(TranslationFailureKind.EMPTY_PAGE)
        assertThat(engine.translateCalls).isEqualTo(0)
    }

    // --- Lifecycle ---------------------------------------------------------------------

    @Test
    fun `close releases providers and model status safely`() = runTest {
        val engine = FakeTranslationEngine().apply { readyLanguages += "de" }
        val status = FakeMlKitModelStatus()
        val router = router(engine = engine, modelStatus = status)
        router.refreshRoute("de")

        router.close()
        router.close()

        assertThat(engine.closeCalls).isEqualTo(2)
        assertThat(status.closeCalls).isEqualTo(2)
        assertThat(router.providers.map { it.id })
            .containsExactly("mlkit-on-device", "external-handoff").inOrder()
    }
}
