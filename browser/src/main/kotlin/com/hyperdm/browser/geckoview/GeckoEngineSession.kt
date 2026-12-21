package com.hyperdm.browser.geckoview

import com.hyperdm.browser.context.ContextMenuTarget
import com.hyperdm.browser.context.ContextMenuTargetKind
import com.hyperdm.browser.session.EngineSession
import com.hyperdm.browser.session.TabSession
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse

/**
 * GeckoView-backed [EngineSession] wired to its [TabSession].
 *
 * - Maps GeckoView navigation callbacks onto [NavigationEventRouter], which feeds the
 *   tab's [com.hyperdm.browser.session.NavigationEventSink] (document identity, URL,
 *   title, progress) and consults [NavigationPolicyHooks] for decisions.
 * - New-session (popup) requests are offered to the hooks; when allowed,
 *   [newSessionOpener] supplies the fresh [GeckoSession] (the app registers the tab and
 *   keeps a reference to the returned session). When no opener is wired, allowed popups
 *   are nevertheless refused (null) rather than orphaned — matching GeckoView's
 *   contract that a null return makes `window.open()` fail.
 * - External responses ([GeckoSession.ContentDelegate.onExternalResponse]) have no
 *   engine-level deny channel; they are forwarded to the hooks for app-side handling.
 * - Attaching/detaching never touches tab metadata: use [TabSession.attachEngine],
 *   [TabSession.releaseEngine], or [TabSession.closeEngine] for lifecycle.
 */
class GeckoEngineSession(
    private val tab: TabSession,
    private val geckoSession: GeckoSession,
    hooks: NavigationPolicyHooks = NeutralNavigationPolicyHooks,
    private val newSessionOpener: (url: String) -> GeckoSession? = { null },
) : EngineSession {

    private val router = NavigationEventRouter(tab, hooks)

    init {
        geckoSession.navigationDelegate = object : GeckoSession.NavigationDelegate {

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny>? =
                respond(router.onLoadRequest(request.toHyperDm()))

            override fun onSubframeLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny>? =
                respond(router.onSubframeLoadRequest(request.toHyperDm(isSubframe = true)))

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
                val action = router.onNewSession(NewSessionRequest(url = uri))
                if (action == NewSessionAction.DENY) return null
                val opened = newSessionOpener(uri) ?: return null
                return GeckoResult.fromValue(opened)
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError,
            ): GeckoResult<String>? {
                router.onLoadError(uri ?: "", error.code)
                return null
            }
        }

        geckoSession.progressDelegate = object : GeckoSession.ProgressDelegate {

            override fun onPageStart(session: GeckoSession, url: String) {
                router.onPageStart(url)
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                router.onProgressChanged(progress)
            }
        }

        geckoSession.contentDelegate = object : GeckoSession.ContentDelegate {

            override fun onTitleChange(session: GeckoSession, title: String?) {
                router.onTitleChanged(title ?: "")
            }

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                router.onExternalResponse(
                    ExternalResponseRequest(
                        url = response.uri,
                        statusCode = response.statusCode,
                        contentType = response.headers.contentType(),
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
        }
    }

    /** Stable tab id this engine session serves. */
    val tabId: String get() = tab.tabId

    /** Current document id of the served tab, for observation attribution. */
    val currentDocumentId: String get() = tab.currentDocumentId

    /** (tabId, documentId) pair for stamping observations. */
    val currentAttribution: Pair<String, String> get() = tab.tabId to tab.currentDocumentId

    override fun loadUrl(url: String) {
        geckoSession.loadUri(url)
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

    override fun close() {
        geckoSession.close()
    }

    private companion object {

        /** null means ALLOW to GeckoView; only denials need an explicit result. */
        fun respond(action: NavigationAction): GeckoResult<AllowOrDeny>? =
            if (action == NavigationAction.DENY) {
                GeckoResult.fromValue(AllowOrDeny.DENY)
            } else {
                null
            }
    }
}

/** Translates a GeckoView [GeckoSession.NavigationDelegate.LoadRequest] into the engine-neutral [NavigationRequest]. */
internal fun GeckoSession.NavigationDelegate.LoadRequest.toHyperDm(
    isSubframe: Boolean = false,
): NavigationRequest = NavigationRequest(
    url = uri,
    target = when (target) {
        GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW -> NavigationTarget.NEW
        GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT -> NavigationTarget.CURRENT
        else -> NavigationTarget.NONE
    },
    hasUserGesture = hasUserGesture,
    isRedirect = isRedirect,
    isDirectNavigation = isDirectNavigation,
    isSubframe = isSubframe,
    triggerUri = triggerUri,
)

/** Case-insensitive Content-Type lookup over the response headers. */
private fun Map<String, String>?.contentType(): String? {
    if (this == null) return null
    return entries.firstOrNull { it.key.equals("content-type", ignoreCase = true) }?.value
}

/**
 * Translates a GeckoView long-press element into the engine-neutral [ContextMenuTarget].
 *
 * GeckoView reports absent attributes as empty strings; they are normalized to null so an
 * empty `href` never becomes a menu row. The element type names a media kind; a plain anchor
 * is [ContextMenuTargetKind.LINK], and everything else is [ContextMenuTargetKind.NONE].
 */
internal fun GeckoSession.ContentDelegate.ContextElement.toContextMenuTarget(): ContextMenuTarget {
    val link = linkUri?.takeIf { it.isNotBlank() }
    val media = srcUri?.takeIf { it.isNotBlank() }
    val kind = when (type) {
        GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE -> ContextMenuTargetKind.IMAGE
        GeckoSession.ContentDelegate.ContextElement.TYPE_VIDEO -> ContextMenuTargetKind.VIDEO
        GeckoSession.ContentDelegate.ContextElement.TYPE_AUDIO -> ContextMenuTargetKind.AUDIO
        else -> if (link != null) ContextMenuTargetKind.LINK else ContextMenuTargetKind.NONE
    }
    return ContextMenuTarget(
        kind = kind,
        linkUri = link,
        mediaUri = media,
        title = title?.takeIf { it.isNotBlank() },
        altText = altText?.takeIf { it.isNotBlank() },
        linkText = linkText?.takeIf { it.isNotBlank() },
    )
}
