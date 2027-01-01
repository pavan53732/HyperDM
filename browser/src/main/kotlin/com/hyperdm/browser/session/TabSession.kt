package com.hyperdm.browser.session

import com.hyperdm.browser.context.ContextMenuTarget
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Owns the navigation state and document identity of one tab.
 *
 * A tab keeps a stable [tabId] for its whole lifetime, including across engine-session
 * release and restore. A document id is minted when the tab is created and again whenever
 * a top-level navigation commits ([onTopLevelNavigationCommitted]); observations stamped
 * with an older document id are rejected by the observation boundary. Navigation is fully
 * per-tab: committing a document here never affects sibling tabs.
 *
 * Engine sessions are attachable/detachable independently of the tab entry
 * ([attachEngine]/[releaseEngine]); releasing an engine never discards the tab or its
 * metadata. The engine reports lifecycle events through [NavigationEventSink]; the
 * GeckoView adapter (Assignment 4) implements [EngineSession] and feeds these callbacks.
 */
class TabSession private constructor(
    val tabId: String,
    private val privacyMode: PrivacyMode,
    initialState: TabNavigationState,
    private val documentIds: IdGenerator,
    private val historyRecorder: HistoryRecorder?,
    private val clock: () -> Long,
) : NavigationEventSink {

    private val _navigation = MutableStateFlow(initialState)
    val navigation: StateFlow<TabNavigationState> = _navigation.asStateFlow()

    private val _engine = MutableStateFlow<EngineSession?>(null)
    val engine: StateFlow<EngineSession?> = _engine.asStateFlow()

    /** New document ids, emitted when a top-level navigation commits. */
    private val _committedDocuments = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val committedDocuments: SharedFlow<String> = _committedDocuments.asSharedFlow()

    /**
     * The long-press target currently showing a context menu, or null when no menu is open.
     * A new valid press replaces the open target; a document change dismisses it.
     */
    private val _contextMenuTarget = MutableStateFlow<ContextMenuTarget?>(null)
    val contextMenuTarget: StateFlow<ContextMenuTarget?> = _contextMenuTarget.asStateFlow()

    private val _documentListeners = mutableListOf<(oldDocumentId: String, newDocumentId: String) -> Unit>()

    private var lastActivityAtEpochMs: Long = clock()

    val isPrivate: Boolean get() = privacyMode == PrivacyMode.PRIVATE

    val currentDocumentId: String get() = _navigation.value.documentId

    // ------------------------------------------------------------------ engine sessions

    /** Attaches an engine session to this tab; the tab entry and metadata are untouched. */
    fun attachEngine(session: EngineSession) {
        _engine.value = session
        touch()
    }

    /**
     * Releases an inactive engine session without discarding the tab entry or metadata.
     * The engine is not closed here; call [closeEngine] when the engine must be shut down.
     */
    fun releaseEngine() {
        _engine.value = null
        touch()
    }

    /** Closes the attached engine (if any) and detaches it. The tab entry survives. */
    fun closeEngine() {
        _engine.value?.close()
        _engine.value = null
    }

    // ------------------------------------------------------------- user navigation commands

    /** Forwards to the attached engine; no-op while no engine is attached. */
    fun loadUrl(url: String) {
        _engine.value?.loadUrl(url)
        touch()
    }

    fun goBack() {
        _engine.value?.goBack()
        touch()
    }

    fun goForward() {
        _engine.value?.goForward()
        touch()
    }

    fun reload() {
        _engine.value?.reload()
        touch()
    }

    /** Forwards to the attached engine; no-op while no engine is attached. */
    fun stop() {
        _engine.value?.stop()
        touch()
    }

    // ------------------------------------------------------- engine lifecycle callbacks

    override fun onTopLevelNavigationStarted(url: String) {
        _navigation.value = _navigation.value.copy(url = url, loading = true, progress = 0)
        touch()
    }

    override fun onTopLevelNavigationCommitted(url: String) {
        val old = _navigation.value.documentId
        val next = documentIds.next()
        _navigation.value = _navigation.value.copy(documentId = next, url = url, loading = false)
        // A menu belongs to the document it was raised on; never carry it across a commit.
        _contextMenuTarget.value = null
        _committedDocuments.tryEmit(next)
        _documentListeners.toList().forEach { it(old, next) }
        if (!isPrivate) historyRecorder?.recordCommittedVisit(this, url)
        touch()
    }

    override fun onTitleChanged(title: String) {
        _navigation.value = _navigation.value.copy(title = title)
        touch()
    }

    override fun onProgressChanged(progress: Int) {
        _navigation.value = _navigation.value.copy(progress = progress, loading = progress < 100)
        touch()
    }

    override fun onCanGoBackChanged(canGoBack: Boolean) {
        _navigation.value = _navigation.value.copy(canGoBack = canGoBack)
        touch()
    }

    override fun onCanGoForwardChanged(canGoForward: Boolean) {
        _navigation.value = _navigation.value.copy(canGoForward = canGoForward)
        touch()
    }

    override fun onLoadError(url: String, errorCode: Int) {
        _navigation.value = _navigation.value.copy(loading = false)
        touch()
    }

    /**
     * Raises the context menu for [target], replacing any open menu. A target that derives
     * no actions (a press on neither a link nor media) raises nothing.
     */
    override fun onContextMenu(target: ContextMenuTarget) {
        if (target.actions().isEmpty()) return
        _contextMenuTarget.value = target
        touch()
    }

    /** Closes the context menu, if one is open. */
    fun dismissContextMenu() {
        _contextMenuTarget.value = null
    }

    // ------------------------------------------------------ document-change invalidation

    /**
     * Registers a listener invoked whenever a top-level navigation commits a new document.
     *
     * Consumers that hold per-document state (e.g. the media catalog's candidates) drop
     * anything scoped to [oldDocumentId] when notified, so stale candidate data never
     * survives a document change.
     */
    fun addDocumentListener(listener: (oldDocumentId: String, newDocumentId: String) -> Unit) {
        _documentListeners += listener
    }

    // -------------------------------------------------------------------------- metadata

    /** Snapshot of the metadata that may be persisted for ordinary tabs. */
    fun toMetadata(): TabMetadata = TabMetadata(
        tabId = tabId,
        documentId = currentDocumentId,
        url = _navigation.value.url,
        title = _navigation.value.title,
        privacyMode = privacyMode,
        lastActivityAtEpochMs = lastActivityAtEpochMs,
    )

    private fun touch() {
        lastActivityAtEpochMs = clock()
    }

    companion object {

        /** Creates a new tab, minting its initial document id. */
        fun create(
            tabId: String,
            privacyMode: PrivacyMode = PrivacyMode.NORMAL,
            documentIds: IdGenerator = IdGenerator.random(),
            historyRecorder: HistoryRecorder? = null,
            clock: () -> Long = System::currentTimeMillis,
        ): TabSession {
            val initialState = TabNavigationState(documentId = documentIds.next())
            return TabSession(tabId, privacyMode, initialState, documentIds, historyRecorder, clock)
        }

        /**
         * Restores a persisted ordinary tab on demand, reusing its stored tab, document,
         * URL, and title identity so late observations and pending approvals keep their
         * provenance. The engine session is attached later via [attachEngine].
         */
        fun restore(
            metadata: TabMetadata,
            documentIds: IdGenerator = IdGenerator.random(),
            historyRecorder: HistoryRecorder? = null,
            clock: () -> Long = System::currentTimeMillis,
        ): TabSession {
            val initialState = TabNavigationState(
                documentId = metadata.documentId,
                url = metadata.url,
                title = metadata.title,
            )
            return TabSession(
                tabId = metadata.tabId,
                privacyMode = metadata.privacyMode,
                initialState = initialState,
                documentIds = documentIds,
                historyRecorder = historyRecorder,
                clock = clock,
            )
        }
    }
}
