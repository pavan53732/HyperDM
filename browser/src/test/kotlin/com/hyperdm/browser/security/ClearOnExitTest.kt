package com.hyperdm.browser.security

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.geckoview.StorageController

class ClearOnExitTest {
    @Test fun `selected storage categories are preserved independently`() {
        val all = BrowserPrivacyPreferences(clearHistoryOnExit = true, clearCookiesOnExit = true,
            clearCacheOnExit = true, clearSiteDataOnExit = true)
        assertTrue(all.hasClearOnExitSelection())
        assertEquals(
            (StorageController.ClearFlags.COOKIES or StorageController.ClearFlags.ALL_CACHES or
                StorageController.ClearFlags.SITE_DATA),
            all.clearOnExitFlags() and (StorageController.ClearFlags.COOKIES or
                StorageController.ClearFlags.ALL_CACHES or StorageController.ClearFlags.SITE_DATA),
        )
        assertEquals(0L, BrowserPrivacyPreferences(clearHistoryOnExit = true).clearOnExitFlags())
        assertFalse(BrowserPrivacyPreferences().hasClearOnExitSelection())
    }

    @Test fun `failed clear retains tabs and surfaces failure`() = runBlocking {
        var closed = false
        val expected = IllegalStateException("storage unavailable")
        val result = ClearOnExitCoordinator().run({ throw expected }, { closed = true })
        assertEquals(expected, result.exceptionOrNull())
        assertFalse(closed)
    }

    @Test fun `successful clear closes metadata and live tabs exactly once after completion`() = runBlocking {
        val events = mutableListOf<String>()
        val result = ClearOnExitCoordinator().run(
            { events += "storage-finished" }, { events += "tabs-finished" },
        )
        assertTrue(result.isSuccess)
        assertEquals(listOf("storage-finished", "tabs-finished"), events)
    }
}
