package com.hyperdm.app.features.translate

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.hyperdm.browser.translate.OnDeviceTranslationEngine
import com.hyperdm.browser.translate.TranslationLanguages
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * On-device translation engine backed by `com.google.mlkit:translate:17.0.3` (bundled engine,
 * on-demand language models).
 *
 * Privacy: page text only ever reaches the on-device [Translator.translate] native call. The
 * only network use is ML Kit's own model download for a target language
 * ([downloadModel] / [Translator.downloadModelIfNeeded]); no page text is passed to it.
 * Model downloads happen from Google's ML Kit model delivery service, which is why the
 * provider is offered behind the explicit user action in the translate bar and falls through
 * to the external handoff provider when a model cannot be obtained.
 */
class MlKitTranslateEngine(
    modelManagerOverride: RemoteModelManager? = null,
) : OnDeviceTranslationEngine {

    /** Resolved on first model call so constructing the engine never touches Play Services. */
    private val modelManager: RemoteModelManager by lazy {
        modelManagerOverride ?: RemoteModelManager.getInstance()
    }

    override val id: String = ID

    override val supportedLanguages: Set<String> = TranslationLanguages.ON_DEVICE

    override val supportsAutoDetectSource: Boolean = false

    private val translators = ConcurrentHashMap<String, Translator>()

    /** True: the engine is bundled in the APK and initialises without network access. */
    override suspend fun isAvailable(): Boolean = true

    override suspend fun isModelReady(targetLanguage: String): Boolean {
        val language = languageFor(targetLanguage) ?: return false
        val model = TranslateRemoteModel.Builder(language).build()
        return runCatching { modelManager.isModelDownloaded(model).awaitResult() }
            .getOrDefault(false)
    }

    override suspend fun downloadModel(targetLanguage: String): Boolean {
        val language = languageFor(targetLanguage) ?: return false
        val model = TranslateRemoteModel.Builder(language).build()
        return runCatching {
            modelManager.download(model, DownloadConditions.Builder().build()).awaitResult()
            true
        }.getOrDefault(false)
    }

    override suspend fun translate(
        sourceLanguage: String,
        targetLanguage: String,
        texts: List<String>,
    ): List<String> {
        if (texts.isEmpty()) return emptyList()
        val source = languageFor(sourceLanguage)
            ?: error("Unsupported translation source language.")
        val target = languageFor(targetLanguage)
            ?: error("Unsupported translation target language.")
        val translator = translators.computeIfAbsent("$source>$target") {
            Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(source)
                    .setTargetLanguage(target)
                    .build(),
            )
        }
        return withContext(Dispatchers.Default) {
            runCatching { translator.downloadModelIfNeeded().awaitResult() }
            texts.map { translator.translate(it).awaitResult() }
        }
    }

    override fun close() {
        translators.values.forEach { translator -> runCatching { translator.close() } }
        translators.clear()
    }

    companion object {
        const val ID = "mlkit-on-device"

        /**
         * Maps a normalized `:browser` language tag onto the ML Kit `TranslateLanguage`
         * constant. The contract uses the ML Kit model-metadata tag `iw` for Hebrew while
         * `TranslateLanguage.HEBREW` is `he`; every other tag matches verbatim.
         */
        internal fun languageFor(tag: String): String? {
            val mapped = when (tag) {
                "iw" -> TranslateLanguage.HEBREW
                else -> tag
            }
            return mapped.takeIf { it in TranslateLanguage.getAllLanguages() }
        }
    }
}

/** Awaits a Play Services [Task] without pulling `kotlinx-coroutines-play-services` into `:app`. */
private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        when {
            task.isSuccessful -> continuation.resume(task.result)
            task.isCanceled -> continuation.cancel()
            else -> continuation.resumeWithException(
                task.exception ?: IllegalStateException("ML Kit task failed."),
            )
        }
    }
}
