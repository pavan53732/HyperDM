package com.hyperdm.app.features.translate.router

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The adapter reuses W14-06's OnDeviceTranslationEngine seam; no Android/ML Kit types run here. */
class EngineMlKitModelStatusTest {

    private fun engine(supported: Set<String> = setOf("en", "de", "fr")): FakeTranslationEngine =
        FakeTranslationEngine(
            supportedLanguages = supported,
            id = "mlkit-on-device",
        )

    @Test
    fun `supported languages mirror the engine`() = runTest {
        val engine = engine()
        val status = EngineMlKitModelStatus(engine)
        assertThat(status.supportedLanguages).isEqualTo(setOf("en", "de", "fr"))
    }

    @Test
    fun `unsupported language is reported without touching the engine`() = runTest {
        val engine = engine()
        val status = EngineMlKitModelStatus(engine)
        assertThat(status.availability("ja"))
            .isEqualTo(ModelAvailability.Unavailable(ModelUnavailableReason.LANGUAGE_NOT_SUPPORTED))
        assertThat(engine.isAvailableCalls).isEqualTo(0)
        assertThat(engine.isModelReadyCalls).isEqualTo(0)
    }

    @Test
    fun `unavailable engine reports engine unavailable`() = runTest {
        val engine = engine().apply { available = false }
        val status = EngineMlKitModelStatus(engine)
        assertThat(status.availability("de"))
            .isEqualTo(ModelAvailability.Unavailable(ModelUnavailableReason.ENGINE_UNAVAILABLE))
    }

    @Test
    fun `ready model reports available`() = runTest {
        val engine = engine().apply { readyLanguages += "de" }
        val status = EngineMlKitModelStatus(engine)
        assertThat(status.availability("de")).isEqualTo(ModelAvailability.Available)
    }

    @Test
    fun `missing model reports needs download`() = runTest {
        val engine = engine()
        val status = EngineMlKitModelStatus(engine)
        assertThat(status.availability("de")).isEqualTo(ModelAvailability.NeedsDownload)
    }

    @Test
    fun `engine probe failure becomes engine unavailable`() = runTest {
        val engine = engine().apply { isModelReadyException = IllegalStateException("boom") }
        val status = EngineMlKitModelStatus(engine)
        assertThat(status.availability("de"))
            .isEqualTo(ModelAvailability.Unavailable(ModelUnavailableReason.ENGINE_UNAVAILABLE))
    }

    @Test
    fun `availability probe exception becomes engine unavailable`() = runTest {
        val engine = engine().apply { isAvailableException = IllegalStateException("boom") }
        val status = EngineMlKitModelStatus(engine)
        assertThat(status.availability("de"))
            .isEqualTo(ModelAvailability.Unavailable(ModelUnavailableReason.ENGINE_UNAVAILABLE))
    }

    @Test
    fun `availability propagates cancellation`() = runTest {
        val engine = engine().apply { isAvailableException = CancellationException("cancelled") }
        val status = EngineMlKitModelStatus(engine)
        val error = runCatching { status.availability("de") }.exceptionOrNull()
        assertThat(error).isInstanceOf(CancellationException::class.java)
    }

    @Test
    fun `download reports start and completion and makes model ready`() = runTest {
        val engine = engine()
        val status = EngineMlKitModelStatus(engine)
        val progress = mutableListOf<Int>()
        val downloaded = status.download("de") { progress += it }
        assertThat(downloaded).isTrue()
        assertThat(progress).containsExactly(0, 100).inOrder()
        assertThat(status.availability("de")).isEqualTo(ModelAvailability.Available)
    }

    @Test
    fun `failed download reports start only and returns false`() = runTest {
        val engine = engine().apply { downloadResult = false }
        val status = EngineMlKitModelStatus(engine)
        val progress = mutableListOf<Int>()
        val downloaded = status.download("de") { progress += it }
        assertThat(downloaded).isFalse()
        assertThat(progress).containsExactly(0)
        assertThat(status.availability("de")).isEqualTo(ModelAvailability.NeedsDownload)
    }

    @Test
    fun `download that returns true without a ready model fails closed`() = runTest {
        val engine = engine().apply { downloadResult = false }
        // Simulate an engine that claims success but the model is still not ready.
        val status = EngineMlKitModelStatus(
            object : com.hyperdm.browser.translate.OnDeviceTranslationEngine by engine {
                override val supportedLanguages: Set<String> = setOf("en", "de")
                override suspend fun downloadModel(targetLanguage: String): Boolean = true
                override suspend fun isModelReady(targetLanguage: String): Boolean = false
            },
        )
        val progress = mutableListOf<Int>()
        val downloaded = status.download("de") { progress += it }
        assertThat(downloaded).isFalse()
        assertThat(progress).containsExactly(0)
    }

    @Test
    fun `download exception returns false`() = runTest {
        val engine = engine().apply { downloadException = IllegalStateException("no network") }
        val status = EngineMlKitModelStatus(engine)
        val progress = mutableListOf<Int>()
        val downloaded = status.download("de") { progress += it }
        assertThat(downloaded).isFalse()
        assertThat(progress).containsExactly(0)
    }

    @Test
    fun `download propagates cancellation`() = runTest {
        val engine = engine().apply { downloadException = CancellationException("cancelled") }
        val status = EngineMlKitModelStatus(engine)
        val error = runCatching { status.download("de") {} }.exceptionOrNull()
        assertThat(error).isInstanceOf(CancellationException::class.java)
    }

    @Test
    fun `download rejects unsupported language without calling the engine`() = runTest {
        val engine = engine()
        val status = EngineMlKitModelStatus(engine)
        val progress = mutableListOf<Int>()
        val downloaded = status.download("ja") { progress += it }
        assertThat(downloaded).isFalse()
        assertThat(progress).isEmpty()
        assertThat(engine.downloadModelCalls).isEqualTo(0)
    }

    @Test
    fun `close is a no-op because the provider owns the engine`() = runTest {
        val status = EngineMlKitModelStatus(engine())
        status.close()
        status.close()
    }
}
