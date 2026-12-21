package com.hyperdm.browser.manage

import com.hyperdm.browser.protection.ProtectionLevel
import com.hyperdm.browser.protection.SiteKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Round-trip tests for [SiteControlStore] over a [SiteControlPersistence] fake. */
class SiteControlPersistenceTest {

    private class FakePersistence : SiteControlPersistence {
        val controls = LinkedHashMap<String, SiteControlState>()
        val exceptions = LinkedHashMap<String, SavedPopupException>()

        override fun loadControls(): List<SiteControlState> = controls.values.toList()

        override fun loadPopupExceptions(): List<SavedPopupException> = exceptions.values.toList()

        override fun upsertControl(state: SiteControlState) {
            controls[state.site.value] = state
        }

        override fun removeControl(siteKey: String): Boolean = controls.remove(siteKey) != null

        override fun upsertPopupException(exception: SavedPopupException) {
            exceptions[key(exception)] = exception
        }

        override fun removePopupException(sourceSite: String, destinationOrigin: String): Boolean =
            exceptions.remove("$sourceSite|$destinationOrigin") != null

        private fun key(exception: SavedPopupException): String =
            "${exception.sourceSite.value}|${exception.destinationOrigin}"
    }

    private val site = SiteKey("example.com")

    /** A store over [persistence] with its records loaded, as the app does at startup. */
    private fun store(persistence: FakePersistence): SiteControlStore =
        SiteControlStore(persistence).apply { load() }

    @Test
    fun `controls survive a new store over the same backing storage`() {
        val persistence = FakePersistence()
        val first = store(persistence)
        first.setProtectionLevel(site, ProtectionLevel.RELAXED)
        first.setNetworkFiltering(site, false)
        first.setOverlayNeutralization(site, false)

        val second = store(persistence)
        val restored = second.stateFor(site)
        assertEquals(ProtectionLevel.RELAXED, restored.protectionLevel)
        assertFalse(restored.networkFilteringEnabled)
        assertFalse(restored.overlayNeutralizationEnabled)
        assertTrue(restored.cosmeticRulesEnabled)
        assertEquals(listOf(site.value), second.snapshotAll().map { it.site.value })
    }

    @Test
    fun `popup exceptions survive and revoke removes them`() {
        val persistence = FakePersistence()
        val first = store(persistence)
        first.savePopupException(site, "https://login.example.com:443/oauth?next=1")

        val second = store(persistence)
        assertEquals(
            listOf(SavedPopupException(site, "https://login.example.com")),
            second.savedPopupExceptions(),
        )

        assertTrue(second.revokePopupException(site, "https://login.example.com"))
        assertTrue(store(persistence).savedPopupExceptions().isEmpty())
    }

    @Test
    fun `remove deletes the persisted record`() {
        val persistence = FakePersistence()
        val first = store(persistence)
        first.toggleProtectionLevel(site)

        assertTrue(first.remove(site))
        assertEquals(ProtectionLevel.STANDARD, store(persistence).stateFor(site).protectionLevel)
        assertTrue(persistence.controls.isEmpty())
    }

    @Test
    fun `a memory-only store does not touch any backing storage`() {
        val store = SiteControlStore()
        store.toggleProtectionLevel(site)

        assertEquals(ProtectionLevel.RELAXED, store.stateFor(site).protectionLevel)
    }
}
