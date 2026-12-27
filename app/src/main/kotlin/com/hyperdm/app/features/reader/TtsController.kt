package com.hyperdm.app.features.reader

import com.hyperdm.browser.reader.SpeechTextChunker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

enum class TtsStatus { IDLE, PREPARING, SPEAKING, PAUSED, UNAVAILABLE, ERROR }

/** Observable read-aloud state for the Reader view and the Quick Settings tile. */
data class TtsState(
    val status: TtsStatus = TtsStatus.IDLE,
    val title: String? = null,
    val chunkIndex: Int = 0,
    val chunkCount: Int = 0,
    val chunkText: String? = null,
    val error: TtsErrorKind? = null,
    val errorCode: Int? = null,
    val rate: Float = TtsSpeechRate.DEFAULT,
    val completed: Boolean = false,
) {
    val isActive: Boolean get() = status == TtsStatus.SPEAKING || status == TtsStatus.PAUSED
}

/**
 * Queueing, pause/resume and error handling for read-aloud (2.1.17).
 *
 * Chunking happens once per document via [SpeechTextChunker]; chunks are queued in order and
 * each utterance id carries the session and chunk index so stale callbacks after stop, restart
 * or release are ignored. Pause is implemented as engine stop plus a remembered word offset
 * (from `onRangeStart`), and resume re-queues the remainder of the current chunk and everything
 * after it. Text and state live in memory only; nothing is recorded or persisted.
 */
class TtsController(
    private val engine: TextToSpeechEngine,
    private val maxChunkChars: Int = SpeechTextChunker.DEFAULT_MAX_CHUNK_CHARS,
) {
    private val lock = Any()
    private val _state = MutableStateFlow(TtsState())
    val state: StateFlow<TtsState> = _state.asStateFlow()

    private var session = 0L
    private var chunks: List<SpeechTextChunker.Chunk> = emptyList()
    private var title: String? = null
    private var currentIndex = 0
    private var offsetInChunk = 0
    private var lastRangeStart = 0
    private var pendingStart = false
    private var released = false
    private var rate = TtsSpeechRate.DEFAULT

    private val listener = object : TextToSpeechEngine.Listener {
        override fun onEngineReady(localeAvailable: Boolean) = handleReady(localeAvailable)

        override fun onUtteranceStarted(utteranceId: String) = handleStarted(utteranceId)

        override fun onUtteranceDone(utteranceId: String) = handleDone(utteranceId)

        override fun onUtteranceRange(utteranceId: String, start: Int, end: Int) =
            handleRange(utteranceId, start, end)

        override fun onEngineError(utteranceId: String?, code: Int) = handleError(utteranceId, code)
    }

    init {
        engine.setListener(listener)
    }

    val isReleased: Boolean get() = synchronized(lock) { released }

    /**
     * Starts reading [text] from the beginning. Returns false when released, text is blank, or
     * the engine rejects the first chunk.
     */
    fun speak(title: String?, text: String, locale: Locale? = null): Boolean {
        synchronized(lock) {
            if (released) return false
            val parts = SpeechTextChunker.chunk(text, maxChunkChars)
            if (parts.isEmpty()) {
                _state.value = _state.value.copy(
                    status = TtsStatus.ERROR,
                    error = TtsErrorKind.INVALID_REQUEST,
                    errorCode = null,
                    completed = false,
                )
                return false
            }
            session++
            chunks = parts
            this.title = title
            currentIndex = 0
            offsetInChunk = 0
            lastRangeStart = 0
            pendingStart = true
            _state.value = TtsState(
                status = TtsStatus.PREPARING,
                title = title,
                chunkIndex = 0,
                chunkCount = parts.size,
                chunkText = null,
                rate = rate,
            )
            engine.setRate(rate)
            engine.initialize(locale)
            // A synchronous engine may already have reported ready (SPEAKING) or failed.
            return when (_state.value.status) {
                TtsStatus.PREPARING, TtsStatus.SPEAKING -> true
                else -> false
            }
        }
    }

    fun pause(): Boolean {
        synchronized(lock) {
            if (released || _state.value.status != TtsStatus.SPEAKING) return false
            engine.stop()
            offsetInChunk = lastRangeStart.coerceIn(0, currentChunkLength())
            _state.value = _state.value.copy(status = TtsStatus.PAUSED)
            return true
        }
    }

    fun resume(): Boolean {
        synchronized(lock) {
            if (released || _state.value.status != TtsStatus.PAUSED) return false
            val started = startFrom(currentIndex, offsetInChunk)
            if (!started) {
                _state.value = _state.value.copy(
                    status = TtsStatus.ERROR,
                    error = TtsErrorKind.SYNTHESIS_FAILED,
                    completed = false,
                )
            }
            return started
        }
    }

    fun stop(): Boolean {
        synchronized(lock) {
            if (released) return false
            val wasActive =
                _state.value.status == TtsStatus.SPEAKING || _state.value.status == TtsStatus.PREPARING
            engine.stop()
            session++
            chunks = emptyList()
            pendingStart = false
            currentIndex = 0
            offsetInChunk = 0
            lastRangeStart = 0
            _state.value = TtsState(status = TtsStatus.IDLE, title = null, rate = rate)
            return wasActive
        }
    }

    fun setRate(newRate: Float): Float {
        synchronized(lock) {
            rate = TtsSpeechRate.coerce(newRate)
            engine.setRate(rate)
            _state.value = _state.value.copy(rate = rate)
            return rate
        }
    }

    /** Stops playback and releases the engine. Safe to call repeatedly. */
    fun release() {
        synchronized(lock) {
            if (released) return
            released = true
            engine.setListener(null)
            engine.stop()
            engine.shutdown()
            chunks = emptyList()
            pendingStart = false
            _state.value = TtsState(status = TtsStatus.IDLE, title = null, rate = rate)
        }
    }

    // ------------------------------------------------------------ engine callbacks

    private fun handleReady(localeAvailable: Boolean) {
        synchronized(lock) {
            if (released) return
            if (!localeAvailable) {
                pendingStart = false
                if (_state.value.status == TtsStatus.PREPARING) {
                    _state.value = _state.value.copy(
                        status = TtsStatus.UNAVAILABLE,
                        error = TtsErrorKind.LANGUAGE_UNAVAILABLE,
                        chunkText = null,
                    )
                }
                return
            }
            if (pendingStart) {
                pendingStart = false
                if (!startFrom(currentIndex, offsetInChunk)) {
                    _state.value = _state.value.copy(
                        status = TtsStatus.ERROR,
                        error = TtsErrorKind.SYNTHESIS_FAILED,
                        errorCode = null,
                        completed = false,
                    )
                }
            }
        }
    }

    private fun handleStarted(utteranceId: String) {
        synchronized(lock) {
            if (released) return
            val parsed = parseUtteranceId(utteranceId) ?: return
            if (parsed.first != session) return
            val index = parsed.second.coerceIn(0, maxOf(chunks.size - 1, 0))
            currentIndex = index
            _state.value = _state.value.copy(
                status = TtsStatus.SPEAKING,
                chunkIndex = index,
                chunkCount = chunks.size,
                chunkText = currentChunkText(),
                error = null,
                errorCode = null,
                completed = false,
            )
        }
    }

    private fun handleDone(utteranceId: String) {
        synchronized(lock) {
            if (released) return
            val parsed = parseUtteranceId(utteranceId) ?: return
            if (parsed.first != session) return
            val index = parsed.second
            if (index >= chunks.lastIndex) {
                // Last chunk finished: reading is complete.
                _state.value = _state.value.copy(
                    status = TtsStatus.IDLE,
                    chunkIndex = maxOf(chunks.size - 1, 0),
                    chunkCount = chunks.size,
                    chunkText = null,
                    completed = true,
                )
                pendingStart = false
                return
            }
            currentIndex = index + 1
            offsetInChunk = 0
            lastRangeStart = 0
            _state.value = _state.value.copy(
                status = TtsStatus.SPEAKING,
                chunkIndex = currentIndex,
                chunkCount = chunks.size,
                chunkText = currentChunkText(),
            )
        }
    }

    private fun handleRange(utteranceId: String, start: Int, end: Int) {
        synchronized(lock) {
            if (released) return
            val parsed = parseUtteranceId(utteranceId) ?: return
            if (parsed.first != session) return
            val length = currentChunkLength()
            if (start in 0..length) {
                lastRangeStart = start
            }
        }
    }

    private fun handleError(utteranceId: String?, code: Int) {
        synchronized(lock) {
            if (released) return
            if (utteranceId != null) {
                val parsed = parseUtteranceId(utteranceId) ?: return
                if (parsed.first != session) return
            }
            pendingStart = false
            val kind = TtsErrorKind.fromPlatformCode(code)
            _state.value = _state.value.copy(
                status = TtsStatus.ERROR,
                error = kind,
                errorCode = code,
                chunkText = null,
                completed = false,
            )
        }
    }

    // ------------------------------------------------------------ internals

    private fun startFrom(index: Int, offset: Int): Boolean {
        if (chunks.isEmpty()) return false
        var startIndex = index.coerceIn(0, chunks.size - 1)
        var startOffset = offset.coerceIn(0, chunks[startIndex].text.length)
        // Skip chunks (or leading whitespace) that are already spoken.
        while (startIndex < chunks.size) {
            val text = chunks[startIndex].text
            if (startOffset < text.length && text.substring(startOffset).isNotBlank()) break
            startIndex++
            startOffset = 0
        }
        if (startIndex >= chunks.size) {
            // Nothing left: treat as completed.
            _state.value = _state.value.copy(
                status = TtsStatus.IDLE,
                chunkIndex = maxOf(chunks.size - 1, 0),
                chunkText = null,
                completed = true,
            )
            return true
        }
        currentIndex = startIndex
        offsetInChunk = startOffset
        lastRangeStart = startOffset
        val first = chunks[startIndex].text.substring(startOffset)
        if (first.isNotBlank() && !engine.speak(first, utteranceId(session, startIndex), flush = true)) {
            return false
        }
        for (i in startIndex + 1 until chunks.size) {
            val part = chunks[i].text
            if (part.isBlank()) continue
            if (!engine.speak(part, utteranceId(session, i), flush = false)) return false
        }
        _state.value = _state.value.copy(
            status = TtsStatus.SPEAKING,
            title = title,
            chunkIndex = startIndex,
            chunkCount = chunks.size,
            chunkText = chunks[startIndex].text,
            error = null,
            errorCode = null,
            completed = false,
            rate = rate,
        )
        return true
    }

    private fun currentChunkLength(): Int = chunks.getOrNull(currentIndex)?.text?.length ?: 0

    private fun currentChunkText(): String? = chunks.getOrNull(currentIndex)?.text

    private fun utteranceId(session: Long, index: Int): String = "hdy:reader:$session:$index"

    private fun parseUtteranceId(id: String): Pair<Long, Int>? {
        val parts = id.split(':')
        if (parts.size != 4 || parts[0] != "hdy" || parts[1] != "reader") return null
        val s = parts[2].toLongOrNull() ?: return null
        val idx = parts[3].toIntOrNull() ?: return null
        if (idx < 0) return null
        return s to idx
    }
}
