package com.hyperdm.browser.translate

/**
 * Engine seam between the provider contract and an on-device translation SDK.
 *
 * The production implementation is an ML Kit translation adapter bound by the app composer
 * (see the integration notes delivered with this module). Keeping the SDK behind this interface
 * keeps `:browser` free of ML Kit types and lets the contract, fallback chain, timeouts and state
 * machine be verified on the JVM without native libraries.
 */
interface OnDeviceTranslationEngine {
    val id: String

    /** Language codes with an on-device model; lowercase tags such as `en`, `de`, `zh`. */
    val supportedLanguages: Set<String>

    /** Whether the engine can identify the source language on its own. */
    val supportsAutoDetectSource: Boolean

    /** True when the engine is installed and initialized; must not download models or use the network. */
    suspend fun isAvailable(): Boolean

    /** True when the model needed to translate into [targetLanguage] is present locally. */
    suspend fun isModelReady(targetLanguage: String): Boolean

    /**
     * Downloads the model for [targetLanguage] or returns false when the download cannot start
     * or fails. Implementations must cancel cooperatively and must not receive page text.
     */
    suspend fun downloadModel(targetLanguage: String): Boolean

    /**
     * Translates [texts] from [sourceLanguage] into [targetLanguage] entirely on device.
     * The returned list must contain one entry per input text.
     */
    suspend fun translate(
        sourceLanguage: String,
        targetLanguage: String,
        texts: List<String>,
    ): List<String>

    /** Releases engine resources; safe to call more than once. */
    fun close() = Unit
}

/**
 * On-device provider backed by [engine].
 *
 * The provider never sends page text to a network service: text passes only to
 * [OnDeviceTranslationEngine.translate]. Model readiness is checked in [prepare], which may
 * download the target-language model when [allowModelDownload] is true. When the engine is
 * unavailable, times out, lacks a language, or the model cannot be downloaded, the provider
 * returns a typed failure so [TranslationProviderRegistry] can fall through to external handoff.
 */
class MlKitTranslationProvider(
    private val engine: OnDeviceTranslationEngine,
    private val allowModelDownload: Boolean = true,
) : TranslationProvider {

    override val id: String = engine.id

    override val displayName: String = "On-device translation"

    override val cost: ProviderCost = ProviderCost.FREE

    override val privacy: ProviderPrivacy = ProviderPrivacy.ON_DEVICE

    override val handlesPageText: Boolean = true

    override val supportsAutoDetectSource: Boolean
        get() = engine.supportsAutoDetectSource

    override suspend fun availability(): ProviderAvailability =
        if (engine.isAvailable()) {
            ProviderAvailability.Ready
        } else {
            ProviderAvailability.Unavailable(ProviderUnavailableReason.ENGINE_ERROR)
        }

    override suspend fun prepare(request: ProviderTranslationRequest): ProviderPrepareResult {
        if (TranslationLanguages.isAuto(request.sourceLanguage)) {
            return notReady(
                kind = if (engine.supportsAutoDetectSource) {
                    TranslationFailureKind.PROVIDER_FAILED
                } else {
                    TranslationFailureKind.SOURCE_LANGUAGE_REQUIRED
                },
            )
        }
        if (request.sourceLanguage !in engine.supportedLanguages ||
            request.targetLanguage !in engine.supportedLanguages
        ) {
            return notReady(TranslationFailureKind.UNSUPPORTED_LANGUAGE)
        }
        if (!engine.isAvailable()) {
            return notReady(TranslationFailureKind.ENGINE_UNAVAILABLE)
        }
        if (engine.isModelReady(request.targetLanguage)) {
            return ProviderPrepareResult.Ready
        }
        if (!allowModelDownload) {
            return notReady(TranslationFailureKind.MODEL_DOWNLOAD_REQUIRED)
        }
        val downloaded = runCatching { engine.downloadModel(request.targetLanguage) }.getOrDefault(false)
        return if (downloaded) {
            if (engine.isModelReady(request.targetLanguage)) {
                ProviderPrepareResult.Ready
            } else {
                notReady(TranslationFailureKind.MODEL_DOWNLOAD_FAILED, retryable = true)
            }
        } else {
            notReady(TranslationFailureKind.MODEL_DOWNLOAD_FAILED, retryable = true)
        }
    }

    override suspend fun translate(request: ProviderTranslationRequest): ProviderOutcome {
        if (TranslationLanguages.isAuto(request.sourceLanguage) ||
            request.sourceLanguage !in engine.supportedLanguages ||
            request.targetLanguage !in engine.supportedLanguages
        ) {
            return ProviderOutcome.Failed(
                translationFailure(TranslationFailureKind.UNSUPPORTED_LANGUAGE),
            )
        }
        val translated = engine.translate(
            request.sourceLanguage,
            request.targetLanguage,
            request.texts,
        )
        return ProviderOutcome.Translated(translated)
    }

    override fun close() {
        engine.close()
    }

    private fun notReady(
        kind: TranslationFailureKind,
        retryable: Boolean = false,
    ): ProviderPrepareResult = ProviderPrepareResult.NotReady(
        TranslationFailure(kind = kind, retryable = retryable),
    )
}
