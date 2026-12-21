package com.hyperdm.media.discovery

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeEligibilityTest {

    @Test
    fun `clean direct url is probe eligible`() {
        assertTrue(ProbeEligibility.isProbeEligible("https://cdn.example/videos/a.mp4"))
        assertTrue(ProbeEligibility.isProbeEligible("https://cdn.example/videos/a.mp4?quality=hd"))
    }

    @Test
    fun `known signed-parameter names are not eligible`() {
        assertFalse(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?X-Amz-Signature=abc"))
        assertFalse(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?X-Goog-Credential=abc"))
        assertFalse(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?Signature=abc"))
        assertFalse(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?token=s3cret"))
        assertFalse(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?GoogleAccessId=svc@x.iam"))
        assertFalse(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?Policy=base64&Signature=abc&Key-Pair-Id=A"))
        assertFalse(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?Expires=1710000000"))
    }

    @Test
    fun `parameter names are case-insensitive`() {
        assertFalse(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?TOKEN=abc"))
        assertFalse(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?X-Amz-Expires=3600"))
    }

    @Test
    fun `session-required candidates are never probed`() {
        assertFalse(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4", sessionRequired = true))
    }

    @Test
    fun `more than three query parameters is treated as possibly signed`() {
        assertFalse(
            ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?x=1&y=2&z=3&w=4"),
        )
        assertTrue(
            ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?x=1&y=2&z=3"),
        )
    }

    @Test
    fun `ambiguous short parameter names are signed only for credential-shaped values`() {
        // Short, plain values are ordinary query parameters, not signatures.
        // These three assertions replace the old over-broad ones (formerly assertFalse).
        assertTrue(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?c=abc"))
        assertTrue(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?t=abc&s=def"))
        assertTrue(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?e=1&h=2"))
        assertTrue(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?t=123"))
        assertTrue(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?u=user"))
        assertTrue(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?alt=json"))
        // Credential-shaped values still block the probe.
        assertFalse(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?t=abc123def456ghi789"))
        assertFalse(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?s=QUJDREVGR0hJSktM"))
        assertFalse(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?e=9f86d081884c7d65"))
    }

    @Test
    fun `fragment and empty query do not block eligibility`() {
        assertTrue(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4#frag"))
        assertTrue(ProbeEligibility.isProbeEligible("https://cdn.example/v.mp4?"))
    }
}
