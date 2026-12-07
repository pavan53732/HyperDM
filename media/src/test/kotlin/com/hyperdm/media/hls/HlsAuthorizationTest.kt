package com.hyperdm.media.hls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HlsAuthorizationTest {

    @Test
    fun `same-origin references are authorized`() {
        val policy = HlsSourcePolicy.sameOriginAs(HlsTestFixtures.MASTER_URL)
        assertTrue(policy.isAuthorized("https://cdn.example.com/hls/video-720.m3u8"))
        assertTrue(policy.isAuthorized("https://cdn.example.com/other/path.ts"))
        assertFalse(policy.isAuthorized("https://other.example.net/hls/video.m3u8"))
        assertFalse(policy.isAuthorized("http://cdn.example.com/hls/video.m3u8")) // scheme mismatch
        assertFalse(policy.isAuthorized("https://cdn.example.com:8443/hls/video.m3u8")) // port mismatch
    }

    @Test
    fun `allow-list policy covers multiple CDN origins`() {
        val policy = HlsSourcePolicy.allowing(
            listOf(
                "https://cdn.example.com",
                "https://media2.example.net:8443",
            ),
        )
        assertTrue(policy.isAuthorized("https://cdn.example.com/a.ts"))
        assertTrue(policy.isAuthorized("https://media2.example.net:8443/b.ts"))
        assertFalse(policy.isAuthorized("https://media2.example.net/b.ts")) // default port not allowed
        assertFalse(policy.isAuthorized("https://unlisted.example.com/b.ts"))
    }

    @Test
    fun `non-HTTP(S) schemes are never authorized`() {
        val policy = HlsSourcePolicy.sameOriginAs(HlsTestFixtures.MASTER_URL)
        assertFalse(policy.isAuthorized("file:///etc/passwd"))
        assertFalse(policy.isAuthorized("data:text/plain;base64,SGVsbG8="))
        assertFalse(policy.isAuthorized("skd://license"))
        assertFalse(policy.isAuthorized("not a url"))
    }

    @Test
    fun `master with a cross-origin variant is rejected as unauthorized`() {
        try {
            HlsAnalyzer.analyzeMaster(
                HlsTestFixtures.MASTER_CROSS_ORIGIN,
                HlsTestFixtures.MASTER_URL,
                HlsSourcePolicy.sameOriginAs(HlsTestFixtures.MASTER_URL),
            )
            fail("Expected UNAUTHORIZED")
        } catch (e: HlsRejectedException) {
            assertEquals(HlsRejectionReason.UNAUTHORIZED, e.reason)
            // Diagnostic messages must not leak URLs.
            assertFalse(e.message!!.contains("other.example.net"))
            assertFalse(e.message!!.contains("cdn.example.com"))
        }
    }

    @Test
    fun `master cross-origin variant is allowed when the policy lists that origin`() {
        val policy = HlsSourcePolicy.allowing(
            listOf("https://cdn.example.com", "https://other.example.net"),
        )
        val result = HlsAnalyzer.analyzeMaster(
            HlsTestFixtures.MASTER_CROSS_ORIGIN,
            HlsTestFixtures.MASTER_URL,
            policy,
        )
        assertTrue(result is HlsAnalysisResult.MasterReady)
        assertEquals(2, (result as HlsAnalysisResult.MasterReady).master.variants.size)
    }

    @Test
    fun `media with an unauthorized segment is rejected`() {
        val crossSegmentMedia = """
            #EXTM3U
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.000,
            https://evil.example.net/seg.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        try {
            HlsAnalyzer.analyzeMedia(
                crossSegmentMedia,
                "https://cdn.example.com/hls/media.m3u8",
                HlsSourcePolicy.sameOriginAs(HlsTestFixtures.MASTER_URL),
            )
            fail("Expected UNAUTHORIZED")
        } catch (e: HlsRejectedException) {
            assertEquals(HlsRejectionReason.UNAUTHORIZED, e.reason)
        }
    }

    @Test
    fun `media with an unauthorized initialization segment is rejected`() {
        val badMap = """
            #EXTM3U
            #EXT-X-MAP:URI="https://evil.example.net/init.mp4"
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.000,
            seg.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        try {
            HlsAnalyzer.analyzeMedia(
                badMap,
                "https://cdn.example.com/hls/media.m3u8",
                HlsSourcePolicy.sameOriginAs(HlsTestFixtures.MASTER_URL),
            )
            fail("Expected UNAUTHORIZED")
        } catch (e: HlsRejectedException) {
            assertEquals(HlsRejectionReason.UNAUTHORIZED, e.reason)
        }
    }

    @Test
    fun `media with a data URI segment is rejected`() {
        val dataUriMedia = """
            #EXTM3U
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.000,
            data:application/octet-stream;base64,SGVsbG8=
            #EXT-X-ENDLIST
        """.trimIndent()
        try {
            HlsAnalyzer.analyzeMedia(
                dataUriMedia,
                "https://cdn.example.com/hls/media.m3u8",
                HlsSourcePolicy.sameOriginAs(HlsTestFixtures.MASTER_URL),
            )
            fail("Expected UNAUTHORIZED")
        } catch (e: HlsRejectedException) {
            assertEquals(HlsRejectionReason.UNAUTHORIZED, e.reason)
        }
    }
}
