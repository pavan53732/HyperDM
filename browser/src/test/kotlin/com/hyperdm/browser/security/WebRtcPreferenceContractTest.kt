package com.hyperdm.browser.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebRtcPreferenceContractTest {
    @Test fun `WebRTC policy strengthens global setting independently of filter state`() {
        val policy = WebRtcPolicy(globalBlocked = true, siteBlocked = false)
        assertTrue(policy.blocked)
        assertFalse(WebRtcPolicy(globalBlocked = false, siteBlocked = false).blocked)
    }

    @Test fun `readback must prove the requested global value`() {
        assertTrue(acceptedWebRtcReadback(true, Result.success(true)).getOrThrow())
        assertTrue(acceptedWebRtcReadback(false, Result.success(true)).isFailure)
        assertTrue(acceptedWebRtcReadback(true, Result.failure(IllegalStateException("unavailable"))).isFailure)
    }
}
