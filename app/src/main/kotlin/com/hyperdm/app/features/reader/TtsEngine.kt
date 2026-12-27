package com.hyperdm.app.features.reader

import java.util.Locale

/**
 * Thin seam over Android's `TextToSpeech` so the read-aloud state machine can be tested on the
 * plain JVM. Implementations never capture audio or persist text: they only hand text to the
 * platform engine and report lifecycle callbacks.
 */
interface TextToSpeechEngine {

    interface Listener {
        /** Engine finished initializing. [localeAvailable] is false when no usable voice exists. */
        fun onEngineReady(localeAvailable: Boolean)

        fun onUtteranceStarted(utteranceId: String)

        fun onUtteranceDone(utteranceId: String)

        /** Word-level progress reported by engines that support it (API 26+). */
        fun onUtteranceRange(utteranceId: String, start: Int, end: Int)

        /** [utteranceId] is null for engine-level failures (init, language, synthesis). */
        fun onEngineError(utteranceId: String?, code: Int)
    }

    fun setListener(listener: Listener?)

    /** Starts async initialization and selects the best voice for [locale] (or a fallback). */
    fun initialize(locale: Locale?)

    /** @return false when the engine rejected the request (not ready, too long, error). */
    fun speak(text: String, utteranceId: String, flush: Boolean): Boolean

    fun setRate(rate: Float)

    fun stop()

    /** Releases native resources; safe to call more than once. */
    fun shutdown()
}

/** Stable error ids surfaced to the UI; raw platform codes are kept for diagnostics only. */
enum class TtsErrorKind(val id: String) {
    ENGINE_UNAVAILABLE("engine-unavailable"),
    LANGUAGE_UNAVAILABLE("language-unavailable"),
    SYNTHESIS_FAILED("synthesis-failed"),
    NETWORK_REQUIRED("network-required"),
    INVALID_REQUEST("invalid-request"),
    UNKNOWN("unknown"),
    ;

    companion object {
        /**
         * Maps `TextToSpeech.ERROR_*` integers without importing Android in pure tests:
         * -3 SYNTHESIS, -2 SERVICE, -4 OUTPUT_MODEL, -5 NETWORK, -6 NETWORK_TIMEOUT,
         * -7 INVALID_REQUEST, -8 NOT_INSTALLED_YET.
         */
        fun fromPlatformCode(code: Int): TtsErrorKind = when (code) {
            -3, -4 -> SYNTHESIS_FAILED
            -5, -6 -> NETWORK_REQUIRED
            -7 -> INVALID_REQUEST
            -2, -1 -> ENGINE_UNAVAILABLE
            -8 -> LANGUAGE_UNAVAILABLE
            else -> UNKNOWN
        }
    }
}

/** Bounded speech-rate presets shared by controller and engine wrapper. */
object TtsSpeechRate {
    const val MIN = 0.5f
    const val MAX = 2.0f
    const val DEFAULT = 1.0f

    fun coerce(rate: Float): Float = when {
        rate.isNaN() -> DEFAULT
        rate < MIN -> MIN
        rate > MAX -> MAX
        else -> rate
    }
}

/**
 * Locale selection order: requested locale, then the user's default locale, then the engine's
 * installed languages in declaration order. Pure so the fallback is unit-testable.
 */
object TtsLocaleFallback {
    fun candidates(requested: Locale?, defaultLocale: Locale?, installed: List<Locale>): List<Locale> {
        val out = LinkedHashSet<Locale>()
        requested?.let { out.add(it) }
        defaultLocale?.let { out.add(it) }
        for (locale in installed) out.add(locale)
        return out.toList()
    }
}
