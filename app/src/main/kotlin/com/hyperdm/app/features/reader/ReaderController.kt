package com.hyperdm.app.features.reader

import com.hyperdm.browser.reader.ReaderBridgeProtocol
import com.hyperdm.browser.reader.ReaderDocument
import com.hyperdm.browser.reader.ReaderExtractionResult
import com.hyperdm.browser.reader.ReaderExtractor
import com.hyperdm.browser.reader.ReaderFailure
import com.hyperdm.browser.reader.ReaderFindState
import com.hyperdm.browser.reader.ReaderSaveOutcome
import com.hyperdm.browser.reader.ReaderSaveRequest
import com.hyperdm.browser.reader.ReaderSaveSink
import com.hyperdm.browser.reader.ReaderStateStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ReaderUiStatus { CLOSED, LOADING, READY, ERROR }

enum class ReaderSaveState { IDLE, SAVING, SAVED, FAILED }

/** Observable state for the Reader screen (2.1.16). No page URL is kept in diagnostics. */
data class ReaderUiState(
    val tabId: String? = null,
    val status: ReaderUiStatus = ReaderUiStatus.CLOSED,
    val document: ReaderDocument? = null,
    val failure: ReaderFailure? = null,
    val failureDetail: String? = null,
    val find: ReaderFindState = ReaderFindState(),
    val saveState: ReaderSaveState = ReaderSaveState.IDLE,
    val savedToLibrary: Boolean = false,
    val scrollPosition: Int = 0,
)

/**
 * Reader view-model logic independent of Android: loading/extracting/ready/error transitions,
 * in-page find and save-to-library. Extraction and parsing are pure Kotlin, so the whole flow
 * is unit-testable on the JVM with a fake [ReaderSaveSink].
 */
class ReaderController(
    private val stateStore: ReaderStateStore = ReaderStateStore(),
    private val saveSink: ReaderSaveSink? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val _state = MutableStateFlow(ReaderUiState())
    val state: StateFlow<ReaderUiState> = _state.asStateFlow()

    /** True when a save was requested while another save is still running. */
    private var saveInFlight = false

    /**
     * Extracts [html] for [tabId]. Offsets and failures are published to [state] and mirrored
     * into the shared per-tab [stateStore].
     */
    fun open(tabId: String, html: String?, baseUrl: String? = null): ReaderUiState {
        val token = stateStore.beginLoading(tabId, clock()).requestToken
        _state.value = ReaderUiState(
            tabId = tabId,
            status = ReaderUiStatus.LOADING,
            document = null,
            failure = null,
            failureDetail = null,
            find = ReaderFindState(),
            saveState = ReaderSaveState.IDLE,
            savedToLibrary = false,
            scrollPosition = 0,
        )
        return finishExtraction(tabId, token, ReaderExtractor.extract(html, baseUrl))
    }

    /**
     * Applies a content-script response from [ReaderBridgeProtocol] to the tab's current token.
     * Stale responses (tab closed, restarted or already completed) are ignored.
     */
    fun applyBridgeResponse(tabId: String, requestToken: Long, rawResponse: String?): ReaderUiState {
        val current = stateStore.stateFor(tabId)
        if (current !is com.hyperdm.browser.reader.ReaderTabState.Loading || current.requestToken != requestToken) {
            return _state.value
        }
        // The script sends plain-text blocks only; native rebuilds sanitized HTML and metadata.
        val result: ReaderExtractionResult = when (val response = ReaderBridgeProtocol.parseResponseJson(rawResponse)) {
            is ReaderBridgeProtocol.Response.Extracted -> ReaderExtractionResult.Success(response.document)
            is ReaderBridgeProtocol.Response.Failed -> ReaderExtractionResult.Failure(response.failure)
            is ReaderBridgeProtocol.Response.Invalid -> ReaderExtractionResult.Failure(ReaderFailure.MALFORMED)
                .also { /* detail is bounded and generic */ }
        }
        return finishExtraction(tabId, requestToken, result)
    }

    /** Starts a bridge extraction; returns the token the caller must pass back to [applyBridgeResponse]. */
    fun beginBridgeExtraction(tabId: String): Long {
        val loading = stateStore.beginLoading(tabId, clock())
        _state.value = ReaderUiState(tabId = tabId, status = ReaderUiStatus.LOADING)
        return loading.requestToken
    }

    private fun finishExtraction(tabId: String, token: Long, result: ReaderExtractionResult): ReaderUiState {
        stateStore.complete(tabId, token, result)
        val next = when (result) {
            is ReaderExtractionResult.Success -> ReaderUiState(
                tabId = tabId,
                status = ReaderUiStatus.READY,
                document = result.document,
                find = ReaderFindState.of(result.document.textContent, ""),
            )
            is ReaderExtractionResult.Failure -> ReaderUiState(
                tabId = tabId,
                status = ReaderUiStatus.ERROR,
                failure = result.reason,
                failureDetail = detailFor(result.reason),
            )
        }
        _state.value = next
        return next
    }

    /** Closes Reader for [tabId]; a different tab's active state is left untouched. */
    fun close(tabId: String) {
        stateStore.closeTab(tabId)
        if (_state.value.tabId == tabId) {
            _state.value = ReaderUiState()
        }
    }

    fun find(query: String): Int {
        val current = _state.value
        val doc = current.document ?: return 0
        val findState = ReaderFindState.of(doc.textContent, query, 0)
        _state.value = current.copy(find = findState)
        return findState.matchCount
    }

    fun nextMatch(): Int {
        val current = _state.value
        val find = current.find
        if (find.matchCount == 0) return 0
        val next = (find.currentIndex + 1) % find.matchCount
        _state.value = current.copy(find = find.copy(currentIndex = next))
        return next
    }

    fun previousMatch(): Int {
        val current = _state.value
        val find = current.find
        if (find.matchCount == 0) return 0
        val prev = (find.currentIndex - 1 + find.matchCount) % find.matchCount
        _state.value = current.copy(find = find.copy(currentIndex = prev))
        return prev
    }

    fun clearFind() {
        val current = _state.value
        if (current.find.query.isEmpty() && current.find.matchCount == 0) return
        _state.value = current.copy(find = ReaderFindState())
    }

    /** Persists the current Reader document into saved pages via [saveSink]. */
    suspend fun save(sourceUrl: String? = null): ReaderSaveOutcome {
        val current = _state.value
        val doc = current.document
        if (current.status != ReaderUiStatus.READY || doc == null) {
            return ReaderSaveOutcome.Failed("not-ready")
        }
        if (current.savedToLibrary) return ReaderSaveOutcome.AlreadySaved
        val sink = saveSink ?: return ReaderSaveOutcome.Failed("unavailable")
        if (saveInFlight) return ReaderSaveOutcome.Failed("busy")
        saveInFlight = true
        _state.value = current.copy(saveState = ReaderSaveState.SAVING)
        val outcome = try {
            sink.save(
                ReaderSaveRequest(
                    tabId = current.tabId,
                    sourceUrl = sourceUrl,
                    title = doc.title,
                    plainText = doc.toPlainText(),
                    sanitizedHtml = doc.sanitizedHtml,
                    wordCount = doc.wordCount,
                    savedAtMillis = clock(),
                ),
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: RuntimeException) {
            ReaderSaveOutcome.Failed("write-failed")
        } finally {
            saveInFlight = false
        }
        val latest = _state.value
        when (outcome) {
            ReaderSaveOutcome.Saved -> {
                _state.value = latest.copy(saveState = ReaderSaveState.SAVED, savedToLibrary = true)
                latest.tabId?.let { stateStore.markSaved(it, true) }
            }
            ReaderSaveOutcome.AlreadySaved -> {
                _state.value = latest.copy(saveState = ReaderSaveState.SAVED, savedToLibrary = true)
                latest.tabId?.let { stateStore.markSaved(it, true) }
            }
            is ReaderSaveOutcome.Failed -> {
                _state.value = latest.copy(saveState = ReaderSaveState.FAILED)
            }
        }
        return outcome
    }

    fun updateScroll(position: Int) {
        val current = _state.value
        if (current.status != ReaderUiStatus.READY) return
        val clamped = position.coerceAtLeast(0)
        _state.value = current.copy(scrollPosition = clamped)
        current.tabId?.let { stateStore.updateScroll(it, clamped) }
    }

    /** Text handed to read-aloud; null unless a Reader document is ready. */
    fun textForSpeech(): String? =
        _state.value.document?.takeIf { _state.value.status == ReaderUiStatus.READY }?.textContent

    /** Generic, user-facing detail text; never includes page content or URLs. */
    private fun detailFor(reason: ReaderFailure): String = when (reason) {
        ReaderFailure.EMPTY_INPUT -> "empty"
        ReaderFailure.TOO_LARGE -> "too-large"
        ReaderFailure.NO_CONTENT -> "no-content"
        ReaderFailure.MALFORMED -> "malformed"
    }
}
