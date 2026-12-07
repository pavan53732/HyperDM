package com.hyperdm.browser.manage

import com.hyperdm.browser.protection.ProtectionLevel
import com.hyperdm.browser.protection.SiteKey
import com.hyperdm.browser.protection.TabProtectionController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteControlStoreTest {

    private val site = SiteKey("example.com")

    @Test
    fun `unknown sites default to standard protection`() {
        val store = SiteControlStore()
        val s = store.stateFor(site)
        assertEquals(ProtectionLevel.STANDARD, s.protectionLevel)
        assertTrue(s.networkFilteringEnabled)
        assertTrue(s.cosmeticRulesEnabled)
        assertTrue(s.overlayNeutralizationEnabled)
        assertEquals(JavascriptPolicy.ENABLED, s.javascript)
        assertEquals(CookiesPolicy.ACCEPT_ALL, s.cookies)
        assertEquals(NotificationsPolicy.BLOCK, s.notifications)
        assertFalse(s.relaxed)
    }

    @Test
    fun `toggle flips standard and relaxed`() {
        val store = SiteControlStore()
        val relaxed = store.toggleProtectionLevel(site)
        assertEquals(ProtectionLevel.RELAXED, relaxed.protectionLevel)
        assertTrue(relaxed.relaxed)

        val standard = store.toggleProtectionLevel(site)
        assertEquals(ProtectionLevel.STANDARD, standard.protectionLevel)
    }

    @Test
    fun `controls are per-site and remove restores defaults`() {
        val store = SiteControlStore()
        store.toggleProtectionLevel(SiteKey("a.example"))
        assertEquals(ProtectionLevel.STANDARD, store.stateFor(SiteKey("b.example")).protectionLevel)

        assertTrue(store.remove(SiteKey("a.example")))
        assertEquals(ProtectionLevel.STANDARD, store.stateFor(SiteKey("a.example")).protectionLevel)
    }

    @Test
    fun `knobs update as state`() {
        val store = SiteControlStore()
        store.setJavascript(site, JavascriptPolicy.DISABLED)
        store.setCookies(site, CookiesPolicy.SITE_ONLY)
        store.setNotifications(site, NotificationsPolicy.ALLOW)
        store.setNetworkFiltering(site, false)
        store.setCosmeticRules(site, false)
        store.setOverlayNeutralization(site, false)

        val s = store.stateFor(site)
        assertEquals(JavascriptPolicy.DISABLED, s.javascript)
        assertEquals(CookiesPolicy.SITE_ONLY, s.cookies)
        assertEquals(NotificationsPolicy.ALLOW, s.notifications)
        assertFalse(s.networkFilteringEnabled)
        assertFalse(s.cosmeticRulesEnabled)
        assertFalse(s.overlayNeutralizationEnabled)
    }

    @Test
    fun `hook prefers temporary tab relaxation over durable control`() {
        val tab = TabProtectionController("tab-1", clock = { 0L })
        val store = SiteControlStore()
        val hook = ProtectionLevelHook({ tab }, store)

        assertEquals(ProtectionLevel.STANDARD, hook.levelFor(site))

        // Durable site control relaxed -> effective relaxed.
        store.toggleProtectionLevel(site)
        assertEquals(ProtectionLevel.RELAXED, hook.levelFor(site))

        // Temporary relaxation (Page broken?) wins even when durable is standard again.
        store.setProtectionLevel(site, ProtectionLevel.STANDARD)
        tab.relaxForSite(site)
        assertEquals(ProtectionLevel.RELAXED, hook.levelFor(site))

        // Undo restores durable control.
        tab.undoRelaxation()
        assertEquals(ProtectionLevel.STANDARD, hook.levelFor(site))
    }

    @Test
    fun `snapshotAll is sorted by site key`() {
        val store = SiteControlStore()
        store.toggleProtectionLevel(SiteKey("z.example"))
        store.toggleProtectionLevel(SiteKey("a.example"))
        store.toggleProtectionLevel(SiteKey("m.example"))
        assertEquals(
            listOf("a.example", "m.example", "z.example"),
            store.snapshotAll().map { it.site.value },
        )
    }
}
