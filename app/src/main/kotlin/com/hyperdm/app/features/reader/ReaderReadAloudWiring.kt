package com.hyperdm.app.features.reader

import kotlinx.coroutines.flow.StateFlow

/** Page text handed to read-aloud when a session starts from idle. */
data class ReaderSpeechSource(
    val title: String?,
    val text: String,
)

/**
 * [ReaderReadAloudSession] backed by the W14-08 [TtsController]. The Quick Settings tile
 * ([ReaderTileService]) talks to this through [ReaderReadAloudHost]; it never owns a TTS engine.
 *
 * [toggleReadAloud] starts speaking from [textProvider] when idle/completed/failed, pauses while
 * speaking, resumes while paused, and ignores a tap while the engine is still preparing.
 */
class TtsReadAloudSession(
    private val tts: TtsController,
    private val textProvider: () -> ReaderSpeechSource?,
    private val onStateChanged: (TtsState) -> Unit = {},
) : ReaderReadAloudSession {

    override val state: StateFlow<TtsState> get() = tts.state

    override fun toggleReadAloud(): Boolean {
        val current = tts.state.value
        val handled = when (current.status) {
            TtsStatus.SPEAKING -> tts.pause()
            TtsStatus.PAUSED -> tts.resume()
            TtsStatus.PREPARING -> false
            else -> {
                val source = textProvider() ?: return false
                if (source.text.isBlank()) return false
                tts.speak(source.title, source.text)
            }
        }
        notifyIfChanged(current)
        return handled
    }

    override fun stopReading(): Boolean {
        val current = tts.state.value
        val handled = tts.stop()
        notifyIfChanged(current)
        return handled
    }

    private fun notifyIfChanged(previous: TtsState) {
        val next = tts.state.value
        if (next != previous) onStateChanged(next)
    }
}

/**
 * Installs the read-aloud session into the W14-08 [ReaderReadAloudHost] so the Quick Settings tile
 * and the Reader screen drive the same [TtsController] instance.
 *
 * Captain call site (once, in the activity/app holder that owns the controller):
 * ```kotlin
 * val tts = TtsController(AndroidTextToSpeechEngine(applicationContext))
 * val hostSession = ReaderReadAloudWiring.install(
 *     tts = tts,
 *     textProvider = { readerController.textForSpeech()?.let { ReaderSpeechSource(title, it) } },
 *     onStateChanged = {
 *         TileService.requestListeningState(applicationContext, ComponentName(applicationContext, ReaderTileService::class.java))
 *     },
 * )
 * // on teardown:
 * ReaderReadAloudWiring.uninstall()
 * tts.release()
 * ```
 */
object ReaderReadAloudWiring {

    @Volatile
    private var installed: TtsReadAloudSession? = null

    /** Installs [TtsReadAloudSession] as the host provider and returns it. */
    fun install(
        tts: TtsController,
        textProvider: () -> ReaderSpeechSource?,
        onStateChanged: (TtsState) -> Unit = {},
    ): TtsReadAloudSession {
        val session = TtsReadAloudSession(tts, textProvider, onStateChanged)
        installed = session
        ReaderReadAloudHost.install { installed }
        return session
    }

    /** Removes the installed provider; the tile falls back to its inactive no-op state. */
    fun uninstall() {
        installed = null
        ReaderReadAloudHost.install(null)
    }

    /** The session installed by [install], if any. */
    fun installedSession(): TtsReadAloudSession? = installed
}
