package com.hyperdm.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

/**
 * A GeckoView-backed tab. The session is created here and attached to a [GeckoView] by the UI.
 * Progress and navigation callbacks update [state].
 */
class GeckoBrowserSession(
    override val id: String,
    private val geckoSession: GeckoSession = GeckoSession(),
) : BrowserSession {

    private val _state = MutableStateFlow(BrowserTabState())
    override val state: StateFlow<BrowserTabState> = _state.asStateFlow()

    private var attachedView: GeckoView? = null

    init {
        geckoSession.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                _state.value = _state.value.copy(canGoBack = canGoBack)
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                _state.value = _state.value.copy(canGoForward = canGoForward)
            }
        }
        geckoSession.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, progress: Int) {
                _state.value = _state.value.copy(progress = progress, loading = progress < 100)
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

    fun close() {
        attachedView?.let(::detachFrom)
        geckoSession.close()
    }

    override fun loadUrl(url: String) {
        geckoSession.loadUri(url)
        _state.value = _state.value.copy(url = url, progress = 0, loading = true)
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
}