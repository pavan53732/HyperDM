package com.hyperdm.browser

import com.hyperdm.browser.chrome.PageFullscreenState
import com.hyperdm.browser.chrome.UrlStack
import com.hyperdm.browser.context.ContextMenuTarget
import com.hyperdm.browser.geckoview.LiveNavigationPolicyHooks
import com.hyperdm.browser.geckoview.NavigationAction
import com.hyperdm.browser.geckoview.NavigationEventRouter
import com.hyperdm.browser.geckoview.NewSessionAction
import com.hyperdm.browser.geckoview.NewSessionRequest
import com.hyperdm.browser.geckoview.ExternalResponseRequest
import com.hyperdm.browser.geckoview.toContextMenuTarget
import com.hyperdm.browser.geckoview.toHyperDm
import com.hyperdm.browser.manage.SiteProtectionLevelSource
import com.hyperdm.browser.navigation.popup.AdRuleMatcher
import com.hyperdm.browser.navigation.popup.PopupTabContext
import com.hyperdm.browser.navigation.popup.Urls
import com.hyperdm.browser.navigation.redirect.NavigationAdRuleMatcher
import com.hyperdm.browser.permissions.BrowserPermissionDelegate
import com.hyperdm.browser.permissions.HyperDmPermissionDelegate
import com.hyperdm.browser.protection.ProtectionLevel
import com.hyperdm.browser.protection.TabProtectionController
import com.hyperdm.browser.session.IdGenerator
import com.hyperdm.browser.session.NavigationEventSink
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebResponse

/**
 * A GeckoView-backed tab. The session is created here and attached to a [GeckoView] by the UI.
 *
 * Navigation goes through [NavigationEventRouter], which mints a new [BrowserTabState.documentId]
 * exactly once per committed top-level document. The media catalog uses that id to invalidate
 * candidates when the user navigates away, and to reject late observations from the old document.
 *
 * [isPrivate] reflects the tab's privacy mode: when true the underlying engine session was
 * created with private-browsing settings, so it keeps no durable profile storage. Private
 * sessions are never pooled or reused by an ordinary tab.
 */
class GeckoBrowserSession(
    override val id: String,
    private val geckoSession: GeckoSession = GeckoSession(),
    val isPrivate: Boolean = false,
    private val documentIds: IdGenerator = IdGenerator.random(),
    private val onClosed: () -> Unit = {},
    adRules: AdRuleMatcher = AdRuleMatcher { false },
    navigationAdRules: NavigationAdRuleMatcher = NavigationAdRuleMatcher { false },
    popupExceptionAllowed: (sourceSite: String, destinationOrigin: String) -> Boolean =
        { _, _ -> false },
    protectionLevel: SiteProtectionLevelSource =
        SiteProtectionLevelSource { ProtectionLevel.STANDARD },
    /** Resolves the effective desktop mode for a URL (per-site override / global default). */
    private val desktopModeForUrl: (String) -> Boolean = { false },
    /** Reports mute requests for a page URL to the extension bridge. */
    private val onMuteChanged: (url: String, muted: Boolean) -> Unit = { _, _ -> },
    /** Called when a committed document finished loading (Gecko page stop, success only). */
    private val onPageLoaded: () -> Unit = {},
    /** Called when a new document starts loading in this tab (Gecko page start). */
    private val onNavigationStarted: () -> Unit = {},
) : BrowserSession {

    /** Same-module attribution wiring; never exposed outside `:browser`. */
    internal val geckoSessionRef: GeckoSession get() = geckoSession

    private val _state = MutableStateFlow(BrowserTabState())
    override val state: StateFlow<BrowserTabState> = _state.asStateFlow()

    private val _urlStack = MutableStateFlow(UrlStack())

    /** Per-tab committed URL stack backing the Back long-press history menu. */
    val urlStack: StateFlow<UrlStack> = _urlStack.asStateFlow()

    private val _scrollY = MutableStateFlow(0)

    /** Latest page scroll position reported by Gecko, in CSS pixels. */
    val scrollY: StateFlow<Int> = _scrollY.asStateFlow()

    private val pageFullscreenTracker = PageFullscreenState()

    /**
     * True while the page's own content (for example a video element) holds DOM fullscreen.
     *
     * The browser shows its own fullscreen chrome separately; this flow is the page-owned state
     * that feeds `EdgeGestureContext.pageOwnsFullscreen`, so edge gestures stay suppressed while
     * the page receives the touches (2.2.5 / 2.2.18).
     */
    val pageFullscreen: StateFlow<Boolean> = pageFullscreenTracker.active

    private val _muted = MutableStateFlow(false)

    /** Mute state of this renderer's tab. */
    val muted: StateFlow<Boolean> = _muted.asStateFlow()

    private var desktopOverride: Boolean? = null

    /** URLs this renderer asked the extension to mute; unmuting clears every one of them. */
    private val mutedUrls = LinkedHashSet<String>()
    private val mutedLock = Any()

    private var attachedView: GeckoView? = null

    /**
     * The page's currently active [org.mozilla.geckoview.MediaSession], if any.
     *
     * Gecko reports activation/deactivation per document, so the reference is cleared on
     * deactivation and on [close]; a stale session is never paused.
     */
    @Volatile
    private var activeMediaSession: org.mozilla.geckoview.MediaSession? = null

    private val _approvedPopups = MutableSharedFlow<String>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Destinations of popup requests the guard policy allowed; the app may open them as tabs. */
    val approvedPopups: SharedFlow<String> = _approvedPopups.asSharedFlow()

    /** The long-press target currently showing a context menu, or null when none is open. */
    private val _contextMenuTarget = MutableStateFlow<ContextMenuTarget?>(null)
    val contextMenuTarget: StateFlow<ContextMenuTarget?> = _contextMenuTarget.asStateFlow()

    private var lastCommittedDocumentId: String = documentIds.next()

    private val documentListeners = mutableListOf<(oldDocumentId: String, newDocumentId: String) -> Unit>()

    /** Tab/document identity the composed popup, redirect, and protection policies run under. */
    private val popupContext = object : PopupTabContext {
        override val tabId: String get() = id

        override val currentDocumentId: String get() = lastCommittedDocumentId

        override val sourceOrigin: String? get() = Urls.originOf(_state.value.url)

        override fun onDocumentChange(listener: (oldDocumentId: String, newDocumentId: String) -> Unit) {
            documentListeners += listener
        }
    }

    /** Protection state (approvals, notices, blocked-site relaxations) for this tab. */
    val protection: TabProtectionController = TabProtectionController(id)

    /** Content-permission decisions: autoplay allowed, sensitive capabilities denied by default. */
    val permissions: HyperDmPermissionDelegate = HyperDmPermissionDelegate(BrowserPermissionDelegate())

    /** Live guard policy: popup, redirect, and external-launch decisions for this tab. */
    val policy: LiveNavigationPolicyHooks = LiveNavigationPolicyHooks(
        context = popupContext,
        protection = protection,
        adRules = adRules,
        navigationAdRules = navigationAdRules,
        popupExceptionAllowed = popupExceptionAllowed,
        protectionLevel = protectionLevel,
        currentUrl = { _state.value.url },
    )

    private val router = NavigationEventRouter(
        object : NavigationEventSink {
            override fun onTopLevelNavigationStarted(url: String) {
                _state.value = _state.value.copy(
                    navigationGeneration = _state.value.navigationGeneration + 1,
                    url = url,
                    progress = 0,
                    loading = true,
                    finished = false,
                    loadFailed = false,
                )
            }

            override fun onTopLevelNavigationCommitted(url: String) {
                val previous = lastCommittedDocumentId
                val next = documentIds.next()
                lastCommittedDocumentId = next
                _state.value = _state.value.copy(
                    documentId = next,
                    url = url,
                    loading = false,
                )
                _urlStack.value = _urlStack.value.commit(url, _state.value.title)
                _scrollY.value = 0
                // DOM fullscreen belongs to the document that requested it.
                pageFullscreenTracker.onDocumentChanged()
                if (_muted.value) notifyMuted(url)
                // A menu belongs to the document it was raised on; never carry it across a commit.
                _contextMenuTarget.value = null
                // Policies invalidate their pending approvals and remember the old document.
                documentListeners.toList().forEach { it(previous, next) }
            }

            override fun onTitleChanged(title: String) {
                _state.value = _state.value.copy(title = title)
                _urlStack.value = _urlStack.value.updateTitle(title)
            }

            override fun onProgressChanged(progress: Int) {
                _state.value = _state.value.copy(
                    progress = progress,
                    loading = progress < 100,
                    finished = _state.value.finished || progress >= 100,
                )
            }

            override fun onCanGoBackChanged(canGoBack: Boolean) {
                _state.value = _state.value.copy(canGoBack = canGoBack)
            }

            override fun onCanGoForwardChanged(canGoForward: Boolean) {
                _state.value = _state.value.copy(canGoForward = canGoForward)
            }

            override fun onLoadError(url: String, errorCode: Int) {
                _state.value = _state.value.copy(loading = false)
            }

            override fun onContextMenu(target: ContextMenuTarget) {
                if (target.actions().isEmpty()) return
                _contextMenuTarget.value = target
            }
        },
        policy,
    )

    init {
        geckoSession.permissionDelegate = permissions
        geckoSession.scrollDelegate = object : GeckoSession.ScrollDelegate {
            override fun onScrollChanged(session: GeckoSession, scrollX: Int, scrollY: Int) {
                _scrollY.value = scrollY
            }
        }
        geckoSession.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny>? {
                val action = router.onLoadRequest(request.toHyperDm())
                return if (action == NavigationAction.DENY) {
                    GeckoResult.fromValue(AllowOrDeny.DENY)
                } else {
                    null
                }
            }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                router.onLocationChange(url)
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                router.onCanGoBackChanged(canGoBack)
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                router.onCanGoForwardChanged(canGoForward)
            }

            override fun onNewSession(
                session: GeckoSession,
                uri: String,
            ): GeckoResult<GeckoSession>? {
                // The guard policy decides (and records the block) first. An allowed popup
                // is surfaced for the tab manager to open as a real browser tab; the engine
                // itself has no opener, so null makes window.open() fail for this session.
                if (router.onNewSession(NewSessionRequest(url = uri)) == NewSessionAction.ALLOW) {
                    _approvedPopups.tryEmit(uri)
                }
                return null
            }
        }
        geckoSession.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                router.onPageStart(url)
                onNavigationStarted()
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                router.onProgressChanged(progress)
            }

            override fun onSecurityChange(session: GeckoSession, security: GeckoSession.ProgressDelegate.SecurityInformation) {
                _state.value = _state.value.copy(
                    certificate = com.hyperdm.browser.security.SessionCertificateReader.read(security).certificate,
                )
            }
            override fun onPageStop(session: GeckoSession, success: Boolean) {
                _state.value = _state.value.copy(
                    loading = false,
                    finished = true,
                    loadFailed = !success,
                )
                if (success) onPageLoaded()
            }
        }
        geckoSession.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                router.onTitleChanged(title ?: "")
            }

            override fun onCrash(session: GeckoSession) {
                _state.value = _state.value.copy(
                    loading = false,
                    finished = true,
                    crashed = true,
                )
            }

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                router.onExternalResponse(
                    ExternalResponseRequest(
                        url = response.uri,
                        statusCode = response.statusCode,
                        contentType = response.headers.entries
                            .firstOrNull { it.key.equals("content-type", ignoreCase = true) }
                            ?.value,
                        requestExternalApp = response.requestExternalApp,
                    ),
                )
            }

            override fun onContextMenu(
                session: GeckoSession,
                x: Int,
                y: Int,
                element: GeckoSession.ContentDelegate.ContextElement,
            ) {
                router.onContextMenu(element.toContextMenuTarget())
            }

            /** Page-owned (DOM) fullscreen, for example a video element taking over the screen. */
            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
                pageFullscreenTracker.onFullScreenChanged(fullScreen)
            }
        }
        geckoSession.mediaSessionDelegate = object : org.mozilla.geckoview.MediaSession.Delegate {
            override fun onActivated(
                session: GeckoSession,
                mediaSession: org.mozilla.geckoview.MediaSession,
            ) {
                activeMediaSession = mediaSession
            }

            override fun onDeactivated(
                session: GeckoSession,
                mediaSession: org.mozilla.geckoview.MediaSession,
            ) {
                if (activeMediaSession === mediaSession) activeMediaSession = null
            }
        }
    }

    fun attachTo(view: GeckoView) {
        attachedView = view
        view.setSession(geckoSession)
    }

    fun detachFrom(view: GeckoView) {
        if (attachedView === view) {
            attachedView = null
            view.releaseSession()
        }
    }

    /** Closes the context menu, if one is open. */
    fun dismissContextMenu() {
        _contextMenuTarget.value = null
    }

    /**
     * Detaches and closes the engine session. For a private session the [onClosed] hook also
     * clears that session's storage context (see [HyperDMBrowser.createSession]); Gecko already
     * keeps private-browsing data ephemeral, so closing never leaves durable profile state.
     */
    fun close() {
        attachedView?.let(::detachFrom)
        try {
            pageFullscreenTracker.onDocumentChanged()
            activeMediaSession = null
            geckoSession.close()
        } finally {
            onClosed()
        }
    }

    override fun loadUrl(url: String) {
        applyDesktopMode(desktopOverride ?: desktopModeForUrl(url))
        _scrollY.value = 0
        // A new document starts outside DOM fullscreen, even on a pooled renderer.
        pageFullscreenTracker.onDocumentChanged()
        // Update state before loadUri so synchronous/fast onPageStop callbacks (e.g. about:blank)
        // cannot be overwritten back to loading = true.
        _state.value = _state.value.copy(
            url = url,
            title = "",
            progress = 0,
            loading = true,
            finished = false,
            loadFailed = false,
            crashed = false,
        )
        geckoSession.loadUri(url)
        if (_muted.value) notifyMuted(url)
    }

    override fun goBack() {
        geckoSession.goBack()
    }

    override fun goForward() {
        geckoSession.goForward()
    }

    override fun reload() {
        geckoSession.reload()
    }

    override fun stop() {
        geckoSession.stop()
    }

    /**
     * Marks this session as the foreground/background Gecko session.
     *
     * A background session stops decoding media and throttles timers, which is what actually
     * frees the hardware decoders a background tab would otherwise hold.
     */
    fun setActive(active: Boolean) {
        runCatching { geckoSession.setActive(active) }
    }

    /**
     * Pauses the page's active media element, if any.
     *
     * Used together with [setActive]`(false)` when another tab takes focus: pausing stops the
     * playback itself, while deactivation releases the decoders.
     */
    fun pauseMedia() {
        runCatching { activeMediaSession?.takeIf { it.isActive }?.pause() }
    }

    /**
     * Clears this session's back/forward history (Gecko's in-memory session history).
     *
     * The tab stays on its current page; only navigating back or forward to earlier pages is
     * removed. Main-thread only, like the other GeckoSession APIs.
     */
    fun purgeHistory() {
        geckoSession.purgeHistory()
        _state.value = _state.value.copy(canGoBack = false, canGoForward = false)
        _urlStack.value = UrlStack()
    }

    /**
     * Mutes or unmutes this tab's page audio through the extension bridge.
     *
     * Muting remembers every URL the tab visits while muted so the extension can re-apply the
     * state on each page; unmuting clears all of them. The state is also re-asserted when the
     * same value is set again (for example on a freshly leased renderer).
     */
    fun setMuted(muted: Boolean) {
        if (_muted.value == muted) {
            if (muted) notifyMuted(_state.value.url)
            return
        }
        _muted.value = muted
        if (muted) {
            notifyMuted(_state.value.url)
        } else {
            val urls = synchronized(mutedLock) {
                mutedUrls.toList().also { mutedUrls.clear() }
            }
            urls.forEach { url -> onMuteChanged(url, false) }
        }
    }

    private val _findResults = MutableStateFlow(com.hyperdm.browser.tabs.FindInPageState())
    val findResults: StateFlow<com.hyperdm.browser.tabs.FindInPageState> = _findResults.asStateFlow()
    private var lastFindQuery: String = ""

    fun findInPage(query: String) {
        lastFindQuery = query
        if (query.isEmpty()) {
            clearFind()
            return
        }
        geckoSession.finder.find(query, 0).accept { result ->
            if (result != null) {
                _findResults.value = com.hyperdm.browser.tabs.FindInPageState(
                    query = query,
                    currentMatch = result.current,
                    totalMatches = result.total,
                )
            }
        }
    }

    fun findNext() {
        if (lastFindQuery.isEmpty()) return
        geckoSession.finder.find(null, 0).accept { result ->
            if (result != null) {
                _findResults.value = com.hyperdm.browser.tabs.FindInPageState(
                    query = lastFindQuery,
                    currentMatch = result.current,
                    totalMatches = result.total,
                )
            }
        }
    }

    fun findPrevious() {
        if (lastFindQuery.isEmpty()) return
        geckoSession.finder.find(null, GeckoSession.FINDER_FIND_BACKWARDS).accept { result ->
            if (result != null) {
                _findResults.value = com.hyperdm.browser.tabs.FindInPageState(
                    query = lastFindQuery,
                    currentMatch = result.current,
                    totalMatches = result.total,
                )
            }
        }
    }

    fun clearFind() {
        lastFindQuery = ""
        geckoSession.finder.clear()
        _findResults.value = com.hyperdm.browser.tabs.FindInPageState()
    }

    fun setJavascriptEnabled(enabled: Boolean) {
        if (geckoSession.settings.allowJavascript != enabled) {
            geckoSession.settings.allowJavascript = enabled
        }
    }

    /** Sets the per-tab desktop override (null follows the per-site/global preference). */
    fun setDesktopOverride(desktop: Boolean?) {
        desktopOverride = desktop
        applyDesktopMode(desktop ?: desktopModeForUrl(_state.value.url))
    }

    private fun applyDesktopMode(desktop: Boolean) {
        val settings = geckoSession.settings
        val viewport = if (desktop) {
            GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
        } else {
            GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        }
        val userAgent = if (desktop) {
            GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
        } else {
            GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        }
        if (settings.viewportMode != viewport) settings.setViewportMode(viewport)
        if (settings.userAgentMode != userAgent) settings.setUserAgentMode(userAgent)
    }

    private fun notifyMuted(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        synchronized(mutedLock) {
            mutedUrls.remove(trimmed)
            mutedUrls.add(trimmed)
            while (mutedUrls.size > MAX_MUTED_URLS) mutedUrls.remove(mutedUrls.first())
        }
        onMuteChanged(trimmed, true)
    }

    private companion object {
        const val MAX_MUTED_URLS = 32
    }
}
