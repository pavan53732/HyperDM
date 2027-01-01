package com.hyperdm.storage.database

import com.hyperdm.browser.manage.CookiesPolicy
import com.hyperdm.browser.manage.JavascriptPolicy
import com.hyperdm.browser.manage.NotificationsPolicy
import com.hyperdm.browser.manage.SavedPopupException
import com.hyperdm.browser.manage.SiteControlPersistence
import com.hyperdm.browser.manage.SiteControlState
import com.hyperdm.browser.protection.ProtectionLevel
import com.hyperdm.browser.protection.SiteKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Room-backed [SiteControlPersistence].
 *
 * The store API is synchronous, so each call bridges to the DAO's suspend query with
 * [runBlocking] on [Dispatchers.IO], so the query never runs on the caller's (possibly Main)
 * thread. The calling thread still waits for the result, so callers should prefer a background
 * thread.
 */
class RoomSiteControlRepository(private val dao: SiteControlDao) : SiteControlPersistence {

    override fun loadControls(): List<SiteControlState> =
        runBlocking(Dispatchers.IO) { dao.getAllControls() }.map { it.toDomain() }

    override fun loadPopupExceptions(): List<SavedPopupException> =
        runBlocking(Dispatchers.IO) { dao.getAllPopupExceptions() }.map { it.toDomain() }

    override fun upsertControl(state: SiteControlState) {
        runBlocking(Dispatchers.IO) { dao.upsertControl(state.toEntity()) }
    }

    override fun removeControl(siteKey: String): Boolean =
        runBlocking(Dispatchers.IO) { dao.deleteControl(siteKey) } > 0

    override fun upsertPopupException(exception: SavedPopupException) {
        runBlocking(Dispatchers.IO) { dao.upsertPopupException(exception.toEntity()) }
    }

    override fun removePopupException(sourceSite: String, destinationOrigin: String): Boolean =
        runBlocking(Dispatchers.IO) { dao.deletePopupException(sourceSite, destinationOrigin) } > 0

    // The DAO is already suspend-based, so the non-blocking variants call it directly and
    // never park the caller's thread.

    override suspend fun loadControlsSuspend(): List<SiteControlState> =
        dao.getAllControls().map { it.toDomain() }

    override suspend fun loadPopupExceptionsSuspend(): List<SavedPopupException> =
        dao.getAllPopupExceptions().map { it.toDomain() }

    override suspend fun upsertControlSuspend(state: SiteControlState) {
        dao.upsertControl(state.toEntity())
    }

    override suspend fun removeControlSuspend(siteKey: String): Boolean =
        dao.deleteControl(siteKey) > 0

    override suspend fun upsertPopupExceptionSuspend(exception: SavedPopupException) {
        dao.upsertPopupException(exception.toEntity())
    }

    override suspend fun removePopupExceptionSuspend(
        sourceSite: String,
        destinationOrigin: String,
    ): Boolean = dao.deletePopupException(sourceSite, destinationOrigin) > 0

    private fun SiteControlState.toEntity() = SiteControlEntity(
        site = site.value,
        protectionLevel = protectionLevel.name,
        networkFilteringEnabled = networkFilteringEnabled,
        cosmeticRulesEnabled = cosmeticRulesEnabled,
        overlayNeutralizationEnabled = overlayNeutralizationEnabled,
        javascript = javascript.name,
        cookies = cookies.name,
        notifications = notifications.name,
        saveDataEnabled = saveDataEnabled,
        webRtcBlocked = webRtcBlocked,
        cameraPermission = permissionDefaults?.camera?.name,
        microphonePermission = permissionDefaults?.microphone?.name,
        locationPermission = permissionDefaults?.location?.name,
        externalAppPermission = permissionDefaults?.externalApps?.name,
    )

    private fun SiteControlEntity.toDomain() = SiteControlState(
        site = SiteKey(site),
        protectionLevel = enumOr(ProtectionLevel.STANDARD, protectionLevel),
        networkFilteringEnabled = networkFilteringEnabled,
        cosmeticRulesEnabled = cosmeticRulesEnabled,
        overlayNeutralizationEnabled = overlayNeutralizationEnabled,
        javascript = enumOr(JavascriptPolicy.ENABLED, javascript),
        cookies = enumOr(CookiesPolicy.ACCEPT_ALL, cookies),
        notifications = enumOr(NotificationsPolicy.BLOCK, notifications),
        saveDataEnabled = saveDataEnabled,
        webRtcBlocked = webRtcBlocked,
        permissionDefaults = if (listOf(cameraPermission, microphonePermission, locationPermission, externalAppPermission).all { it == null }) {
            null
        } else {
            com.hyperdm.browser.security.SitePermissionDefaults(
                camera = enumOr(com.hyperdm.browser.security.SitePermissionDecision.ASK, cameraPermission),
                microphone = enumOr(com.hyperdm.browser.security.SitePermissionDecision.ASK, microphonePermission),
                location = enumOr(com.hyperdm.browser.security.SitePermissionDecision.ASK, locationPermission),
                externalApps = enumOr(com.hyperdm.browser.security.SitePermissionDecision.ASK, externalAppPermission),
            )
        },
    )

    private fun SavedPopupException.toEntity() = PopupExceptionEntity(
        sourceSite = sourceSite.value,
        destinationOrigin = destinationOrigin,
    )

    private fun PopupExceptionEntity.toDomain() = SavedPopupException(
        sourceSite = SiteKey(sourceSite),
        destinationOrigin = destinationOrigin,
    )

    /** A stored enum name that no longer exists falls back to the current default. */
    private inline fun <reified T : Enum<T>> enumOr(default: T, name: String?): T =
        enumValues<T>().firstOrNull { it.name == name } ?: default
}
