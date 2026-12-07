package com.hyperdm.browser.protection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectionRegistryTest {

    @Test
    fun `controller returns the same instance for a tab`() {
        val registry = ProtectionRegistry()
        val first = registry.controller("tab-1")
        assertEquals(first, registry.controller("tab-1"))
        assertEquals(1, registry.size())
        assertEquals(setOf("tab-1"), registry.tabIds())
    }

    @Test
    fun `two tabs on the same site have independent controllers and relaxation state`() {
        val registry = ProtectionRegistry()
        val site = SiteKey("example.com")

        val a = registry.controller("tab-a")
        val b = registry.controller("tab-b")
        a.relaxForSite(site)

        assertTrue(a.isRelaxedFor(site))
        assertFalse(b.isRelaxedFor(site))
        assertEquals(2, registry.size())
    }

    @Test
    fun `remove drops the tab's protection state and closes its controller`() {
        val registry = ProtectionRegistry()
        val c = registry.controller("tab-1")
        c.relaxForSite(SiteKey("example.com"))
        assertTrue(c.snapshot().relaxed)

        assertTrue(registry.remove("tab-1"))
        assertFalse(registry.remove("tab-1"))
        assertTrue(registry.tabIds().isEmpty())

        // A recreated controller starts clean.
        val fresh = registry.controller("tab-1")
        assertFalse(fresh.snapshot().relaxed)
    }

    @Test
    fun `private tabs hold the same in-memory state and are dropped on close`() {
        val registry = ProtectionRegistry()
        val site = SiteKey("private.example")

        // The registry does not distinguish tab privacy; protection state is memory-
        // only for every tab, including private ones (no persistence surface exists).
        val privateController = registry.controller("private-tab-1")
        privateController.relaxForSite(site)
        privateController.requestApproval(
            ApprovalRequest("https://dest.example/video", "dest.example", ApprovalDisposition.NEW_TAB),
        )
        assertTrue(privateController.isRelaxedFor(site))
        assertNotNull(privateController.snapshot().pendingApprovals.values.single())

        assertTrue(registry.remove("private-tab-1"))
        val fresh = registry.controller("private-tab-1")
        assertFalse(fresh.isRelaxedFor(site))
        assertTrue(fresh.snapshot().pendingApprovals.isEmpty())
    }

    @Test
    fun `clear drops every controller`() {
        val registry = ProtectionRegistry()
        registry.controller("tab-a")
        registry.controller("tab-b")
        assertEquals(2, registry.size())

        registry.clear()
        assertEquals(0, registry.size())
        assertNull(registry.tabIds().firstOrNull())
    }
}
