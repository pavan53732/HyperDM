package com.hyperdm.app.features.reader

import java.util.Locale

/** In-memory [TextToSpeechEngine] for JVM tests; never touches the Android framework. */
class FakeTtsEngine : TextToSpeechEngine {

    data class Spoken(val text: String, val utteranceId: String, val flush: Boolean)

    private var _listener: TextToSpeechEngine.Listener? = null
    val listener: TextToSpeechEngine.Listener? get() = _listener
    val spoken = ArrayList<Spoken>()
    val speechRateCalls = ArrayList<Float>()
    var initializedLocale: Locale? = null
    var initializeCalls = 0
    var stopCalls = 0
    var shutdownCalls = 0

    /** When non-null, [initialize] reports readiness synchronously with this value. */
    var autoReady: Boolean? = null
    var acceptSpeak: Boolean = true

    override fun setListener(listener: TextToSpeechEngine.Listener?) {
        _listener = listener
    }

    override fun initialize(locale: Locale?) {
        initializeCalls++
        initializedLocale = locale
        autoReady?.let { _listener?.onEngineReady(it) }
    }

    override fun speak(text: String, utteranceId: String, flush: Boolean): Boolean {
        if (!acceptSpeak) return false
        spoken.add(Spoken(text, utteranceId, flush))
        return true
    }

    override fun setRate(rate: Float) {
        speechRateCalls.add(rate)
    }

    override fun stop() {
        stopCalls++
    }

    override fun shutdown() {
        shutdownCalls++
    }

    fun ready(available: Boolean) = _listener?.onEngineReady(available)

    fun start(utteranceId: String) = _listener?.onUtteranceStarted(utteranceId)

    fun done(utteranceId: String) = _listener?.onUtteranceDone(utteranceId)

    fun range(utteranceId: String, start: Int, end: Int) = _listener?.onUtteranceRange(utteranceId, start, end)

    fun error(utteranceId: String?, code: Int) = _listener?.onEngineError(utteranceId, code)

    fun lastUtteranceId(): String = spoken.last().utteranceId
}
