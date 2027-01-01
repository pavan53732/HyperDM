package com.hyperdm.browser.tabs

import com.hyperdm.browser.BrowserTabState
import com.hyperdm.browser.GeckoBrowserSession
import com.hyperdm.browser.HyperDMBrowser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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

    private val forwarders: List<Job> = listOf(
        scope.launch {
            session.state.collect { state ->
                if (active || state.crashed) _state.value = state.toEngineState()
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

    override fun setMuted(muted: Boolean) = session.setMuted(muted)

    override fun setDesktopMode(desktop: Boolean?) = session.setDesktopOverride(desktop)
    override val findResults: Flow<FindInPageState> get() = session.findResults
    override fun findInPage(query: String) = session.findInPage(query)
    override fun findNext() = session.findNext()
    override fun findPrevious() = session.findPrevious()
    override fun clearFind() = session.clearFind()
    override fun setJavascriptEnabled(enabled: Boolean) = session.setJavascriptEnabled(enabled)

    /** Idempotent: returns the renderer to the pool exactly once. */
    override fun close() {
        if (released) return
        released = true
        // Never return a muted renderer to the pool for the next tab.
        runCatching { session.setMuted(false) }
        forwarders.forEach(Job::cancel)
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
 */
class GeckoTabEngineFactory(
    private val browser: HyperDMBrowser,
    private val poolSize: Int = 6,
) : TabEngineFactory {

    private val lock = Any()
    private val idle = ArrayDeque<GeckoBrowserSession>()
    private val pooled = HashSet<GeckoBrowserSession>()
    private val open = HashSet<GeckoBrowserSession>()
    private var created = 0

    override fun create(tabId: String, isPrivate: Boolean): TabEngine {
        val session = if (isPrivate) {
            // Private renderers are never pooled: handing one to an ordinary tab (or reusing it
            // for another private tab) would leak private storage across contexts. It is closed
            // instead of reset to about:blank when released (see [release]).
            browser.createSession("private-$tabId", isPrivate = true).also {
                synchronized(lock) { open.add(it) }
            }
        } else {
            synchronized(lock) {
                idle.removeFirstOrNull() ?: if (created < poolSize) {
                    created++
                    browser.createSession("pool-$created").also {
                        pooled.add(it)
                        open.add(it)
                    }
                } else {
                    null
                }
            } ?: browser.createSession("overflow-$tabId").also {
                synchronized(lock) { open.add(it) }
            }
        }

        return GeckoTabEngine(
            session = session,
            tabId = tabId,
            attribute = { id -> browser.attributeSession(session, id) },
            onRelease = ::release,
        )
    }

    /** Open Gecko sessions: leased plus idle pooled ones. */
    override fun sessionCount(): Int = synchronized(lock) { open.size }

    private fun release(session: GeckoBrowserSession) {
        if (session.isPrivate) {
            // Closing discards the private context and clears its storage; nothing is pooled.
            synchronized(lock) { open.remove(session) }
            session.close()
            return
        }
        if (session.state.value.crashed) {
            synchronized(lock) {
                if (pooled.remove(session)) created--
                open.remove(session)
            }
            session.close()
            return
        }
        val isPooled = synchronized(lock) { pooled.contains(session) }
        if (!isPooled) {
            // An overflow renderer is not part of the pool budget; never let it idle forever.
            synchronized(lock) { open.remove(session) }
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
