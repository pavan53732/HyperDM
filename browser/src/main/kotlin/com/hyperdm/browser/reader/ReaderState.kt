package com.hyperdm.browser.reader

/**
 * Per-tab Reader-mode state machine (2.1.16).
 *
 * The store holds one state per tab id and is safe to share between the UI thread and a
 * background extractor: every mutation is atomic on [synchronized] and returns the new state.
 */
sealed interface ReaderTabState {
    /** Reader has not been requested for this tab. */
    data object Inactive : ReaderTabState

    /** Extraction/request is in flight. [requestToken] rejects stale results. */
    data class Loading(val requestToken: Long, val startedAtMillis: Long) : ReaderTabState

    /** Reader view is showing the sanitized document for the tab. */
    data class Ready(
        val document: ReaderDocument,
        val requestToken: Long,
        val savedToLibrary: Boolean = false,
        val scrollPosition: Int = 0,
    ) : ReaderTabState

    /** Reader could not be produced; the browser stays on the original page. */
    data class Error(
        val failure: ReaderFailure,
        val requestToken: Long,
        val detail: String? = null,
    ) : ReaderTabState

    val isActive: Boolean get() = this !is Inactive
}

/** Search state for the Reader view's in-page find. */
data class ReaderFindState(
    val query: String = "",
    val matches: List<ReaderSearch.Match> = emptyList(),
    val currentIndex: Int = -1,
) {
    val matchCount: Int get() = matches.size
    val current: ReaderSearch.Match? get() = matches.getOrNull(currentIndex)

    companion object {
        fun of(text: String, query: String, startIndex: Int = 0): ReaderFindState {
            val matches = ReaderSearch.findAll(text, query)
            if (matches.isEmpty()) return ReaderFindState(query = query, matches = emptyList(), currentIndex = -1)
            val index = startIndex.coerceIn(0, matches.size - 1)
            return ReaderFindState(query = query, matches = matches, currentIndex = index)
        }
    }
}

/** Outcome of saving a Reader document to the user's library (saved pages). */
sealed interface ReaderSaveOutcome {
    data object Saved : ReaderSaveOutcome
    data object AlreadySaved : ReaderSaveOutcome
    data class Failed(val reason: String) : ReaderSaveOutcome
}

/** Contract implemented by the app-side saved-pages adapter; kept Android-free for testing. */
fun interface ReaderSaveSink {
    suspend fun save(request: ReaderSaveRequest): ReaderSaveOutcome
}

/**
 * Request to persist a Reader document. [sourceUrl] is only passed to storage; it must never be
 * written to logs, diagnostics or analytics (privacy invariant C.4).
 */
data class ReaderSaveRequest(
    val tabId: String?,
    val sourceUrl: String?,
    val title: String,
    val plainText: String,
    val sanitizedHtml: String,
    val wordCount: Int,
    val savedAtMillis: Long,
)

/** Pure per-tab Reader state store; no Android types. */
class ReaderStateStore {

    private val states = LinkedHashMap<String, ReaderTabState>()
    private var tokenCounter = 0L

    @Synchronized
    fun nextToken(): Long = ++tokenCounter

    @Synchronized
    fun stateFor(tabId: String): ReaderTabState = states[tabId] ?: ReaderTabState.Inactive

    @Synchronized
    fun snapshot(): Map<String, ReaderTabState> = LinkedHashMap(states)

    @Synchronized
    fun beginLoading(tabId: String, nowMillis: Long): ReaderTabState.Loading {
        val loading = ReaderTabState.Loading(nextTokenUnlocked(), nowMillis)
        states[tabId] = loading
        return loading
    }

    @Synchronized
    fun beginLoading(tabId: String, nowMillis: Long, token: Long): ReaderTabState.Loading {
        val loading = ReaderTabState.Loading(token, nowMillis)
        states[tabId] = loading
        return loading
    }

    /** Applies an extraction result unless the tab already moved on to a newer request. */
    @Synchronized
    fun complete(tabId: String, token: Long, result: ReaderExtractionResult): ReaderTabState {
        val current = states[tabId]
        if (current is ReaderTabState.Loading && current.requestToken != token) return current
        val next: ReaderTabState = when (result) {
            is ReaderExtractionResult.Success ->
                ReaderTabState.Ready(document = result.document, requestToken = token)
            is ReaderExtractionResult.Failure ->
                ReaderTabState.Error(failure = result.reason, requestToken = token)
        }
        states[tabId] = next
        return next
    }

    @Synchronized
    fun markSaved(tabId: String, saved: Boolean = true): ReaderTabState {
        val current = states[tabId]
        if (current !is ReaderTabState.Ready) return current ?: ReaderTabState.Inactive
        val next = current.copy(savedToLibrary = saved)
        states[tabId] = next
        return next
    }

    @Synchronized
    fun updateScroll(tabId: String, position: Int): ReaderTabState {
        val current = states[tabId]
        if (current !is ReaderTabState.Ready) return current ?: ReaderTabState.Inactive
        val next = current.copy(scrollPosition = position.coerceAtLeast(0))
        states[tabId] = next
        return next
    }

    @Synchronized
    fun closeTab(tabId: String): ReaderTabState {
        states.remove(tabId)
        return ReaderTabState.Inactive
    }

    @Synchronized
    fun reset(tabId: String): ReaderTabState = closeTab(tabId)

    private fun nextTokenUnlocked(): Long = ++tokenCounter
}
