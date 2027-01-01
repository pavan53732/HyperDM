package com.hyperdm.browser.tabs

import com.hyperdm.browser.session.PrivacyMode
import kotlinx.coroutines.flow.Flow

/** Lifecycle of one browser tab entry. */
enum class TabLoadState {
    /** Accepted and waiting for a loading slot. */
    QUEUED,

    /** A renderer is loading the page. */
    LOADING,

    /** The page finished loading and its renderer is still live. */
    LOADED,

    /** The page loaded earlier; its renderer was released to reclaim memory. */
    SUSPENDED,

    /** The last attempt failed; [TabEntry.lastError] says why and retry is allowed. */
    FAILED,
}

/**
 * One tab record. Metadata is bounded: no DOM, bitmap, listener, or file descriptor is kept
 * here, so a thousand suspended entries cost only their strings.
 */
data class TabEntry(
    val tabId: String,
    val url: String,
    val title: String = "",
    val state: TabLoadState = TabLoadState.QUEUED,
    val progress: Int = 0,
    val attempt: Int = 0,
    val lastError: String? = null,
    val privacyMode: PrivacyMode = PrivacyMode.NORMAL,
    /** True while a renderer for this tab is resident. */
    val live: Boolean = false,
    /** True for the tab the browser UI is showing. */
    val selected: Boolean = false,
    /** True when the last successful load was observed (marker or progress) at least once. */
    val everLoaded: Boolean = false,
    val lastActivityAtEpochMs: Long = 0L,
    /** True while the tab's audio is muted. */
    val muted: Boolean = false,
    /**
     * Per-tab desktop-mode override: true = desktop, false = mobile, null = follow the durable
     * per-site override or the global desktop default.
     */
    val desktopMode: Boolean? = null,
) {
    val isPrivate: Boolean get() = privacyMode == PrivacyMode.PRIVATE

    /** Ready counts a page that loaded and was then suspended: its marker was observed. */
    val ready: Boolean get() = everLoaded && (state == TabLoadState.LOADED || state == TabLoadState.SUSPENDED)
}

/** Resource bounds for the tab manager. Defaults are the conservative low-memory strategy. */
data class TabLimits(
    /** Hard cap on accepted tab records. */
    val maxTabs: Int = 1000,
    /** Concurrent in-flight page loads. */
    val maxLoading: Int = 4,
    /** Resident Gecko renderers, including the selected tab. */
    val maxLiveSessions: Int = 6,
    /** Per-load deadline before the tab becomes FAILED (retryable). */
    val loadTimeoutMs: Long = 20_000,
    /** Extra queued tasks beyond the tab cap (retries and restores). */
    val maxQueued: Int = 64,
) {
    init {
        require(maxTabs > 0) { "maxTabs must be positive" }
        require(maxLoading > 0) { "maxLoading must be positive" }
        require(maxLiveSessions >= 1) { "at least the selected tab must be resident" }
        require(loadTimeoutMs > 0) { "loadTimeoutMs must be positive" }
    }
}

/** Result of one burst request. */
data class OpenResult(
    val acceptedIds: List<String>,
    val rejected: Int,
) {
    val accepted: Int get() = acceptedIds.size
    val limitReached: Boolean get() = rejected > 0
}

/** One-shot notifications for the UI. */
sealed interface TabEvent {
    /** [requested] tabs were asked for, [accepted] fit, and the limit is [limit]. */
    data class LimitReached(val requested: Int, val accepted: Int, val limit: Int) : TabEvent

    /** The renderer for [tabId] died; the entry stays and can be retried. */
    data class TabCrashed(val tabId: String) : TabEvent

    /** One or more tabs were closed; the UI offers Undo and the recently-closed list. */
    data class TabClosed(val closed: List<ClosedTab>) : TabEvent
}

/**
 * Minimal engine surface the tab manager drives. Implementations own the platform
 * threading; the manager only sees immutable state.
 */
interface TabEngine {
    val state: Flow<TabEngineState>

    /** User-approved popup/new-window destinations that should become browser tabs. */
    val newTabRequests: Flow<String> get() = kotlinx.coroutines.flow.emptyFlow()

    suspend fun load(url: String)
    fun goBack()
    fun goForward()
    fun reload()
    fun close()

    /** Applies the tab's mute state; engines without audio support keep the default no-op. */
    fun setMuted(muted: Boolean) {}

    /** Applies the tab's desktop-mode override (null = follow site/global preference). */
    fun setDesktopMode(desktop: Boolean?) {}

    /** Current in-page find match counts for the active tab. */
    val findResults: Flow<FindInPageState> get() = kotlinx.coroutines.flow.emptyFlow()

    fun findInPage(query: String) {}
    fun findNext() {}
    fun findPrevious() {}
    fun clearFind() {}

    /** Applies the per-site JavaScript enabled setting to the underlying session. */
    fun setJavascriptEnabled(enabled: Boolean) {}
}

/** In-page search match progress. */
data class FindInPageState(
    val query: String = "",
    val currentMatch: Int = 0,
    val totalMatches: Int = 0,
)

/** Engine state reduced to what scheduling needs. */
data class TabEngineState(
    val url: String = "",
    val title: String = "",
    val progress: Int = 0,
    val loading: Boolean = false,
    /** True once the engine reported the page stopped (success or error page). */
    val finished: Boolean = false,

    /** True when the page stop reported a failed load (network error or error page). */
    val loadFailed: Boolean = false,
    val crashed: Boolean = false,
) {
    /** The page finished successfully and the renderer is healthy. */
    val ready: Boolean get() = finished && !crashed && !loadFailed
}

/** Creates one engine per tab id. */
fun interface TabEngineFactory {
    /**
     * Creates an engine for [tabId]. [isPrivate] comes from [TabEntry.privacyMode]: a private
     * engine must run in private browsing state, and an implementation must never hand a
     * private renderer's storage to an ordinary tab (or the reverse).
     */
    fun create(tabId: String, isPrivate: Boolean): TabEngine

    /** Open Gecko sessions (leased plus idle), or -1 when the factory cannot report it. */
    fun sessionCount(): Int = -1
}
