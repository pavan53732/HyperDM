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
    val maxTabs: Int = 5000,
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

    companion object {
        /**
         * Picks renderer/load bounds from the device's physical RAM.
         *
         * A Gecko content process costs tens of megabytes, so the resident-renderer cap is the
         * number that has to track RAM: a 4 GB device can only afford the selected tab plus one
         * neighbour, while a 16 GB+ device can keep a full strip warm. [isLowRam] (Android's
         * `ActivityManager.isLowRamDevice`) wins over the raw figure because such builds also
         * reserve less heap per process.
         *
         * The tab cap scales with RAM too, but only as a metadata bound: a suspended entry costs
         * its strings, so flagship devices can hold a very large strip without resident cost.
         * The load deadline and queue slack keep their defaults.
         *
         * The resident caps are deliberately conservative: one live GeckoSession costs roughly
         * 80-150 MB, so a 4 GB device can only afford the selected tab plus one neighbour and
         * even a 16 GB+ device stays at ten sessions. Opening hundreds of tabs therefore queues
         * metadata only; it can never lease hundreds of renderers.
         */
        fun forDeviceRamMb(totalRamMb: Long, isLowRam: Boolean = false): TabLimits = when {
            isLowRam || totalRamMb <= 4096L ->
                TabLimits(maxTabs = 1000, maxLiveSessions = 2, maxLoading = 2)
            totalRamMb <= 8192L ->
                TabLimits(maxTabs = 2500, maxLiveSessions = 4, maxLoading = 3)
            totalRamMb <= 12288L ->
                TabLimits(maxTabs = 3500, maxLiveSessions = 6, maxLoading = 4)
            totalRamMb <= 16384L ->
                TabLimits(maxTabs = 5000, maxLiveSessions = 8, maxLoading = 4)
            else ->
                TabLimits(maxTabs = 5000, maxLiveSessions = 10, maxLoading = 5)
        }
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

    /** Stops the in-flight page load, if any. Engines without a stop hook keep the no-op. */
    fun stop() {}

    fun close()

    /** Applies the tab's mute state; engines without audio support keep the default no-op. */
    fun setMuted(muted: Boolean) {}

    /** Applies the tab's desktop-mode override (null = follow site/global preference). */
    fun setDesktopMode(desktop: Boolean?) {}

    /**
     * Marks this tab as the foreground (active) session.
     *
     * The single-active-video guard calls this with `false` when another tab takes focus, so a
     * background tab can stop competing for audio/video. Engines that cannot throttle keep the
     * default no-op.
     */
    fun setSessionActive(active: Boolean) {}

    /**
     * Stops page media playback for a tab that just lost focus.
     *
     * Called by the single-active-video guard; engines without a media API keep the no-op.
     */
    fun pauseMediaPlayback() {}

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

    /**
     * Closes idle pooled sessions until at most [keepAtMost] remain.
     *
     * Leased sessions are never touched. Returns the number of sessions actually closed, so a
     * memory-pressure caller can report what it reclaimed. Factories without a pool keep the
     * default of closing nothing.
     */
    fun drainPool(keepAtMost: Int = 0): Int = 0
}
