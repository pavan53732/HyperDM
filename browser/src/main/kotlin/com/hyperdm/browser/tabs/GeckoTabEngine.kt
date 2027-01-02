package com.hyperdm.browser.tabs

import com.hyperdm.browser.BrowserTabState
import com.hyperdm.browser.GeckoBrowserSession
import com.hyperdm.browser.HyperDMBrowser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [TabEngine] backed by a GeckoView session leased from [GeckoTabEngineFactory].
 *
 * The wrapper is the tab's view of a shared renderer: state is forwarded while leased, and
 * [close] returns the renderer to the pool instead of destroying it. The underlying
 * [GeckoBrowserSession] is exposed for the UI to attach the selected tab.
 */
class GeckoTabEngine internal constructor(
    val session: GeckoBrowserSession,
    private val tabId: String,
    private val attribute: (String?) -> Unit = {},
    private val onRelease: (GeckoBrowserSession) -> Unit,
) : TabEngine {

    init {
        // A pooled renderer serves many tabs over time; media observations belong to the
        // tab that currently leases it.
        attribute(tabId)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _state = MutableStateFlow(TabEngineState())
    override val state: Flow<TabEngineState> = _state

    private val _newTabRequests = MutableSharedFlow<String>(extraBufferCapacity = 8)
    override val newTabRequests: Flow<String> = _newTabRequests.asSharedFlow()

    private var released = false

    /**
     * A pooled session carries the previous page's state until this tab loads. Nothing is
     * forwarded before then, so a stale title can never be attributed to this tab.
     */
    @Volatile
    private var active = false

    /** True while this tab is the foreground session (see [setSessionActive]). */
    @Volatile
    private var sessionActive = false

    /**
     * True when this engine muted the session itself for the single-active-video guard, so
     * reactivation can undo exactly that mute and not a user-requested one.
     */
    @Volatile
    private var mutedByGuard = false

    private val forwarders: List<Job> = listOf(
        scope.launch {
            session.state.collect { state ->
                if (!active && !state.crashed) return@collect
                val previous = _state.value
                _state.value = if (state.crashed) {
                    // A crashed renderer reports no document. Keep the last known URL and title so
                    // the tab stays identifiable and reloadable instead of going blank, and keep
                    // `crashed` set so the manager can surface the failure and offer a retry.
                    state.toEngineState().copy(
                        url = state.url.ifBlank { previous.url },
                        title = state.title.ifBlank { previous.title },
                        crashed = true,
                    )
                } else {
                    state.toEngineState()
                }
            }
        },
        scope.launch {
            session.approvedPopups.collect { _newTabRequests.tryEmit(it) }
        },
    )

    override suspend fun load(url: String) {
        active = true
        withContext(Dispatchers.Main) { session.loadUrl(url) }
    }

    override fun goBack() = session.goBack()

    override fun goForward() = session.goForward()

    override fun reload() = session.reload()

    override fun stop() = session.stop()

    override fun setMuted(muted: Boolean) {
        // An explicit mute request supersedes the guard's temporary mute, so reactivation must
        // not undo it.
        mutedByGuard = false
        session.setMuted(muted)
    }

    override fun setDesktopMode(desktop: Boolean?) = session.setDesktopOverride(desktop)
    override val findResults: Flow<FindInPageState> get() = session.findResults
    override fun findInPage(query: String) = session.findInPage(query)
    override fun findNext() = session.findNext()
    override fun findPrevious() = session.findPrevious()
    override fun clearFind() = session.clearFind()
    override fun setJavascriptEnabled(enabled: Boolean) = session.setJavascriptEnabled(enabled)

    /**
     * Marks this tab as the foreground session.
     *
     * Focus is expressed through `GeckoSession.setActive`, which stops a background session from
     * decoding media and throttles its timers. The mute bridge is kept as a second lever so a
     * background tab's audio never competes with the foreground tab. Reactivation undoes a
     * guard mute so the tab's own mute state wins again.
     */
    override fun setSessionActive(active: Boolean) {
        if (sessionActive == active) return
        sessionActive = active
        if (active) {
            runCatching { session.setActive(true) }
            if (mutedByGuard) {
                mutedByGuard = false
                runCatching { session.setMuted(false) }
            }
        } else {
            runCatching { session.setActive(false) }
            muteForGuard()
        }
    }

    /**
     * Stops this tab's media when another tab takes focus.
     *
     * Pausing the page's [org.mozilla.geckoview.MediaSession] stops playback, and the mute is
     * remembered so [setSessionActive] can undo it. Callers that exempt a background-play tab
     * (see `TabManager`) never reach this method, so PiP and background audio keep working.
     */
    override fun pauseMediaPlayback() {
        runCatching { session.pauseMedia() }
        muteForGuard()
    }

    private fun muteForGuard() {
        // Never claim a mute the user already asked for: only remember our own.
        if (session.muted.value) return
        mutedByGuard = true
        runCatching { session.setMuted(true) }
    }

    /** Idempotent: returns the renderer to the pool exactly once. */
    override fun close() {
        if (released) return
        released = true
        // Never return a muted renderer to the pool for the next tab.
        runCatching { session.setMuted(false) }
        forwarders.forEach(Job::cancel)
        // The per-engine SupervisorJob would otherwise outlive the tab and leak its scope.
        scope.cancel()
        attribute(null)
        onRelease(session)
    }
}

private fun BrowserTabState.toEngineState() = TabEngineState(
    url = url,
    title = title,
    progress = progress,
    loading = loading,
    finished = finished,
    loadFailed = loadFailed,
    crashed = crashed,
)

/**
 * Creates tab engines over a fixed pool of at most [poolSize] Gecko sessions.
 *
 * Without pooling, every loaded tab spawns a fresh Gecko content process; a burst of a
 * thousand loads then churns hundreds of processes and exhausts memory before the old ones
 * are reaped. With pooling the app owns a constant number of sessions for its lifetime:
 * a released session is reset to `about:blank` (dropping its document) and handed to the
 * next tab. If every pooled session is busy the factory falls back to one temporary
 * session, which the scheduler bounds to the in-flight loads.
 *
 * Non-pooled sessions (private and overflow) are additionally capped by [maxOpenSessions]:
 * once the factory holds that many sessions, the oldest idle pooled renderer — or, failing
 * that, the oldest non-pooled one — is evicted before a new session is created, so a burst of
 * hundreds of tabs cannot grow the session count without bound.
 */
class GeckoTabEngineFactory(
    private val browser: HyperDMBrowser,
    private val poolSize: Int = 6,
    private val maxOpenSessions: Int = (poolSize * 2).coerceAtLeast(8),
) : TabEngineFactory {

    private val lock = Any()
    private val idle = ArrayDeque<GeckoBrowserSession>()
    private val pooled = HashSet<GeckoBrowserSession>()

    /**
     * Non-pooled sessions (private and overflow) in creation order, so the oldest can be
     * evicted first when the factory is at [maxOpenSessions]. Guarded by [lock].
     */
    private val extraSessions = ArrayDeque<GeckoBrowserSession>()

    /** Every session this factory owns: leased, idle, private and overflow. */
    private val openSessions = HashSet<GeckoBrowserSession>()
    private var created = 0

    override fun create(tabId: String, isPrivate: Boolean): TabEngine {
        val evicted = ArrayList<GeckoBrowserSession>()
        val session = if (isPrivate) {
            // Private renderers are never pooled: handing one to an ordinary tab (or reusing it
            // for another private tab) would leak private storage across contexts. It is closed
            // instead of reset to about:blank when released (see [release]).
            synchronized(lock) {
                evictForCapacityLocked(evicted)
                browser.createSession("private-$tabId", isPrivate = true).also {
                    extraSessions.addLast(it)
                    openSessions.add(it)
                }
            }
        } else {
            synchronized(lock) {
                idle.removeFirstOrNull() ?: if (created < poolSize) {
                    created++
                    browser.createSession("pool-$created").also {
                        pooled.add(it)
                        openSessions.add(it)
                    }
                } else {
                    null
                }
            } ?: synchronized(lock) {
                evictForCapacityLocked(evicted)
                browser.createSession("overflow-$tabId").also {
                    extraSessions.addLast(it)
                    openSessions.add(it)
                }
            }
        }
        // Closing is a main-thread engine call, so evicted renderers are closed outside the lock.
        evicted.forEach { victim -> runCatching { victim.close() } }

        return GeckoTabEngine(
            session = session,
            tabId = tabId,
            attribute = { id -> browser.attributeSession(session, id) },
            onRelease = ::release,
        )
    }

    /** Open Gecko sessions: leased plus idle pooled ones. */
    override fun sessionCount(): Int = synchronized(lock) { openSessions.size }

    /**
     * Closes idle pooled sessions until at most [keepAtMost] remain.
     *
     * Only sessions sitting in the idle queue are candidates: a leased session belongs to a live
     * tab and is never closed here. Sessions are removed from the bookkeeping under the lock and
     * closed outside it, because `GeckoSession.close()` is a main-thread engine call that must not
     * run while the factory lock is held.
     */
    override fun drainPool(keepAtMost: Int): Int {
        val keep = keepAtMost.coerceAtLeast(0)
        val drained = ArrayList<GeckoBrowserSession>()
        synchronized(lock) {
            while (idle.size > keep) {
                val session = idle.removeLast()
                pooled.remove(session)
                openSessions.remove(session)
                created--
                drained += session
            }
        }
        drained.forEach { session -> runCatching { session.close() } }
        return drained.size
    }

    /**
     * Frees one session slot when the factory already holds [maxOpenSessions] sessions.
     *
     * An idle pooled renderer is preferred: it is already reset and cheap to recreate later.
     * Only when nothing is idle is the oldest non-pooled (private or overflow) session evicted.
     * If every session is a leased pooled one there is nothing safe to close — a live tab owns
     * it — so the cap is exceeded rather than breaking that tab.
     *
     * Victims are appended to [evicted] and closed by the caller outside the lock, because
     * `GeckoSession.close()` is a main-thread engine call that must not run under the lock.
     */
    private fun evictForCapacityLocked(evicted: MutableList<GeckoBrowserSession>) {
        if (openSessions.size < maxOpenSessions) return
        val victim = idle.removeFirstOrNull()?.also {
            pooled.remove(it)
            created--
        } ?: extraSessions.removeFirstOrNull()
        if (victim != null) {
            openSessions.remove(victim)
            evicted += victim
        }
    }

    private fun release(session: GeckoBrowserSession) {
        if (session.isPrivate) {
            // Closing discards the private context and clears its storage; nothing is pooled.
            synchronized(lock) {
                extraSessions.remove(session)
                openSessions.remove(session)
            }
            session.close()
            return
        }
        if (session.state.value.crashed) {
            synchronized(lock) {
                if (pooled.remove(session)) created--
                extraSessions.remove(session)
                openSessions.remove(session)
            }
            session.close()
            return
        }
        val isPooled = synchronized(lock) { pooled.contains(session) }
        if (!isPooled) {
            // An overflow renderer is not part of the pool budget; never let it idle forever.
            synchronized(lock) {
                extraSessions.remove(session)
                openSessions.remove(session)
            }
            session.close()
            return
        }
        // Reset the renderer so the next tab leasing it inherits no renderer state from this tab:
        //   - clear back/forward session history (GeckoSession.purgeHistory) and the mirrored
        //     canGoBack/canGoForward state,
        //   - drop the document (about:blank, no DOM/media/title state),
        //   - reset protection to Standard with no stale relaxation, blocks, approvals or notices.
        session.purgeHistory()
        session.loadUrl(ABOUT_BLANK)
        session.setDesktopOverride(null)
        session.protection.close()
        synchronized(lock) { idle.addLast(session) }
    }

    private companion object {
        const val ABOUT_BLANK = "about:blank"
    }
}
