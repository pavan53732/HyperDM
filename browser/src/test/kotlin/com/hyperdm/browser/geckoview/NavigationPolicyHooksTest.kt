package com.hyperdm.browser.geckoview

import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationPolicyHooksTest {

    @Test
    fun `neutral hooks allow every event and forward external responses`() {
        val hooks = NeutralNavigationPolicyHooks

        assertEquals(NavigationAction.ALLOW, hooks.onLoadRequest(NavigationRequest("https://example.com")))
        assertEquals(
            NavigationAction.ALLOW,
            hooks.onSubframeLoadRequest(NavigationRequest("https://cdn.example/player.js", isSubframe = true)),
        )
        assertEquals(NewSessionAction.ALLOW, hooks.onNewSession(NewSessionRequest("https://pop.example")))

        // Must not throw and must be observable: the event surface stays open.
        hooks.onExternalResponse(ExternalResponseRequest(url = "https://files.example/v.mp4", statusCode = 200))
    }

    @Test
    fun `hook surface carries the context policy workers need`() {
        val loadRequest = NavigationRequest(
            url = "https://cross.example/page",
            target = NavigationTarget.CURRENT,
            hasUserGesture = true,
            isRedirect = false,
            isDirectNavigation = false,
            triggerUri = "https://a.example",
        )
        assertEquals("https://cross.example/page", loadRequest.url)
        assertEquals(NavigationTarget.CURRENT, loadRequest.target)
        assert(loadRequest.hasUserGesture)
        assert(!loadRequest.isRedirect)
        assert(!loadRequest.isSubframe)
        assertEquals("https://a.example", loadRequest.triggerUri)

        val popup = NewSessionRequest(url = "https://pop.example", triggerUri = "https://a.example")
        assertEquals("https://pop.example", popup.url)
        assertEquals("https://a.example", popup.triggerUri)

        val external = ExternalResponseRequest(
            url = "https://files.example/report.pdf",
            statusCode = 200,
            contentType = "application/pdf",
            requestExternalApp = true,
        )
        assertEquals("https://files.example/report.pdf", external.url)
        assertEquals(200, external.statusCode)
        assertEquals("application/pdf", external.contentType)
        assert(external.requestExternalApp)
    }
}
