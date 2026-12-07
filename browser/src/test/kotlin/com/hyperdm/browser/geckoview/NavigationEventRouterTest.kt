package com.hyperdm.browser.geckoview

import com.hyperdm.browser.session.IdGenerator
import com.hyperdm.browser.session.TabSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationEventRouterTest {

    private fun tab(): TabSession = TabSession.create(
        tabId = "tab-1",
        documentIds = IdGenerator.sequential("doc"),
    )

    private fun router(
        tab: TabSession,
        hooks: NavigationPolicyHooks = NeutralNavigationPolicyHooks,
    ): NavigationEventRouter = NavigationEventRouter(tab, hooks)

    // ------------------------------------------------------------------ document identity

    @Test
    fun `allowed top-level load commits exactly one new document`() {
        val tab = tab()
        val router = router(tab)
        val d0 = tab.currentDocumentId

        assertEquals(NavigationAction.ALLOW, router.onLoadRequest(NavigationRequest("https://example.com/a")))

        assertTrue(router.onLocationChange("https://example.com/a"))
        val d1 = tab.currentDocumentId
        assertFalse(d1 == d0)
        assertEquals("https://example.com/a", tab.navigation.value.url)
        assertFalse(tab.navigation.value.loading)

        // A second location change without a pending load must not mint again.
        assertFalse(router.onLocationChange("https://example.com/a"))
        assertEquals(d1, tab.currentDocumentId)
    }

    @Test
    fun `redirect chain commits exactly one document for the final location`() {
        val tab = tab()
        val router = router(tab)
        val d0 = tab.currentDocumentId

        router.onLoadRequest(NavigationRequest("https://a.example", isRedirect = false))
        router.onLoadRequest(NavigationRequest("https://b.example", isRedirect = true))

        assertTrue(router.onLocationChange("https://b.example"))
        val d1 = tab.currentDocumentId
        assertFalse(d1 == d0)
        assertEquals("https://b.example", tab.navigation.value.url)
    }

    @Test
    fun `location change without a pending load does not mint`() {
        val tab = tab()
        val router = router(tab)
        val d0 = tab.currentDocumentId

        assertFalse(router.onLocationChange("https://example.com/"))
        assertEquals(d0, tab.currentDocumentId)
        assertEquals("", tab.navigation.value.url)
    }

    @Test
    fun `denied top-level load never arms the commit gate`() {
        val tab = tab()
        val hooks = RecordingHooks(loadDecision = NavigationAction.DENY)
        val router = router(tab, hooks)
        val d0 = tab.currentDocumentId

        assertEquals(NavigationAction.DENY, router.onLoadRequest(NavigationRequest("https://example.com/ad")))

        // Even if the engine reports a location change, no document is minted for a
        // blocked navigation.
        assertFalse(router.onLocationChange("https://example.com/ad"))
        assertEquals(d0, tab.currentDocumentId)

        // A later, allowed navigation commits normally.
        hooks.loadDecision = NavigationAction.ALLOW
        assertEquals(NavigationAction.ALLOW, router.onLoadRequest(NavigationRequest("https://example.com/ok")))
        assertTrue(router.onLocationChange("https://example.com/ok"))
        assertFalse(tab.currentDocumentId == d0)
    }

    @Test
    fun `new-window requests forward but never arm the current tab gate`() {
        val tab = tab()
        val hooks = RecordingHooks()
        val router = router(tab, hooks)
        val d0 = tab.currentDocumentId

        val action = router.onLoadRequest(
            NavigationRequest("https://pop.example", target = NavigationTarget.NEW, hasUserGesture = true),
        )
        assertEquals(NavigationAction.ALLOW, action)
        assertEquals("https://pop.example", hooks.loadRequests.single().url)
        assertEquals(NavigationTarget.NEW, hooks.loadRequests.single().target)
        assertTrue(hooks.loadRequests.single().hasUserGesture)

        assertFalse(router.onLocationChange("https://pop.example"))
        assertEquals(d0, tab.currentDocumentId)
    }

    @Test
    fun `subframe requests forward but never affect document identity`() {
        val tab = tab()
        val hooks = RecordingHooks()
        val router = router(tab, hooks)
        val d0 = tab.currentDocumentId

        val action = router.onSubframeLoadRequest(
            NavigationRequest("https://ad.example/tracker.js", isSubframe = true),
        )
        assertEquals(NavigationAction.ALLOW, action)
        assertTrue(hooks.subframeRequests.single().isSubframe)

        assertFalse(router.onLocationChange("https://example.com"))
        assertEquals(d0, tab.currentDocumentId)
    }

    @Test
    fun `onPageStart arms the gate even without a load request`() {
        val tab = tab()
        val router = router(tab)
        val d0 = tab.currentDocumentId

        router.onPageStart("https://example.com")
        assertTrue(tab.navigation.value.loading)
        assertEquals("https://example.com", tab.navigation.value.url)

        assertTrue(router.onLocationChange("https://example.com"))
        assertFalse(tab.currentDocumentId == d0)
        assertFalse(tab.navigation.value.loading)
    }

    @Test
    fun `null location change falls back to the last known url`() {
        val tab = tab()
        val router = router(tab)

        router.onLoadRequest(NavigationRequest("https://example.com"))
        assertTrue(router.onLocationChange(null))
        assertEquals("https://example.com", tab.navigation.value.url)
    }

    @Test
    fun `committing in one tab never touches another tab`() {
        val a = tab()
        val b = TabSession.create(tabId = "tab-2", documentIds = IdGenerator.sequential("doc"))
        val ra = router(a)
        val rb = router(b)
        val bDoc = b.currentDocumentId
        val bState = b.navigation.value

        ra.onLoadRequest(NavigationRequest("https://a.example"))
        assertTrue(ra.onLocationChange("https://a.example"))

        assertEquals(bDoc, b.currentDocumentId)
        assertEquals(bState, b.navigation.value)

        rb.onLoadRequest(NavigationRequest("https://b.example"))
        assertTrue(rb.onLocationChange("https://b.example"))
        assertFalse(b.currentDocumentId == bDoc)
    }

    // ------------------------------------------------------------------ new session + external responses

    @Test
    fun `new-session requests reach the hooks and the action is returned`() {
        val tab = tab()
        val hooks = RecordingHooks(newSessionDecision = NewSessionAction.DENY)
        val router = router(tab, hooks)

        assertEquals(NewSessionAction.DENY, router.onNewSession(NewSessionRequest("https://pop.example")))
        assertEquals("https://pop.example", hooks.newSessions.single().url)

        hooks.newSessionDecision = NewSessionAction.ALLOW
        assertEquals(NewSessionAction.ALLOW, router.onNewSession(NewSessionRequest("https://pop.example/2")))
        assertEquals(2, hooks.newSessions.size)
    }

    @Test
    fun `external responses reach the hooks with translated fields`() {
        val tab = tab()
        val hooks = RecordingHooks()
        val router = router(tab, hooks)

        router.onExternalResponse(
            ExternalResponseRequest(
                url = "https://files.example/report.pdf",
                statusCode = 200,
                contentType = "application/pdf",
                requestExternalApp = true,
            ),
        )

        val event = hooks.externalResponses.single()
        assertEquals("https://files.example/report.pdf", event.url)
        assertEquals(200, event.statusCode)
        assertEquals("application/pdf", event.contentType)
        assertTrue(event.requestExternalApp)
    }

    // ------------------------------------------------------------------ sink forwarding

    @Test
    fun `title, progress, back-forward and load error forward to the tab state`() {
        val tab = tab()
        val router = router(tab)

        router.onTitleChanged("Example")
        assertEquals("Example", tab.navigation.value.title)

        router.onProgressChanged(50)
        assertEquals(50, tab.navigation.value.progress)
        assertTrue(tab.navigation.value.loading)

        router.onCanGoBackChanged(true)
        assertTrue(tab.navigation.value.canGoBack)

        router.onCanGoForwardChanged(true)
        assertTrue(tab.navigation.value.canGoForward)

        router.onProgressChanged(100)
        assertFalse(tab.navigation.value.loading)

        router.onLoadError("https://example.com", -1)
        assertFalse(tab.navigation.value.loading)
    }

    // ------------------------------------------------------------------ recording hooks

    private class RecordingHooks(
        var loadDecision: NavigationAction = NavigationAction.ALLOW,
        var subframeDecision: NavigationAction = NavigationAction.ALLOW,
        var newSessionDecision: NewSessionAction = NewSessionAction.ALLOW,
    ) : NavigationPolicyHooks {

        val loadRequests = mutableListOf<NavigationRequest>()
        val subframeRequests = mutableListOf<NavigationRequest>()
        val newSessions = mutableListOf<NewSessionRequest>()
        val externalResponses = mutableListOf<ExternalResponseRequest>()

        override fun onLoadRequest(request: NavigationRequest): NavigationAction {
            loadRequests += request
            return loadDecision
        }

        override fun onSubframeLoadRequest(request: NavigationRequest): NavigationAction {
            subframeRequests += request
            return subframeDecision
        }

        override fun onNewSession(request: NewSessionRequest): NewSessionAction {
            newSessions += request
            return newSessionDecision
        }

        override fun onExternalResponse(request: ExternalResponseRequest) {
            externalResponses += request
        }
    }
}
