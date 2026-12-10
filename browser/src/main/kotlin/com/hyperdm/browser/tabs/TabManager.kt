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
        }
        selectedId?.let { id ->
            val entry = records[id]
            if (entry != null && entry.url.isNotBlank() && entry.state != TabLoadState.LOADING) {
                submitLoad(id, priority = Priority.SELECTED)
            }
        }
    }

    /**
     * Accepts a burst of tab requests. Repeat URLs are accepted as distinct tabs; requests
     * beyond the limit are counted in [OpenResult.rejected] and announced once.
     */
    suspend fun openTabs(urls: List<String>, privacyMode: PrivacyMode = PrivacyMode.NORMAL): OpenResult {
        if (urls.isEmpty()) return OpenResult(emptyList(), 0)
        val accepted = ArrayList<String>(minOf(urls.size, limits.maxTabs))
        var rejected = 0
        mutex.withLock {
            for (url in urls) {
                if (records.size >= limits.maxTabs) {
                    rejected++
                    continue
                }
                val tabId = newTabIdLocked()
                registry.create(privacyMode = privacyMode, tabId = tabId)
                records[tabId] = TabEntry(
                    tabId = tabId,
                    url = url,
                    privacyMode = privacyMode,
                    lastActivityAtEpochMs = clock(),
                )
                accepted += tabId
            }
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

    /** Opens one tab; returns null when the tab limit is reached. */
    suspend fun openTab(url: String, privacyMode: PrivacyMode = PrivacyMode.NORMAL): String? {
        val result = openTabs(listOf(url), privacyMode)
        return result.acceptedIds.firstOrNull()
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
            }
            records[tabId] = entry.copy(selected = true, lastActivityAtEpochMs = clock())
            scheduler.reprioritize(tabId, Priority.SELECTED)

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
            publishLocked()
        }
    }

    suspend fun close(tabId: String) {
        mutex.withLock {
            records.remove(tabId) ?: return@withLock
            scheduler.cancel(tabId)
            releaseEngineLocked(tabId)
            registry.remove(tabId)
            if (selectedId == tabId) {
                selectedId = records.keys.firstOrNull()
            }
            publishLocked()
        }
        scheduleSave()
    }

    suspend fun closeAll() {
        mutex.withLock {
            records.keys.toList().forEach { id ->
                scheduler.cancel(id)
                releaseEngineLocked(id)
                registry.remove(id)
            }
            records.clear()
            selectedId = null
            publishLocked()
        }
        scheduleSave()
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

    /** Live engine for [tabId], when one exists (the UI attaches the selected tab's session). */
    fun engineFor(tabId: String): TabEngine? = engines[tabId]

    // ------------------------------------------------------------------------------ loading

    private suspend fun submitLoad(tabId: String, priority: Int) {
        mutex.withLock { submitLoadLocked(tabId, priority) }
    }

    private fun submitLoadLocked(tabId: String, priority: Int) {
        val entry = records[tabId] ?: return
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
                publishLocked()
            }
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
        while (engines.size >= limits.maxLiveSessions) {
            val loaded = engines.keys
                .filter { it != selectedId && records[it]?.state == TabLoadState.LOADED }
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
        records[tabId]?.let { records[tabId] = it.copy(live = true) }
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
                    mutex.withLock {
                        records[tabId]?.let { entry ->
                            if (entry.title != state.title) {
                                records[tabId] = entry.copy(title = state.title)
                                publishLocked()
                            }
                        }
                    }
                }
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
            // A guard-approved new-window request becomes a real tab, never a renderer.
            engine.newTabRequests.collect { url -> openTabs(listOf(url)) }
        }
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

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch {
            kotlinx.coroutines.delay(/* debounce */ 500)
            val metadata = mutex.withLock {
                records.values
                    .filter { !it.isPrivate }
                    .map {
                        TabMetadata(
                            tabId = it.tabId,
                            documentId = registry.get(it.tabId)?.currentDocumentId ?: it.tabId,
                            url = it.url,
                            title = it.title,
                            privacyMode = it.privacyMode,
                            lastActivityAtEpochMs = it.lastActivityAtEpochMs,
                        )
                    }
            }
            tabStore.saveOrdinaryTabs(metadata)
        }
    }

    /** Priorities: the selected tab always starts before background tabs. */
    private object Priority {
        const val NORMAL = 0
        const val SELECTED = 100
    }

    private companion object {
        /** How long to wait for a title event that lands just after page stop. */
        const val TITLE_GRACE_MS = 3_000L
    }
}
