package com.hyperdm.app.features.translate.router

import com.hyperdm.browser.translate.OnDeviceTranslationEngine
import com.hyperdm.browser.translate.TranslationLanguages

/** JVM fake for W14-06's [OnDeviceTranslationEngine] seam; no ML Kit, no Android types. */
internal class FakeTranslationEngine(
    override val id: String = "mlkit-on-device",
    override val supportedLanguages: Set<String> = TranslationLanguages.ON_DEVICE,
    override val supportsAutoDetectSource: Boolean = false,
) : OnDeviceTranslationEngine {

    var available: Boolean = true
    val readyLanguages: MutableSet<String> = mutableSetOf()
    var isAvailableCalls: Int = 0
    var isModelReadyCalls: Int = 0
    var downloadModelCalls: Int = 0
    var translateCalls: Int = 0
    var closeCalls: Int = 0
    var lastBatchSizes: MutableList<Int> = mutableListOf()
    var lastTranslatedTexts: List<String> = emptyList()
    var lastTranslatedSource: String? = null
    var lastTranslatedTarget: String? = null

    var isAvailableException: Throwable? = null
    var isModelReadyException: Throwable? = null
    var downloadException: Throwable? = null
    var downloadResult: Boolean = true
    var onDownloadStart: (String) -> Unit = {}

    var translateBehaviour: suspend (String, String, List<String>) -> List<String> =
        { _, _, texts -> texts.map { "T:$it" } }

    override suspend fun isAvailable(): Boolean {
        isAvailableCalls++
        isAvailableException?.let { throw it }
        return available
    }

    override suspend fun isModelReady(targetLanguage: String): Boolean {
        isModelReadyCalls++
        isModelReadyException?.let { throw it }
        return targetLanguage in readyLanguages
    }

    override suspend fun downloadModel(targetLanguage: String): Boolean {
        downloadModelCalls++
        onDownloadStart(targetLanguage)
        downloadException?.let { throw it }
        if (downloadResult) readyLanguages += targetLanguage
        return downloadResult
    }

    override suspend fun translate(
        sourceLanguage: String,
        targetLanguage: String,
        texts: List<String>,
    ): List<String> {
        translateCalls++
        lastBatchSizes += texts.size
        lastTranslatedTexts = texts.toList()
        lastTranslatedSource = sourceLanguage
        lastTranslatedTarget = targetLanguage
        return translateBehaviour(sourceLanguage, targetLanguage, texts)
    }

    override fun close() {
        closeCalls++
    }
}

/** JVM fake for the router's [MlKitModelStatus] port with scripted download progress. */
internal class FakeMlKitModelStatus(
    override val supportedLanguages: Set<String> = TranslationLanguages.ON_DEVICE,
) : MlKitModelStatus {

    val availabilityByLanguage: MutableMap<String, ModelAvailability> = mutableMapOf()
    var availabilityException: Throwable? = null
    var availabilityCalls: Int = 0
    var downloadCalls: Int = 0
    var closeCalls: Int = 0
    var downloadStages: List<Int> = listOf(25, 70, 100)
    var downloadResult: Boolean = true
    var downloadException: Throwable? = null
    var onDownloaded: (String) -> Unit = {}
    var onDownloadStart: (String) -> Unit = {}

    override suspend fun availability(targetLanguage: String): ModelAvailability {
        availabilityCalls++
        availabilityException?.let { throw it }
        return availabilityByLanguage[targetLanguage] ?: ModelAvailability.NeedsDownload
    }

    override suspend fun download(targetLanguage: String, onProgress: (Int) -> Unit): Boolean {
        downloadCalls++
        onDownloadStart(targetLanguage)
        downloadException?.let { throw it }
        for (stage in downloadStages) onProgress(stage)
        if (!downloadResult) return false
        availabilityByLanguage[targetLanguage] = ModelAvailability.Available
        onDownloaded(targetLanguage)
        return true
    }

    override fun close() {
        closeCalls++
    }
}
