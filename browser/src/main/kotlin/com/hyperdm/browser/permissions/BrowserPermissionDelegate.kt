package com.hyperdm.browser.permissions

import com.hyperdm.browser.manage.SiteControlStore
import com.hyperdm.browser.protection.SiteKey
import com.hyperdm.browser.security.SitePermissionDecision
import com.hyperdm.browser.security.SitePermissionDefaults
import org.mozilla.geckoview.GeckoSession.PermissionDelegate

/** Existing prompt lifecycle plus global and per-site camera/microphone/location choices. */
class BrowserPermissionDelegate(
    private val sites: SiteControlStore? = null,
    @Volatile private var defaults: SitePermissionDefaults = SitePermissionDefaults(),
) : ContentPermissionPolicy {
    fun configure(defaults: SitePermissionDefaults, stores: SiteControlStore? = sites) {
        this.defaults = defaults
        siteStore = stores
    }
    @Volatile private var siteStore: SiteControlStore? = sites

    override fun decide(permission: Int, uri: String?): PermissionDecision {
        val kind = PermissionKind.fromPermission(permission)
        if (kind.isAutoplay) return PermissionDecision.ALLOW
        val decision = when (kind) {
            PermissionKind.GEOLOCATION -> SitePermissionKind.LOCATION
            PermissionKind.CAMERA, PermissionKind.MICROPHONE, PermissionKind.SCREEN_CAPTURE,
            PermissionKind.AUDIO_CAPTURE, PermissionKind.MEDIA_CAPTURE -> captureKind(permission, kind)
            else -> null
        } ?: return PermissionDecision.DENY
        val site = uri?.let { SiteKey(com.hyperdm.browser.navigation.redirect.DefaultSiteKeyProvider.siteKey(it)) } ?: return PermissionDecision.DENY
        val configured = siteStore?.stateFor(site)?.permissionDefaults ?: defaults
        val policy = when (decision) {
            SitePermissionKind.CAMERA -> configured.camera
            SitePermissionKind.MICROPHONE -> configured.microphone
            SitePermissionKind.LOCATION -> configured.location
            SitePermissionKind.EXTERNAL_APPS -> configured.externalApps
        }
        return when (policy) {
            SitePermissionDecision.DENY -> PermissionDecision.DENY
            // ALLOW is just the user's saved intent. HyperDmPermissionDelegate still asks;
            // Android runtime consent is requested separately by the existing UI.
            SitePermissionDecision.ASK, SitePermissionDecision.ALLOW -> PermissionDecision.ALLOW
        }
    }

    private fun captureKind(id: Int, kind: PermissionKind) = when (kind) {
        PermissionKind.CAMERA -> SitePermissionKind.CAMERA
        PermissionKind.MICROPHONE, PermissionKind.AUDIO_CAPTURE -> SitePermissionKind.MICROPHONE
        PermissionKind.SCREEN_CAPTURE, PermissionKind.MEDIA_CAPTURE -> SitePermissionKind.CAMERA
        else -> if (id == PermissionDelegate.PERMISSION_GEOLOCATION) SitePermissionKind.LOCATION else null
    }
    private typealias SitePermissionKind = com.hyperdm.browser.security.SitePermissionKind
}
