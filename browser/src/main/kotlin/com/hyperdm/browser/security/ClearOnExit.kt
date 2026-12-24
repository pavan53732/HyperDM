package com.hyperdm.browser.security

import kotlinx.coroutines.CancellationException
import org.mozilla.geckoview.StorageController

/** Storage flags are independent: selecting history never silently clears cookies or cache. */
fun BrowserPrivacyPreferences.clearOnExitFlags(): Long {
    var flags = 0L
    if (clearCookiesOnExit) flags = flags or StorageController.ClearFlags.COOKIES
    if (clearCacheOnExit) flags = flags or StorageController.ClearFlags.NETWORK_CACHE or
        StorageController.ClearFlags.IMAGE_CACHE
    if (clearSiteDataOnExit) {
        flags = flags or StorageController.ClearFlags.DOM_STORAGES or
            StorageController.ClearFlags.AUTH_SESSIONS or StorageController.ClearFlags.PERMISSIONS or
            StorageController.ClearFlags.SITE_SETTINGS or StorageController.ClearFlags.SITE_DATA
    }
    // History additionally clears persisted tab records in the app-owned TabManager.
    return flags
}

fun BrowserPrivacyPreferences.hasClearOnExitSelection(): Boolean =
    clearHistoryOnExit || clearCookiesOnExit || clearCacheOnExit || clearSiteDataOnExit

/** Failure leaves metadata and live tabs intact; success always closes all of them. */
class ClearOnExitCoordinator {
    suspend fun run(clearData: suspend () -> Unit, closeTabs: suspend () -> Unit): Result<Unit> = try {
        clearData()
        closeTabs()
        Result.success(Unit)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        Result.failure(failure)
    }
}
