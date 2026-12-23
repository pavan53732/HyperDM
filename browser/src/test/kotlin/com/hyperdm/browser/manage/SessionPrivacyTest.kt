package com.hyperdm.browser.manage

import com.hyperdm.browser.session.IdGenerator
import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.session.TabRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionPrivacyTest {

    private fun registry(): TabRegistry = TabRegistry(IdGenerator.sequential("id"))

    @Test
    fun `private session opens private tabs that leave no persistent metadata`() {
        val reg = registry()
        val ctrl = PrivateSessionController(reg)
        val normal = reg.create()
        val priv = ctrl.openPrivateTab()

        assertTrue(priv.isPrivate)
        assertEquals(listOf(priv.tabId), ctrl.activePrivateTabs.map { it.tabId })
        assertTrue(ctrl.isActive)
        // Only ordinary tab metadata is ever durable.
        assertEquals(listOf(normal.tabId), reg.persistentMetadata().map { it.tabId })
    }

    @Test
    fun `closing the private session clears private tabs and keeps ordinary tabs`() {
        val reg = registry()
        val ctrl = PrivateSessionController(reg)
        ctrl.openPrivateTab()
        ctrl.openPrivateTab()
        reg.create()

        ctrl.closeAllPrivateTabs()

        assertFalse(ctrl.isActive)
        assertTrue(ctrl.activePrivateTabs.isEmpty())
        assertEquals(1, reg.size())
    }

    @Test
    fun `durable downloads from private tabs require an explicit one-time consent`() {
        val reg = registry()
        val gate = PrivateDownloadGate(reg)
        val normal = reg.create()
        val priv = reg.create(PrivacyMode.PRIVATE)

        // Ordinary and unknown tabs are always allowed.
        assertTrue(gate.durableDownloadAllowed(normal.tabId, null))
        assertTrue(gate.durableDownloadAllowed("unknown-tab", null))

        // Private tab without consent is refused.
        assertFalse(gate.durableDownloadAllowed(priv.tabId, null))

        // One explicit consent grants exactly one durable download.
        val consent = gate.requestExplicitConsent()
        assertTrue(gate.durableDownloadAllowed(priv.tabId, consent))
        assertFalse(gate.durableDownloadAllowed(priv.tabId, consent))
    }

    @Test
    fun `revoking all consents invalidates pending ones`() {
        val reg = registry()
        val gate = PrivateDownloadGate(reg)
        val priv = reg.create(PrivacyMode.PRIVATE)

        val consent = gate.requestExplicitConsent()
        gate.revokeAll()
        assertFalse(gate.durableDownloadAllowed(priv.tabId, consent))
    }

    @Test
    fun `a management pre-approval grants exactly one private download`() {
        val reg = registry()
        val gate = PrivateDownloadGate(reg)
        val priv = reg.create(PrivacyMode.PRIVATE)

        assertFalse(gate.durableDownloadAllowed(priv.tabId, null))
        assertTrue(gate.approveForTab(priv.tabId))
        assertTrue(gate.durableDownloadAllowed(priv.tabId, null))
        assertFalse(gate.durableDownloadAllowed(priv.tabId, null))

        // Ordinary tabs need no approval, and approving one is a no-op.
        val normal = reg.create()
        assertFalse(gate.approveForTab(normal.tabId))
        assertTrue(gate.durableDownloadAllowed(normal.tabId, null))
    }

    @Test
    fun `closing the private session revokes pre-approvals`() {
        val reg = registry()
        val gate = PrivateDownloadGate(reg)
        val priv = reg.create(PrivacyMode.PRIVATE)

        assertTrue(gate.approveForTab(priv.tabId))
        gate.revokePrivateTabs(listOf(priv.tabId))
        assertFalse(gate.durableDownloadAllowed(priv.tabId, null))
    }
}
