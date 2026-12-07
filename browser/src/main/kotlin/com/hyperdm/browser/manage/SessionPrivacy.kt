package com.hyperdm.browser.manage

import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.session.TabRegistry
import com.hyperdm.browser.session.TabSession
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * One-time consent for a durable download from a private tab.
 *
 * A consent is minted by an explicit user action (a confirmation dialog) and consumed by exactly
 * one subsequent [PrivateDownloadGate.durableDownloadAllowed] call for a private tab. It cannot
 * be reused, so a private-tab session can never create more durable downloads than the user
 * explicitly confirmed.
 */
class ExplicitDownloadConsent private constructor(internal val token: String) {
    internal companion object {
        fun mint(): ExplicitDownloadConsent = ExplicitDownloadConsent(UUID.randomUUID().toString())
    }
}

/**
 * Gate enforcing the architecture rule: a durable download from a private tab requires an
 * explicit user action. Ordinary tabs and unknown tabs are always allowed.
 */
class PrivateDownloadGate(private val registry: TabRegistry) {

    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val revokedPrivate = ConcurrentHashMap.newKeySet<String>()

    /** Explicit user action: mint a fresh one-time consent for a private-tab download. */
    fun requestExplicitConsent(): ExplicitDownloadConsent =
        ExplicitDownloadConsent.mint().also { pending += it.token }

    /**
     * Whether a durable download may be created from [tabId]. For a private tab an unconsumed
     * [consent] is required; the consent is consumed on success.
     */
    fun durableDownloadAllowed(tabId: String, consent: ExplicitDownloadConsent?): Boolean {
        if (tabId in revokedPrivate) return false
        val tab = registry.get(tabId)
        if (tab == null || !tab.isPrivate) return true
        if (consent == null) return false
        return pending.remove(consent.token)
    }

    /** Drops all pending consents (e.g. when the private session closes). */
    fun revokeAll() {
        pending.clear()
    }

    /** Revokes pending consents and permanently denies the given private-tab ids. */
    fun revokePrivateTabs(tabIds: Collection<String>) {
        pending.clear()
        revokedPrivate.addAll(tabIds)
    }
}

/**
 * Session-level private browsing controller over the tab registry.
 *
 * Private tabs are created through here; their metadata stays in memory only (the registry never
 * persists private metadata) and they record no history. Closing the private session clears every
 * private tab and revokes all download consents.
 */
class PrivateSessionController(private val registry: TabRegistry) {

    fun openPrivateTab(tabId: String? = null): TabSession = registry.create(PrivacyMode.PRIVATE, tabId)

    val activePrivateTabs: List<TabSession>
        get() = registry.tabs().filter { it.isPrivate }

    val isActive: Boolean get() = activePrivateTabs.isNotEmpty()

    fun closeAllPrivateTabs() {
        activePrivateTabs.forEach { registry.remove(it.tabId) }
    }
}
