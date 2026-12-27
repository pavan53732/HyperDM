package com.hyperdm.app.features.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.browser.reader.ReaderDocument
import com.hyperdm.browser.reader.ReaderFailure
import com.hyperdm.browser.reader.ReaderSaveOutcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Reading theme for the Reader screen (2.1.16). Light, sepia and dark only. */
enum class ReaderTheme { LIGHT, SEPIA, DARK }

/** Text alignment choice for article paragraphs. */
enum class ReaderTextAlign { START, JUSTIFIED, CENTER }

/**
 * User-adjustable Reader typography. Every value is clamped so a held button or a corrupt
 * persisted value cannot leave the article unreadable.
 */
data class ReaderPreferences(
    val fontSizeSp: Int = DEFAULT_FONT_SIZE_SP,
    val theme: ReaderTheme = ReaderTheme.LIGHT,
    val textAlign: ReaderTextAlign = ReaderTextAlign.START,
    val lineSpacing: Float = DEFAULT_LINE_SPACING,
) {
    fun withFontSize(sizeSp: Int): ReaderPreferences =
        copy(fontSizeSp = sizeSp.coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP))

    fun withLineSpacing(multiplier: Float): ReaderPreferences {
        val safe = if (multiplier.isNaN()) DEFAULT_LINE_SPACING else multiplier
        return copy(lineSpacing = safe.coerceIn(MIN_LINE_SPACING, MAX_LINE_SPACING))
    }

    companion object {
        const val MIN_FONT_SIZE_SP = 14
        const val MAX_FONT_SIZE_SP = 32
        const val FONT_SIZE_STEP_SP = 2
        const val DEFAULT_FONT_SIZE_SP = 18
        const val MIN_LINE_SPACING = 1.1f
        const val MAX_LINE_SPACING = 2.2f
        const val LINE_SPACING_STEP = 0.1f
        const val DEFAULT_LINE_SPACING = 1.5f
    }
}

/** What the Reader screen should show right now. */
sealed interface ReaderDisplayState {
    data object Closed : ReaderDisplayState
    data object Loading : ReaderDisplayState
    data object Empty : ReaderDisplayState
    data class Error(val failure: ReaderFailure, val detail: String?) : ReaderDisplayState
    data class Content(val document: ReaderDocument, val paragraphs: List<String>) : ReaderDisplayState
}

/**
 * Observable state of the Reader screen: W14-08 [ReaderUiState] (status/document/find/save) plus
 * reading preferences and the shared read-aloud [TtsState].
 */
data class ReaderViewState(
    val reader: ReaderUiState = ReaderUiState(),
    val preferences: ReaderPreferences = ReaderPreferences(),
    val tts: TtsState = TtsState(),
    val extractorRunning: Boolean = false,
    val searchOpen: Boolean = false,
    val readAloudAvailable: Boolean = false,
    /**
     * True when the last save attempt failed. W14-08 [ReaderController.save] returns
     * `Failed("unavailable")` for a missing sink without updating `reader.saveState`, so the
     * ViewModel mirrors the outcome here instead of editing the W14-08 controller.
     */
    val saveFailed: Boolean = false,
) {
    val paragraphs: List<String> get() = ReaderParagraphs.split(reader.document?.textContent)

    /** Save state the UI should render, combining the controller state with [saveFailed]. */
    val saveStateForUi: ReaderSaveState
        get() = if (saveFailed) ReaderSaveState.FAILED else reader.saveState

    val display: ReaderDisplayState
        get() {
            if (extractorRunning) return ReaderDisplayState.Loading
            return when (reader.status) {
                ReaderUiStatus.CLOSED -> ReaderDisplayState.Closed
                ReaderUiStatus.LOADING -> ReaderDisplayState.Loading
                ReaderUiStatus.ERROR -> ReaderDisplayState.Error(
                    failure = reader.failure ?: ReaderFailure.MALFORMED,
                    detail = reader.failureDetail,
                )
                ReaderUiStatus.READY -> {
                    val document = reader.document
                    val paragraphs = ReaderParagraphs.split(document?.textContent)
                    if (document == null || paragraphs.isEmpty()) {
                        ReaderDisplayState.Empty
                    } else {
                        ReaderDisplayState.Content(document, paragraphs)
                    }
                }
            }
        }

    /** Paragraph index currently being spoken, or -1 when nothing is highlighted. */
    val activeParagraphIndex: Int
        get() = ReaderParagraphs.activeIndex(paragraphs, tts.chunkText)

    val hasArticle: Boolean get() = reader.status == ReaderUiStatus.READY && reader.document != null
}

/** Pure paragraph helpers shared by the ViewModel, the screen and the JVM tests. */
object ReaderParagraphs {

    private val PARAGRAPH_BREAK = Regex("\\n\\s*\\n")
    private const val PROBE_CHARS = 48

    /** Splits [ReaderDocument.textContent] (paragraphs separated by a blank line) into blocks. */
    fun split(textContent: String?): List<String> {
        if (textContent.isNullOrBlank()) return emptyList()
        return textContent.split(PARAGRAPH_BREAK)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    /**
     * Finds the paragraph containing the speech chunk reported by [TtsController]. Chunks are
     * bounded slices of the document text, so matching the first [PROBE_CHARS] characters is
     * enough to locate the paragraph being read.
     */
    fun activeIndex(paragraphs: List<String>, chunkText: String?): Int {
        val chunk = chunkText?.trim().orEmpty()
        if (chunk.isEmpty() || paragraphs.isEmpty()) return -1
        val probe = chunk.take(PROBE_CHARS)
        val containing = paragraphs.indexOfFirst { it.contains(probe) }
        if (containing >= 0) return containing
        return paragraphs.indexOfFirst { paragraph ->
            paragraph.isNotEmpty() && chunk.startsWith(paragraph.take(PROBE_CHARS))
        }
    }
}

/**
 * State holder for the Reader screen (2.1.16) and its read-aloud controls (2.1.17).
 *
 * Extraction goes through [ReaderExtractionPort]; transitions, find and save are owned by the
 * W14-08 [ReaderController] this ViewModel mirrors synchronously. Read-aloud delegates to the
 * shared [TtsController] (the same instance [ReaderReadAloudWiring] installs for the tile), so
 * no TTS engine is duplicated. No page URL or HTML is logged.
 */
class ReaderViewModel(
    private val controller: ReaderController = ReaderController(),
    private val extractionPort: ReaderExtractionPort? = null,
    private val tts: TtsController? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(ReaderViewState(readAloudAvailable = tts != null))
    val state: StateFlow<ReaderViewState> = _state.asStateFlow()

    private var lastTabId: String? = null

    init {
        controller.state
            .onEach { latest -> _state.update { it.copy(reader = latest) } }
            .launchIn(viewModelScope)
        tts?.state
            ?.onEach { latest -> _state.update { it.copy(tts = latest) } }
            ?.launchIn(viewModelScope)
    }

    /**
     * Loads Reader mode for [tabId]. Extraction failures (nothing found, empty page, too large,
     * malformed or unavailable message) end in the ERROR state with a stable [ReaderFailure];
     * no exception escapes to the UI.
     */
    fun open(tabId: String) {
        lastTabId = tabId
        if (tts?.state?.value?.isActive == true) tts?.stop()
        _state.update { it.copy(extractorRunning = true, saveFailed = false) }
        viewModelScope.launch {
            val token = controller.beginBridgeExtraction(tabId)
            val outcome = try {
                extractionPort?.extract(tabId)
            } catch (_: RuntimeException) {
                null
            }
            val raw = when (outcome) {
                is ReaderExtractionOutcome.Extracted -> outcome.rawMessage
                // A port may report a failure without a raw bridge message (evaluator threw, no
                // message). Synthesize the documented `ok:false` envelope so the controller keeps
                // the real failure kind instead of collapsing it to MALFORMED.
                is ReaderExtractionOutcome.Failed ->
                    outcome.rawMessage ?: failureMessage(outcome.failure)
                null -> null
            }
            controller.applyBridgeResponse(tabId, token, raw)
            _state.update { it.copy(extractorRunning = false) }
        }
    }

    /** Retries extraction for the last requested tab; safe no-op when none was opened. */
    fun retry() {
        lastTabId?.let { open(it) }
    }

    /** Closes Reader: stops read-aloud, clears search and resets to the Closed state. */
    fun close() {
        tts?.stop()
        val tabId = _state.value.reader.tabId ?: lastTabId
        if (tabId != null) controller.close(tabId)
        _state.update { it.copy(searchOpen = false, extractorRunning = false, saveFailed = false) }
    }

    // ------------------------------------------------------------ search

    fun toggleSearch() {
        val open = !_state.value.searchOpen
        if (!open) controller.clearFind()
        _state.update { it.copy(searchOpen = open) }
    }

    fun find(query: String): Int = controller.find(query)

    fun nextMatch(): Int = controller.nextMatch()

    fun previousMatch(): Int = controller.previousMatch()

    fun clearFind() {
        controller.clearFind()
    }

    // ------------------------------------------------------------ preferences

    fun setFontSize(sizeSp: Int) = updatePreferences { it.withFontSize(sizeSp) }

    fun increaseFontSize() = updatePreferences {
        it.withFontSize(it.fontSizeSp + ReaderPreferences.FONT_SIZE_STEP_SP)
    }

    fun decreaseFontSize() = updatePreferences {
        it.withFontSize(it.fontSizeSp - ReaderPreferences.FONT_SIZE_STEP_SP)
    }

    fun setTheme(theme: ReaderTheme) = updatePreferences { it.copy(theme = theme) }

    fun setTextAlign(align: ReaderTextAlign) = updatePreferences { it.copy(textAlign = align) }

    fun setLineSpacing(multiplier: Float) = updatePreferences { it.withLineSpacing(multiplier) }

    fun increaseLineSpacing() = updatePreferences {
        it.withLineSpacing(it.lineSpacing + ReaderPreferences.LINE_SPACING_STEP)
    }

    fun decreaseLineSpacing() = updatePreferences {
        it.withLineSpacing(it.lineSpacing - ReaderPreferences.LINE_SPACING_STEP)
    }

    private fun updatePreferences(transform: (ReaderPreferences) -> ReaderPreferences) {
        _state.update { it.copy(preferences = transform(it.preferences)) }
    }

    // ------------------------------------------------------------ save / library

    /**
     * Saves the current article through the controller's [com.hyperdm.browser.reader.ReaderSaveSink].
     * When no sink is wired the controller reports [ReaderSaveOutcome.Failed] and the UI shows the
     * save-failed string; nothing is thrown.
     */
    fun save(sourceUrl: String? = null) {
        viewModelScope.launch {
            val outcome = controller.save(sourceUrl)
            _state.update { it.copy(saveFailed = outcome is ReaderSaveOutcome.Failed) }
        }
    }

    private fun failureMessage(failure: ReaderFailure): String =
        """{"type":"reader-extract-result","v":1,"ok":false,"errorId":"${failure.id}"}"""

    // ------------------------------------------------------------ read aloud

    /** Starts reading the current article from the beginning. False when unavailable or empty. */
    fun startReadAloud(): Boolean {
        val engine = tts ?: return false
        val source = speechSource() ?: return false
        return engine.speak(source.title, source.text)
    }

    fun pauseReadAloud(): Boolean = tts?.pause() ?: false

    fun resumeReadAloud(): Boolean = tts?.resume() ?: false

    fun stopReadAloud(): Boolean = tts?.stop() ?: false

    fun setSpeechRate(rate: Float): Float = tts?.setRate(rate) ?: TtsSpeechRate.coerce(rate)

    private fun speechSource(): ReaderSpeechSource? {
        val current = controller.state.value
        if (current.status != ReaderUiStatus.READY) return null
        val text = controller.textForSpeech()?.takeIf { it.isNotBlank() } ?: return null
        return ReaderSpeechSource(current.document?.title, text)
    }

    override fun onCleared() {
        super.onCleared()
        // The engine is owned by whoever installed it (activity/app holder) and released there;
        // only stop in-flight speech so a destroyed screen never keeps talking.
        tts?.stop()
    }
}
