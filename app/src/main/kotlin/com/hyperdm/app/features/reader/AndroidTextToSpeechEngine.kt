package com.hyperdm.app.features.reader

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Real Android `TextToSpeech` adapter for read-aloud (2.1.17).
 *
 * Lifecycle: created with an application context, initialized on first use, and always released
 * through [shutdown] (idempotent). The engine keeps no audio files and writes no text to disk.
 * Callbacks are delivered on the platform's binder thread; [TtsController] is thread-safe.
 */
class AndroidTextToSpeechEngine(context: Context) : TextToSpeechEngine {

    private val appContext = context.applicationContext
    private val released = AtomicBoolean(false)
    private val initialized = AtomicBoolean(false)

    @Volatile
    private var listener: TextToSpeechEngine.Listener? = null

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var pendingLocale: Locale? = null

    @Volatile
    private var rate: Float = TtsSpeechRate.DEFAULT

    override fun setListener(listener: TextToSpeechEngine.Listener?) {
        this.listener = listener
    }

    override fun initialize(locale: Locale?) {
        if (released.get()) return
        pendingLocale = locale
        if (initialized.get()) {
            selectVoiceAndNotify()
            return
        }
        initialized.set(true)
        val engine = TextToSpeech(appContext) { status ->
            if (status != TextToSpeech.SUCCESS) {
                listener?.onEngineError(null, TextToSpeech.ERROR)
            } else {
                selectVoiceAndNotify()
            }
        }
        tts = engine
        try {
            engine.setSpeechRate(rate)
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    if (utteranceId != null) listener?.onUtteranceStarted(utteranceId)
                }

                override fun onDone(utteranceId: String?) {
                    if (utteranceId != null) listener?.onUtteranceDone(utteranceId)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    listener?.onEngineError(utteranceId, TextToSpeech.ERROR)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    listener?.onEngineError(utteranceId, errorCode)
                }

                override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                    if (utteranceId != null) listener?.onUtteranceRange(utteranceId, start, end)
                }
            })
        } catch (_: RuntimeException) {
            listener?.onEngineReady(false)
        }
    }

    private fun selectVoiceAndNotify() {
        val engine = tts ?: run {
            listener?.onEngineReady(false)
            return
        }
        if (released.get()) return
        val installed: List<Locale> = try {
            engine.availableLanguages.toList()
        } catch (_: RuntimeException) {
            emptyList()
        }
        val candidates = TtsLocaleFallback.candidates(
            requested = pendingLocale,
            defaultLocale = Locale.getDefault(),
            installed = installed,
        )
        var chosen: Locale? = null
        for (candidate in candidates) {
            val availability = try {
                engine.isLanguageAvailable(candidate)
            } catch (_: RuntimeException) {
                TextToSpeech.LANG_NOT_SUPPORTED
            }
            if (availability >= TextToSpeech.LANG_AVAILABLE) {
                val result = try {
                    engine.setLanguage(candidate)
                } catch (_: RuntimeException) {
                    TextToSpeech.LANG_NOT_SUPPORTED
                }
                if (result >= TextToSpeech.LANG_AVAILABLE) {
                    chosen = candidate
                    break
                }
            }
        }
        try {
            engine.setSpeechRate(rate)
        } catch (_: RuntimeException) {
            // Rate is best-effort; the engine keeps its previous value.
        }
        listener?.onEngineReady(chosen != null)
    }

    override fun speak(text: String, utteranceId: String, flush: Boolean): Boolean {
        if (released.get()) return false
        val engine = tts ?: return false
        val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val params = Bundle()
        val result = try {
            engine.speak(text, mode, params, utteranceId)
        } catch (_: RuntimeException) {
            return false
        }
        return result == TextToSpeech.SUCCESS
    }

    override fun setRate(rate: Float) {
        this.rate = TtsSpeechRate.coerce(rate)
        try {
            tts?.setSpeechRate(this.rate)
        } catch (_: RuntimeException) {
            // Best-effort; next initialize re-applies the stored rate.
        }
    }

    override fun stop() {
        try {
            tts?.stop()
        } catch (_: RuntimeException) {
            // Engine may already be shut down.
        }
    }

    override fun shutdown() {
        if (!released.compareAndSet(false, true)) return
        listener = null
        val engine = tts
        tts = null
        try {
            engine?.stop()
            engine?.shutdown()
        } catch (_: RuntimeException) {
            // Already gone.
        }
    }
}
