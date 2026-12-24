package com.hyperdm.browser.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyPoliciesTest {
    @Test fun `certificate contains both exact SHA fingerprints`() {
        val details = CertificateFingerprint.details("Test", "Root", byteArrayOf(1, 2, 3))
        assertEquals("70:37:80:71:98:C2:2A:7D:2B:08:07:37:1D:76:37:79:A8:4F:DF:CF", details.sha1)
        assertEquals("03:90:58:C6:F2:C0:CB:49:2C:53:3B:0A:4D:14:EF:77:CC:0F:78:AB:CC:CE:D5:28:7D:84:A1:A2:01:1C:FB:81", details.sha256)
        assertFalse(CertificateFingerprint.digest("SHA-256", byteArrayOf(1)).contains('_'))
    }

    @Test fun `DoH presets and custom IP or hostname are validated and DoT is unsupported`() {
        assertEquals(DnsValidation.SUPPORTED, DnsConfiguration(DnsPreset.CLOUDFLARE).validate())
        assertEquals(DnsValidation.INVALID, DnsConfiguration(DnsPreset.CUSTOM, "1.1.1.1").validate())
        assertEquals(DnsValidation.SUPPORTED, DnsConfiguration(DnsPreset.CUSTOM, "https://1.1.1.1/dns-query").validate())
        assertEquals(DnsValidation.UNSUPPORTED, DnsConfiguration(DnsPreset.DOT_UNSUPPORTED).validate())
    }

    @Test fun `permissions never auto allow sensitive capabilities`() {
        assertEquals(SitePermissionDecision.DENY, SitePermissionResolver.resolve(SitePermissionDefaults(camera = SitePermissionDecision.DENY), null, SitePermissionKind.CAMERA))
        assertEquals(SitePermissionDecision.ASK, SitePermissionResolver.resolve(SitePermissionDefaults(camera = SitePermissionDecision.ALLOW), null, SitePermissionKind.CAMERA))
    }

    @Test fun `WebRTC per-site override strengthens global default`() {
        assertTrue(WebRtcPolicy(globalBlocked = false, siteBlocked = true).blocked)
        assertFalse(WebRtcPolicy(globalBlocked = false, siteBlocked = false).blocked)
    }
}
