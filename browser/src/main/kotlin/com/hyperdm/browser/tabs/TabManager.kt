package com.hyperdm.browser.tabs

import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.session.TabMetadata
import com.hyperdm.browser.session.TabRegistry
import com.hyperdm.browser.session.TabStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Owns every tab record, the bounded scheduler that loads them, and the small pool of live
 * Gecko renderers.
 *
 * Guarantees:
 *  - At most [TabLimits.maxTabs] records are accepted; further requests are rejected explicitly
 *    ([TabEvent.LimitReached]) rather than silently dropped.
 *  - At most [TabLimits.maxLoading] loads run at once and at most [TabLimits.maxLiveSessions]
 *    renderers stay resident. The selected tab is pinned: it is never suspended or evicted.
 *  - A suspended tab keeps only metadata (id, URL, title, state); its renderer, listeners, and
 *    document are released. Selecting it reloads the URL (GeckoView 130 exposes no way to save a
 *    live session state, so history and JavaScript state are not preserved across suspension).
 *  - Work scheduled for a closed tab is cancelled and its result is never applied (a closed id is
 *    checked again when the load finishes).
 *  - Private tabs are in-memory only; [TabRegistry] excludes them from persistence.
 *  - Only one tab plays media at a time: a tab that loses focus is deactivated and its media
 *    paused, unless it is registered as a background-play (Background Play / PiP) tab.
 *
 * [scope] must dispatch asynchronously (e.g. `Dispatchers.Main`, a standard test dispatcher):
 * the scheduler can start a load synchronously from inside a manager lock, and an immediate
 * dispatcher would re-enter the manager before that lock is released.
 */
class TabManager(
    private val engineFactory: TabEngineFactory,
    private val tabStore: TabStore,
    private val scope: CoroutineScope,
    private val limits: TabLimits = TabLimits(),
    private val registry: TabRegistry = TabRegistry(),
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val mutex = Mutex()
    private val records = LinkedHashMap<String, TabEntry>()
    private val engines = HashMap<String, TabEngine>()
    private val watchers = HashMap<String, Job>()

    /** The load coroutine per tab, so a selected tab can preempt a stalled background load. */
    private val loadJobs = HashMap<String, Job>()
    private var selectedId: String? = null
    private var nextTabNumber = 1L
    private var saveJob: Job? = null

    /**
     * Tabs whose persisted metadata changed since the last flush, and tabs removed since then.
     *
     * An id is in at most one of the two sets: the most recent change wins, so a tab that is
     * closed and then restored by Undo is written again instead of being deleted.
     */
    private val dirtyTabIds = LinkedHashSet<String>()
    private val deletedTabIds = LinkedHashSet<String>()

    /** Set when the whole strip must be rewritten (bulk close, reorder, large burst). */
    private var fullSaveRequested = false

    /**
     * Tabs allowed to keep playing media while they are not selected (Background Play / PiP).
     *
     * Guarded by [backgroundPlayLock] rather than [mutex] because [setBackgroundPlayActive] is a
     * plain (non-suspending) call from the UI layer.
     */
    private val backgroundPlayLock = Any()
    private val backgroundPlayTabIds = LinkedHashSet<String>()

    private val scheduler = TabScheduler(
        maxConcurrent = limits.maxLoading,
        maxQueued = limits.maxTabs + limits.maxQueued,
        onStart = { tabId -> scope.launch { loadTab(tabId) } },
    )

    private val _entries = MutableStateFlow<List<TabEntry>>(emptyList())
    val entries: StateFlow<List<TabEntry>> = _entries.asStateFlow()

    private val _rendererGeneration = MutableStateFlow(0L)

    /**
     * Increments whenever a renderer is leased or released. Entry metadata alone cannot signal
     * an engine replacement (the live flag may not change), so views observe this too.
     */
    val rendererGeneration: StateFlow<Long> = _rendererGeneration.asStateFlow()

    private val _selected = MutableStateFlow<TabEntry?>(null)
    val selected: StateFlow<TabEntry?> = _selected.asStateFlow()

    private val recentlyClosed = RecentlyClosedTabs()
    private val _recentlyClosed = MutableStateFlow<List<ClosedTab>>(emptyList())

    /** Closed tabs kept in memory for Undo and the recently-closed list, newest first. */
    val recentlyClosedTabs: StateFlow<List<ClosedTab>> = _recentlyClosed.asStateFlow()

    private val _events = MutableSharedFlow<TabEvent>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<TabEvent> = _events.asSharedFlow()

    /** Restores persisted ordinary tabs as suspended entries; the first one is selected. */
    suspend fun restoreSaved() {
        mutex.withLock {
            for (metadata in tabStore.loadOrdinaryTabs()) {
                if (records.containsKey(metadata.tabId)) continue
                registry.restore(metadata)
                records[metadata.tabId] = TabEntry(
                    tabId = metadata.tabId,
                    url = metadata.url,
                    title = metadata.title,
                    state = if (metadata.url.isBlank()) TabLoadState.QUEUED else TabLoadState.SUSPENDED,
                    privacyMode = metadata.privacyMode,
                    everLoaded = false,
                    lastActivityAtEpochMs = metadata.lastActivityAtEpochMs,
                )
            }
            if (selectedId == null) selectedId = records.keys.firstOrNull()
            publishLocked()
            // Read the selection and the entry under the same lock: a concurrent select() or
            // close() must not make this submit target a stale or already closed tab.
            val id = selectedId
            val entry = id?.let { records[it] }
            if (id != null && entry != null && entry.url.isNotBlank() &&
                entry.state != TabLoadState.LOADING) {
                submitLoadLocked(id, priority = Priority.SELECTED)
            }
        }
    }

    /**
     * Accepts a burst of tab requests. Repeat URLs are accepted as distinct tabs; requests
     * beyond the limit are counted in [OpenResult.rejected] and announced once.
     */
    suspend fun openTabs(urls: List<String>, privacyMode: PrivacyMode = PrivacyMode.NORMAL): OpenResult =
        openUrls(urls, privacyMode, afterTabId = null, desktopMode = null)

    /**
     * Opens one tab; returns null when the tab limit is reached.
     *
     * When [afterTabId] names an open tab the new tab is inserted directly after it (a link
     * opened from a page lands next to its parent); otherwise it appends. [desktopMode] is the
     * per-tab desktop override (null follows the site/global preference).
     */
    suspend fun openTab(
        url: String,
        privacyMode: PrivacyMode = PrivacyMode.NORMAL,
        afterTabId: String? = null,
        desktopMode: Boolean? = null,
    ): String? {
        val result = openUrls(listOf(url), privacyMode, afterTabId, desktopMode)
        return result.acceptedIds.firstOrNull()
    }

    private suspend fun openUrls(
        urls: List<String>,
        privacyMode: PrivacyMode,
        afterTabId: String?,
        desktopMode: Boolean?,
    ): OpenResult {
        if (urls.isEmpty()) return OpenResult(emptyList(), 0)
        val accepted = ArrayList<String>(minOf(urls.size, limits.maxTabs))
        var rejected = 0
        mutex.withLock {
            var anchor = afterTabId
            for (url in urls) {
                if (records.size >= limits.maxTabs) {
                    rejected++
                    continue
                }
                val tabId = newTabIdLocked()
                registry.create(privacyMode = privacyMode, tabId = tabId)
                val entry = TabEntry(
                    tabId = tabId,
                    url = url,
                    privacyMode = privacyMode,
                    desktopMode = desktopMode,
                    lastActivityAtEpochMs = clock(),
                )
                if (anchor != null && records.containsKey(anchor)) {
                    insertAfterLocked(anchor, tabId, entry)
                    // A burst anchored to a parent chains each accepted tab after the last one.
                    anchor = tabId
                } else {
                    records[tabId] = entry
                }
                accepted += tabId
                // The new tab, plus every tab whose strip position shifted behind it.
                markTabDirtyFromLocked(tabId)
            }
            if (accepted.size > BULK_SAVE_THRESHOLD) fullSaveRequested = true
            if (selectedId == null) selectedId = accepted.firstOrNull()
            accepted.forEach { id ->
                submitLoadLocked(id, priority = if (id == selectedId) Priority.SELECTED else Priority.NORMAL)
            }
            publishLocked()
        }
        if (rejected > 0) {
            _events.tryEmit(TabEvent.LimitReached(urls.size, accepted.size, limits.maxTabs))
        }
        scheduleSave()
        return OpenResult(accepted, rejected)
    }

    /**
     * Shows [tabId] in the browser, loading it again when its renderer was released.
     *
     * The selected tab is admitted first, and if every loading slot is held by a stalled
     * background page the oldest such load is preempted (it is re-queued, not lost), so
     * selection does not wait for a 20 s timeout.
     */
    suspend fun select(tabId: String) {
        mutex.withLock {
            val entry = records[tabId] ?: return@withLock
            if (selectedId == tabId) return@withLock
            val previous = selectedId
            selectedId = tabId
            previous?.let { old ->
                scheduler.reprioritize(old, Priority.NORMAL)
                records[old]?.let { records[old] = it.copy(selected = false) }
                // Single-active-video guard: the tab that just lost focus stops competing for
                // audio/video, unless it is explicitly allowed to keep playing in the background
                // (Background Play / picture-in-picture).
                // A tab that is still loading keeps its session active: its player may not have
                // published a media URL yet, and the settle window in [watchEngine] deactivates
                // it once the load finishes.
                if (!isBackgroundPlayLocked(old) && records[old]?.state != TabLoadState.LOADING) {
                    engines[old]?.let { engine ->
                        runCatching { engine.setSessionActive(false) }
                        runCatching { engine.pauseMediaPlayback() }
                    }
                }
            }
            records[tabId] = entry.copy(selected = true, lastActivityAtEpochMs = clock())
            scheduler.reprioritize(tabId, Priority.SELECTED)

            // A blank tab is the start page: it holds no renderer and submits no load.
            if (entry.url.isNotBlank()) {
                val admitted = ensureEngineLocked(tabId)
                when (entry.state) {
                    TabLoadState.SUSPENDED, TabLoadState.QUEUED ->
                        if (admitted) submitLoadLocked(tabId, Priority.SELECTED)
                    TabLoadState.LOADED ->
                        if (!engines.containsKey(tabId) && admitted) {
                            submitLoadLocked(tabId, Priority.SELECTED)
                        }
                    TabLoadState.FAILED, TabLoadState.LOADING -> Unit
                }
                if (scheduler.snapshot().running >= limits.maxLoading) {
                    scheduler.runningIds()
                        .firstOrNull {
                            it != tabId &&
                                records[it]?.state == TabLoadState.LOADING &&
                                loadJobs[it] != null
                        }
                        ?.let(::preemptLocked)
                }
                // Preemption may have freed a renderer; admit and queue the selected tab now.
                if (records[tabId]?.state == TabLoadState.QUEUED && ensureEngineLocked(tabId)) {
                    submitLoadLocked(tabId, Priority.SELECTED)
                }
            }
            // The tab that gained focus is the one allowed to play media.
            engines[tabId]?.let { engine -> runCatching { engine.setSessionActive(true) } }
            publishLocked()
        }
    }

    suspend fun close(tabId: String) {
        closeTabs(listOf(tabId))
    }

    /**
     * Closes each id in [tabIds] as one batch, recording the closed tabs for Undo and the
     * recently-closed list. Unknown ids are ignored.
     */
    suspend fun closeTabs(tabIds: Collection<String>) {
        if (tabIds.isEmpty()) return
        val closed = ArrayList<ClosedTab>()
        mutex.withLock {
            val originalOrder = records.keys.toList()
            for (tabId in tabIds) {
                val entry = records[tabId] ?: continue
                // Use the pre-close index so a batch undo restores the original strip order.
                val index = originalOrder.indexOf(tabId)
                closed += entry.toClosedTab(index)
                records.remove(tabId)
                scheduler.cancel(tabId)
                releaseEngineLocked(tabId)
                registry.remove(tabId)
                setBackgroundPlayActive(tabId, false)
                // Private tabs were never persisted, so there is no row to remove.
                if (!entry.isPrivate) markTabDeletedLocked(tabId)
            }
            if (selectedId == null || !records.containsKey(selectedId)) {
                selectedId = records.keys.firstOrNull()
            }
            if (closed.isNotEmpty()) publishLocked()
        }
        if (closed.isNotEmpty()) {
            recordClosed(closed)
            _events.tryEmit(TabEvent.TabClosed(closed))
        }
        scheduleSave()
    }

    suspend fun closeAll() {
        val closed = ArrayList<ClosedTab>()
        mutex.withLock {
            records.keys.toList().forEachIndexed { index, id ->
                records[id]?.let { closed += it.toClosedTab(index) }
                scheduler.cancel(id)
                releaseEngineLocked(id)
                registry.remove(id)
            }
            records.clear()
            selectedId = null
            synchronized(backgroundPlayLock) { backgroundPlayTabIds.clear() }
            // One empty rewrite is cheaper than a delete per tab.
            fullSaveRequested = true
            publishLocked()
        }
        if (closed.isNotEmpty()) {
            recordClosed(closed)
            _events.tryEmit(TabEvent.TabClosed(closed))
        }
        scheduleSave()
    }

    /**
     * Restores the last close batch (Undo). Returns the restored tab ids, or null when there
     * is nothing to undo. Tabs return at their original positions and the first one is
     * selected so the undo is visible.
     */
    suspend fun undoLastClose(): List<String>? {
        val batch = recentlyClosed.undoLast() ?: return null
        _recentlyClosed.value = recentlyClosed.all()
        return restoreBatch(batch, selectFirst = true)
    }

    /** Restores one recently closed tab by id, removing it from the list and selecting it. */
    suspend fun restoreClosed(tabId: String): String? {
        val closed = recentlyClosed.take(tabId) ?: return null
        _recentlyClosed.value = recentlyClosed.all()
        return restoreBatch(listOf(closed), selectFirst = true).firstOrNull()
    }

    fun clearRecentlyClosed() {
        recentlyClosed.clear()
        _recentlyClosed.value = emptyList()
    }

    private suspend fun restoreBatch(batch: List<ClosedTab>, selectFirst: Boolean): List<String> {
        val restored = ArrayList<String>(batch.size)
        mutex.withLock {
            for (closed in batch) {
                if (records.containsKey(closed.tabId)) continue
                if (records.size >= limits.maxTabs) continue
                runCatching {
                    registry.create(privacyMode = closed.privacyMode, tabId = closed.tabId)
                }.getOrElse { continue }
                val entry = TabEntry(
                    tabId = closed.tabId,
                    url = closed.url,
                    title = closed.title,
                    privacyMode = closed.privacyMode,
                    muted = closed.muted,
                    desktopMode = closed.desktopMode,
                    lastActivityAtEpochMs = clock(),
                )
                insertAtLocked(closed.index.coerceIn(0, records.size), closed.tabId, entry)
                markTabDirtyFromLocked(closed.tabId)
                restored += closed.tabId
            }
            if (restored.isNotEmpty()) {
                if (selectedId == null || (selectFirst && !records.containsKey(selectedId))) {
                    selectedId = restored.first()
                }
                if (selectFirst) selectedId = restored.first()
                restored.forEach { id ->
                    submitLoadLocked(
                        id,
                        priority = if (id == selectedId) Priority.SELECTED else Priority.NORMAL,
                    )
                }
                publishLocked()
            }
        }
        if (restored.isNotEmpty()) scheduleSave()
        return restored
    }

    /**
     * Reorders the tab strip by moving [tabId] to [toIndex]. The selected tab is unchanged;
     * the new order is persisted with the next debounced save.
     */
    suspend fun moveTab(tabId: String, toIndex: Int) {
        mutex.withLock {
            if (!records.containsKey(tabId)) return@withLock
            val keys = records.keys.toList()
            val from = keys.indexOf(tabId)
            val reordered = movedOrder(keys, from, toIndex)
            if (reordered == keys) return@withLock
            val snapshot = records.toMap()
            records.clear()
            for (id in reordered) {
                snapshot[id]?.let { records[id] = it }
            }
            // Every position changed, so the strip is rewritten rather than upserted row by row.
            fullSaveRequested = true
            publishLocked()
        }
        scheduleSave()
    }

    /** Mutes or unmutes one tab's audio, updating its entry and live engine. */
    suspend fun setMuted(tabId: String, muted: Boolean) {
        mutex.withLock {
            val entry = records[tabId] ?: return@withLock
            if (entry.muted == muted) return@withLock
            records[tabId] = entry.copy(muted = muted)
            engines[tabId]?.setMuted(muted)
            markTabDirtyLocked(tabId)
            publishLocked()
        }
        scheduleSave()
    }

    /**
     * Marks [tabId] as allowed to keep playing media while it is not the selected tab
     * (Background Play / picture-in-picture).
     *
     * The single-active-video guard skips such tabs when focus moves away, and [trimMemory]
     * keeps their renderer resident.
     */
    fun setBackgroundPlayActive(tabId: String, active: Boolean) {
        synchronized(backgroundPlayLock) {
            if (active) backgroundPlayTabIds.add(tabId) else backgroundPlayTabIds.remove(tabId)
        }
    }

    /** True when [tabId] may keep playing media in the background. */
    fun isBackgroundPlayActive(tabId: String): Boolean = isBackgroundPlayLocked(tabId)

    /** Reloads one tab's page; a suspended tab is queued to load again. */
    suspend fun reload(tabId: String) {
        mutex.withLock {
            val entry = records[tabId] ?: return@withLock
            if (entry.url.isBlank()) return@withLock
            val engine = engines[tabId]
            if (engine != null) {
                engine.reload()
            } else {
                records[tabId] = entry.copy(state = TabLoadState.QUEUED, progress = 0, lastError = null)
                submitLoadLocked(tabId, priority = if (tabId == selectedId) Priority.SELECTED else Priority.NORMAL)
            }
            publishLocked()
        }
    }

    private fun recordClosed(closed: List<ClosedTab>) {
        recentlyClosed.record(closed)
        _recentlyClosed.value = recentlyClosed.all()
    }

    /** Awaits the scheduled metadata write, including an empty snapshot after closeAll. */
    suspend fun awaitMetadataSave() {
        saveJob?.join()
    }

    /** Re-queues a failed tab. */
    suspend fun retry(tabId: String) {
        mutex.withLock {
            val entry = records[tabId] ?: return@withLock
            if (entry.state != TabLoadState.FAILED) return@withLock
            records[tabId] = entry.copy(state = TabLoadState.QUEUED, lastError = null, progress = 0)
            submitLoadLocked(tabId, priority = if (tabId == selectedId) Priority.SELECTED else Priority.NORMAL)
            publishLocked()
        }
    }

    /** Memory-pressure entry point; schedules suspension on the manager's own scope. */
    fun requestSuspendInactive() {
        scope.launch { suspendInactive() }
    }

    /** Memory pressure: releases every renderer except the selected tab's. */
    suspend fun suspendInactive() {
        mutex.withLock {
            engines.keys.filter { it != selectedId }.forEach { id ->
                val entry = records[id] ?: return@forEach
                if (entry.state == TabLoadState.LOADED) suspendLocked(id)
            }
            publishLocked()
        }
    }

    /**
     * Reclaims memory under pressure.
     *
     * Every live tab is suspended except the selected one and any tab registered through
     * [setBackgroundPlayActive] (a Background Play / PiP tab must keep its renderer). An
     * in-flight load for a non-kept tab is preempted; its own cleanup re-queues it, so the
     * page is not lost. Idle pooled renderers are then drained, keeping one when the pressure
     * is not critical so the next selection does not pay a full renderer start.
     *
     * @param critical true when the system reported critical pressure: drain the pool completely.
     * @return the number of suspended tabs plus the number of drained pooled sessions.
     */
    suspend fun trimMemory(critical: Boolean): Int {
        var suspended = 0
        mutex.withLock {
            val keep = HashSet<String>()
            selectedId?.let { keep.add(it) }
            keep.addAll(backgroundPlaySnapshotLocked())
            for (id in engines.keys.toList()) {
                if (id in keep) continue
                val entry = records[id] ?: continue
                when (entry.state) {
                    TabLoadState.LOADED -> {
                        suspendLocked(id)
                        suspended++
                    }
                    TabLoadState.LOADING -> {
                        // Preemption re-queues the load; the scheduler bounds the retry.
                        preemptLocked(id)
                        suspended++
                    }
                    else -> Unit
                }
            }
            if (suspended > 0) publishLocked()
        }
        // Closing sessions is an engine call: never do it while holding the manager lock.
        val drained = engineFactory.drainPool(keepAtMost = if (critical) 0 else 1)
        return suspended + drained
    }

    /** Live engine for [tabId], when one exists (the UI attaches the selected tab's session). */
    fun engineFor(tabId: String): TabEngine? = engines[tabId]

    // ------------------------------------------------------------------------------ loading

    private suspend fun submitLoad(tabId: String, priority: Int) {
        mutex.withLock { submitLoadLocked(tabId, priority) }
    }

    private fun submitLoadLocked(tabId: String, priority: Int) {
        val entry = records[tabId] ?: return
        // A blank tab is the start page; there is nothing to load until it has a URL.
        if (entry.url.isBlank()) return
        if (entry.state == TabLoadState.LOADING || entry.state == TabLoadState.LOADED) return
        scheduler.submit(tabId, priority)
    }

    private suspend fun loadTab(tabId: String) {
        val self = kotlin.coroutines.coroutineContext[Job]
        val entry = mutex.withLock {
            val current = records[tabId] ?: return@withLock null
            if (current.state == TabLoadState.LOADING) return@withLock null
            if (!ensureEngineLocked(tabId)) {
                records[tabId] = current.copy(
                    state = TabLoadState.FAILED,
                    lastError = "No renderer capacity",
                )
                publishLocked()
                return@withLock null
            }
            if (self != null) loadJobs[tabId] = self
            val updated = current.copy(
                state = TabLoadState.LOADING,
                attempt = current.attempt + 1,
                progress = 0,
                // The old document's title must not survive into the new load.
                title = "",
                lastError = null,
                lastActivityAtEpochMs = clock(),
            )
            records[tabId] = updated
            publishLocked()
            updated
        }
        if (entry == null) {
            scheduler.complete(tabId)
            return
        }
        val engine = engines[tabId]
        try {
            if (engine == null) {
                failTab(tabId, "Could not start a renderer")
                return
            }
            engine.load(entry.url)
            val outcome = withTimeoutOrNull(limits.loadTimeoutMs) {
                engine.state.first { it.ready || it.crashed || it.loadFailed }
            }
            // The document title can land just after page stop; a short grace keeps the
            // page's own marker without delaying untitled pages much.
            val lateTitle = if (outcome != null && !outcome.crashed && outcome.title.isBlank()) {
                withTimeoutOrNull(TITLE_GRACE_MS) { engine.state.first { it.title.isNotBlank() } }
            } else {
                null
            }
            mutex.withLock {
                // Closed, or preempted by a newer attempt: never apply a stale outcome.
                if (loadJobs[tabId] !== self) return@withLock
                val current = records[tabId] ?: return@withLock
                when {
                    outcome == null -> records[tabId] = current.copy(
                        state = TabLoadState.FAILED,
                        lastError = "Timed out",
                    )
                    outcome.crashed -> records[tabId] = current.copy(
                        state = TabLoadState.FAILED,
                        lastError = "Renderer crashed",
                    )
                    outcome.loadFailed -> records[tabId] = current.copy(
                        state = TabLoadState.FAILED,
                        lastError = "Page failed to load",
                    )
                    else -> records[tabId] = current.copy(
                        state = TabLoadState.LOADED,
                        everLoaded = true,
                        title = (lateTitle?.title ?: outcome.title).ifBlank { current.title },
                        progress = 100,
                        live = engines.containsKey(tabId),
                        lastActivityAtEpochMs = clock(),
                    )
                }
                markTabDirtyLocked(tabId)
                publishLocked()
            }
            scheduleSave()
        } catch (e: CancellationException) {
            // Cleanup must run even though this coroutine is already cancelled.
            withContext(NonCancellable) {
                mutex.withLock {
                    val current = records[tabId]
                    if (current != null && current.state == TabLoadState.LOADING) {
                        records[tabId] = current.copy(
                            state = TabLoadState.SUSPENDED,
                            live = engines.containsKey(tabId),
                        )
                    }
                    publishLocked()
                }
            }
            throw e
        } catch (e: Exception) {
            failTab(tabId, "Load failed")
        } finally {
            // No eager trim here: an engine that just finished stays live (bounded by
            // [TabLimits.maxLiveSessions], enforced before every new engine) so late title and
            // state events still reach its tab. Memory pressure or a new load releases it.
            scheduler.complete(tabId)
            withContext(NonCancellable) {
                mutex.withLock {
                    if (loadJobs[tabId] === self) loadJobs.remove(tabId)
                    // A tab preempted for the selected one is queued again, not lost.
                    val current = records[tabId]
                    if (current != null && current.state == TabLoadState.QUEUED) {
                        scheduler.submit(
                            tabId,
                            if (tabId == selectedId) Priority.SELECTED else Priority.NORMAL,
                        )
                    }
                }
            }
        }
    }

    private suspend fun failTab(tabId: String, reason: String) {
        mutex.withLock {
            records[tabId]?.let {
                records[tabId] = it.copy(state = TabLoadState.FAILED, lastError = reason, live = engines.containsKey(tabId))
            }
            publishLocked()
        }
    }

    // --------------------------------------------------------------------- engine lifecycle

    /**
     * Admits a renderer for [tabId] within [TabLimits.maxLiveSessions].
     *
     * Evicts an idle loaded tab first, then preempts an oldest loading tab (which is
     * re-queued by its cancellation handler). Returns false only when nothing can be
     * evicted - the caller must then not load, so the cap is a hard bound.
     */
    private fun ensureEngineLocked(tabId: String): Boolean {
        if (engines.containsKey(tabId)) return true
        // A Background Play / PiP tab must keep its renderer: evicting it would stop the media
        // the user explicitly asked to keep playing.
        val protected = backgroundPlaySnapshotLocked()
        while (engines.size >= limits.maxLiveSessions) {
            val loaded = engines.keys
                .filter {
                    it != selectedId && it !in protected && records[it]?.state == TabLoadState.LOADED
                }
                .minByOrNull { records[it]?.lastActivityAtEpochMs ?: Long.MIN_VALUE }
            if (loaded != null) {
                suspendLocked(loaded)
                continue
            }
            // Never preempt a loading tab here: admission happens for every queued load, and
            // cancelling a load that is immediately re-queued would livelock. Preemption is
            // reserved for an explicit selection (see [select]).
            return false
        }
        val engine = engineFactory.create(tabId, records[tabId]?.isPrivate == true)
        engines[tabId] = engine
        watchers[tabId] = scope.launch { watchEngine(tabId, engine) }
        records[tabId]?.let { entry ->
            // A pooled renderer may carry the previous tab's mute/desktop state; reset both.
            engine.setMuted(entry.muted)
            engine.setDesktopMode(entry.desktopMode)
            records[tabId] = entry.copy(live = true)
        }
        // Settle window: a freshly leased renderer stays the active session even when it is not
        // the selected tab. JS players commonly create their <video> and only then publish the
        // media URL, and a session that is inactive from the first frame never gets that far.
        // The single-active-video guard is applied once the load finishes (see [watchEngine]).
        runCatching { engine.setSessionActive(true) }
        _rendererGeneration.value = _rendererGeneration.value + 1
        return true
    }

    /**
     * Cancels a non-selected load so its slot and renderer can serve a higher-priority tab.
     *
     * The cancelled load's own cleanup re-queues it; its slot is released exactly once by
     * `TabScheduler.complete` in its `finally`, so preemption cannot leak a slot.
     */
    private fun preemptLocked(tabId: String) {
        if (tabId == selectedId) return
        records[tabId]?.let {
            records[tabId] = it.copy(state = TabLoadState.QUEUED, progress = 0)
        }
        loadJobs.remove(tabId)?.cancel()
        scheduler.cancel(tabId)
        releaseEngineLocked(tabId)
        records[tabId]?.let { records[tabId] = it.copy(live = false) }
    }

    /** Gecko sessions currently held by the engine factory (leased plus pooled), or -1. */
    fun rendererCount(): Int = engineFactory.sessionCount()

    private fun suspendLocked(tabId: String) {
        releaseEngineLocked(tabId)
        records[tabId]?.let {
            records[tabId] = it.copy(state = TabLoadState.SUSPENDED, live = false, progress = 0)
        }
    }

    private fun releaseEngineLocked(tabId: String) {
        watchers.remove(tabId)?.cancel()
        engines.remove(tabId)?.close()
        _rendererGeneration.value = _rendererGeneration.value + 1
    }

    private suspend fun watchEngine(tabId: String, engine: TabEngine) = kotlinx.coroutines.coroutineScope {
        launch {
            engine.state.collect { state ->
                if (state.title.isNotBlank()) {
                    // Late title events (after page stop) still reach the tab while it is live.
                    val changed = mutex.withLock {
                        val entry = records[tabId] ?: return@withLock false
                        if (entry.title == state.title) return@withLock false
                        records[tabId] = entry.copy(title = state.title)
                        markTabDirtyLocked(tabId)
                        publishLocked()
                        true
                    }
                    if (changed) scheduleSave()
                }
                // The load finished: a background tab that is not allowed to keep playing now
                // yields the active session, so only one tab plays media at a time.
                if (state.ready) settlePlayback(tabId, engine)
                if (state.crashed) {
                    _events.tryEmit(TabEvent.TabCrashed(tabId))
                    // Handle outside this collector: releasing the engine cancels the watcher.
                    scope.launch {
                        mutex.withLock {
                            if (engines[tabId] === engine) {
                                releaseEngineLocked(tabId)
                                records[tabId]?.let {
                                    records[tabId] = it.copy(
                                        state = TabLoadState.FAILED,
                                        lastError = "Renderer crashed",
                                        live = false,
                                    )
                                }
                                publishLocked()
                            }
                        }
                    }
                }
            }
        }
        launch {
            // A guard-approved new-window request becomes a real tab next to its parent.
            engine.newTabRequests.collect { url -> openTab(url, afterTabId = tabId) }
        }
    }

    /**
     * Applies the single-active-video guard once a load has finished.
     *
     * A tab that is selected, or registered for background play (Background Play / PiP), keeps
     * its session active. Every other tab is deactivated and its media paused, but only after
     * the page finished loading, so a player that needs an active session to publish its media
     * URL is not starved during the initial load.
     */
    private suspend fun settlePlayback(tabId: String, engine: TabEngine) {
        val deactivate = mutex.withLock {
            tabId != selectedId && !isBackgroundPlayLocked(tabId)
        }
        if (!deactivate) return
        runCatching { engine.setSessionActive(false) }
        runCatching { engine.pauseMediaPlayback() }
    }

    // ------------------------------------------------------------------------- bookkeeping

    private fun publishLocked() {
        _entries.value = records.values.map {
            it.copy(selected = it.tabId == selectedId)
        }
        _selected.value = selectedId?.let { records[it] }?.copy(selected = true)
    }

    private fun newTabIdLocked(): String {
        while (true) {
            val id = "tab-${nextTabNumber++}"
            if (!records.containsKey(id) && registry.get(id) == null) return id
        }
    }

    /** Inserts [entry] directly after [afterId] when present; otherwise appends it. */
    private fun insertAfterLocked(afterId: String, tabId: String, entry: TabEntry) {
        val anchor = records.keys.indexOf(afterId)
        if (anchor < 0) {
            records[tabId] = entry
            return
        }
        insertAtLocked(anchor + 1, tabId, entry)
    }

    /** Inserts [entry] at [index] in the strip, clamping to the end. */
    private fun insertAtLocked(index: Int, tabId: String, entry: TabEntry) {
        val snapshot = records.entries.toList()
        records.clear()
        val clamped = index.coerceIn(0, snapshot.size)
        for ((i, pair) in snapshot.withIndex()) {
            if (i == clamped) records[tabId] = entry
            records[pair.key] = pair.value
        }
        if (clamped == snapshot.size) records[tabId] = entry
    }

    private fun isBackgroundPlayLocked(tabId: String): Boolean =
        synchronized(backgroundPlayLock) { backgroundPlayTabIds.contains(tabId) }

    private fun backgroundPlaySnapshotLocked(): Set<String> =
        synchronized(backgroundPlayLock) { backgroundPlayTabIds.toSet() }

    /** Marks [tabId] for a single-row write on the next flush. Private tabs are never stored. */
    private fun markTabDirtyLocked(tabId: String) {
        val entry = records[tabId] ?: return
        if (entry.isPrivate) return
        deletedTabIds.remove(tabId)
        dirtyTabIds.add(tabId)
    }

    /**
     * Marks [tabId] and every tab after it dirty: inserting or restoring a tab shifts the strip
     * positions of the tabs behind it, and the store persists those positions.
     */
    private fun markTabDirtyFromLocked(tabId: String) {
        val keys = records.keys.toList()
        val start = keys.indexOf(tabId)
        if (start < 0) return
        for (index in start until keys.size) markTabDirtyLocked(keys[index])
    }

    /** Marks [tabId] for removal on the next flush. */
    private fun markTabDeletedLocked(tabId: String) {
        dirtyTabIds.remove(tabId)
        deletedTabIds.add(tabId)
    }

    /**
     * Debounces metadata writes.
     *
     * With an incremental store only the tabs touched since the last flush are written, one row
     * each; a bulk change (or a store without incremental support) rewrites the whole strip.
     * The flush itself is not cancellable, so a newer change cannot tear a write in half.
     */
    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch {
            kotlinx.coroutines.delay(SAVE_DEBOUNCE_MS)
            withContext(NonCancellable) { flushPendingSaves() }
        }
    }

    private suspend fun flushPendingSaves() {
        val plan = mutex.withLock {
            val full = fullSaveRequested || !tabStore.supportsIncrementalUpdates
            val plan = SavePlan(
                full = full,
                deletes = if (full) emptyList() else deletedTabIds.toList(),
                upserts = if (full) emptyList() else collectUpsertsLocked(),
            )
            dirtyTabIds.clear()
            deletedTabIds.clear()
            fullSaveRequested = false
            plan
        }
        if (plan.full) {
            tabStore.saveOrdinaryTabs(mutex.withLock { persistentMetadataLocked() })
            return
        }
        for (tabId in plan.deletes) tabStore.deleteTab(tabId)
        for (upsert in plan.upserts) {
            tabStore.upsertTab(upsert.metadata, upsert.position, upsert.muted)
        }
    }

    private fun collectUpsertsLocked(): List<PendingUpsert> {
        if (dirtyTabIds.isEmpty()) return emptyList()
        val positions = HashMap<String, Int>(records.size)
        records.keys.forEachIndexed { index, id -> positions[id] = index }
        return dirtyTabIds.mapNotNull { id ->
            val entry = records[id] ?: return@mapNotNull null
            if (entry.isPrivate) return@mapNotNull null
            PendingUpsert(
                metadata = entry.toMetadataLocked(),
                position = positions[id] ?: 0,
                muted = entry.muted,
            )
        }
    }

    private fun persistentMetadataLocked(): List<TabMetadata> =
        records.values.filter { !it.isPrivate }.map { it.toMetadataLocked() }

    private fun TabEntry.toMetadataLocked(): TabMetadata =
        TabMetadata(
            tabId = tabId,
            documentId = registry.get(tabId)?.currentDocumentId ?: tabId,
            url = url,
            title = title,
            privacyMode = privacyMode,
            lastActivityAtEpochMs = lastActivityAtEpochMs,
        )

    /** One row to write on the next flush. */
    private data class PendingUpsert(
        val metadata: TabMetadata,
        val position: Int,
        val muted: Boolean,
    )

    /** What the next flush must do: a full rewrite, or the rows that changed. */
    private data class SavePlan(
        val full: Boolean,
        val deletes: List<String>,
        val upserts: List<PendingUpsert>,
    )

    /** Priorities: the selected tab always starts before background tabs. */
    private object Priority {
        const val NORMAL = 0
        const val SELECTED = 100
    }

    private companion object {
        /** How long to wait for a title event that lands just after page stop. */
        const val TITLE_GRACE_MS = 3_000L

        /** Debounce before pending metadata writes are flushed. */
        const val SAVE_DEBOUNCE_MS = 500L

        /** A burst larger than this rewrites the strip instead of upserting row by row. */
        const val BULK_SAVE_THRESHOLD = 20
    }
}
