package com.hyperdm.app.features.translate.router

import com.hyperdm.browser.translate.OnDeviceTranslationEngine
import kotlinx.coroutines.CancellationException

/**
 * Availability of the on-device ML Kit translation model for one target language.
 *
 * Language tags are the normalized codes from
 * [com.hyperdm.browser.translate.TranslationLanguages] (the 59 ML Kit model codes).
 */
sealed interface ModelAvailability {
    /** Not checked yet. */
    data object Unknown : ModelAvailability

    /** The model is present locally and on-device translation can start. */
    data object Available : ModelAvailability

    /** The engine supports the language but the model has not been downloaded yet. */
    data object NeedsDownload : ModelAvailability

    /** A model download is running; [progress] is 0..100 or [INDETERMINATE]. */
    data class Downloading(val progress: Int) : ModelAvailability {
        init {
            require(progress in INDETERMINATE..100) { "progress must be in -1..100" }
        }

        companion object {
            const val INDETERMINATE: Int = -1
        }
    }

    /** On-device translation cannot be used for this language right now. */
    data class Unavailable(val reason: ModelUnavailableReason) : ModelAvailability
}

/** Fixed, text-free reasons why the on-device model route is not usable. */
enum class ModelUnavailableReason {
    MLKIT_DISABLED,
    LANGUAGE_NOT_SUPPORTED,
    ENGINE_UNAVAILABLE,
    DOWNLOAD_NOT_ALLOWED,
    DOWNLOAD_FAILED,
}

/** Result of asking the router to make sure an on-device model is present. */
sealed interface ModelDownloadOutcome {
    data object AlreadyAvailable : ModelDownloadOutcome
    data object Downloaded : ModelDownloadOutcome
    data class Unavailable(val reason: ModelUnavailableReason) : ModelDownloadOutcome
}

/**
 * Port over ML Kit model state for the router.
 *
 * The router never calls ML Kit directly. Implementations must not receive page text, must not
 * log, and must propagate coroutine cancellation. [download] reports progress in -1..100 and
 * returns true only when the model is ready afterwards.
 */
interface MlKitModelStatus {
    /** Language codes with an on-device model; lowercase tags such as `en`, `de`, `zh`. */
    val supportedLanguages: Set<String>

    /** Cheap readiness check for [targetLanguage]; must not download or use the network. */
    suspend fun availability(targetLanguage: String): ModelAvailability

    /** Downloads the model for [targetLanguage] or returns false when it cannot be delivered. */
    suspend fun download(targetLanguage: String, onProgress: (Int) -> Unit): Boolean

    /** Releases engine/binding resources; safe to call more than once. */
    fun close() = Unit
}

/**
 * [MlKitModelStatus] backed by W14-06's [OnDeviceTranslationEngine] seam, so the router reuses
 * the provider contract instead of talking to ML Kit. The app binds the concrete engine (the
 * thin ML Kit adapter described in the W14-06 integration notes) once and passes it to both
 * [com.hyperdm.browser.translate.MlKitTranslationProvider] and this adapter.
 *
 * ML Kit's model download API reports no granular progress, so [download] emits 0 on start and
 * 100 once the engine reports the model ready.
 */
class EngineMlKitModelStatus(
    private val engine: OnDeviceTranslationEngine,
) : MlKitModelStatus {

    override val supportedLanguages: Set<String> = engine.supportedLanguages

    override suspend fun availability(targetLanguage: String): ModelAvailability {
        if (targetLanguage !in supportedLanguages) {
            return ModelAvailability.Unavailable(ModelUnavailableReason.LANGUAGE_NOT_SUPPORTED)
        }
        return try {
            when {
                !engine.isAvailable() -> ModelAvailability.Unavailable(ModelUnavailableReason.ENGINE_UNAVAILABLE)
                engine.isModelReady(targetLanguage) -> ModelAvailability.Available
                else -> ModelAvailability.NeedsDownload
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Throwable) {
            ModelAvailability.Unavailable(ModelUnavailableReason.ENGINE_UNAVAILABLE)
        }
    }

    override suspend fun download(targetLanguage: String, onProgress: (Int) -> Unit): Boolean {
        if (targetLanguage !in supportedLanguages) return false
        onProgress(0)
        val downloaded = try {
            engine.downloadModel(targetLanguage)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Throwable) {
            false
        }
        if (!downloaded) return false
        val ready = try {
            engine.isModelReady(targetLanguage)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Throwable) {
            false
        }
        if (!ready) return false
        onProgress(100)
        return true
    }

    /** The engine is owned and closed by the bound provider; nothing to release here. */
    override fun close() = Unit
}
