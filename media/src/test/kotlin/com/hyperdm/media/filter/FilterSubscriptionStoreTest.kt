package com.hyperdm.media.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterSubscriptionStoreTest {
    @Test fun `sources toggles manual loadurl rules and defaults persist without logging`() {
        val storage = MemoryFilterPreferenceStorage()
        val store = FilterSubscriptionStore(storage)
        store.setSourceEnabled("builtin", false)
        store.addSubscription("List", "https://filters.example/list.txt")
        store.saveManualRules("loadurl:local\n||ads.example^\n")
        store.saveCosmeticRules("example.com##.ad")
        val restored = FilterSubscriptionStore(storage)
        assertEquals(2, restored.sources.value.size)
        assertTrue(restored.sources.value.none { it.id == "builtin" && it.enabled })
        assertEquals("loadurl:local\n||ads.example^\n", restored.manualRules.value)
        assertEquals("example.com##.ad", restored.cosmeticRules.value)
        val invalid = restored.addSubscription("Bad", "javascript:alert(1)")
        assertTrue(invalid is FilterEditResult.Invalid)
        restored.clearCache()
        assertTrue(restored.cachedRuleCount.value == 0)
        restored.resetDefaults()
        assertEquals(1, restored.sources.value.size)
        assertEquals("builtin", restored.sources.value.single().id)
        assertTrue(restored.manualRules.value.isEmpty())
    }

    @Test fun `non http or https subscription URIs are rejected`() {
        val store = FilterSubscriptionStore(MemoryFilterPreferenceStorage())
        for (uri in listOf("javascript:alert(1)", "file:///etc/hosts", "content://evil", "ftp://example.invalid/list.txt")) {
            assertTrue(store.addSubscription("Bad", uri) is FilterEditResult.Invalid)
        }
        assertTrue(store.sources.value.size == 1)
    }

    @Test fun `clearCache preserves manual rules`() {
        val storage = MemoryFilterPreferenceStorage()
        val store = FilterSubscriptionStore(storage)
        store.saveManualRules("||ads.example^\n")
        store.cacheSubscription("builtin", "||tracker.example^\n")
        store.clearCache()
        assertEquals("||ads.example^\n", store.manualRules.value)
        assertEquals(null, store.cachedText("builtin"))
    }

    @Test fun `filter settings persist clamp and compute auto update due`() {
        val storage = MemoryFilterPreferenceStorage()
        val store = FilterSubscriptionStore(storage)
        store.saveSettings(
            FilterSettings(
                useHostsToBlockWebsite = false,
                autoUpdateEnabled = true,
                autoUpdateIntervalDays = 999,
                downloadParts = 32,
                lastAutoUpdateEpochMs = 1_000_000L,
            ),
        )
        val restored = FilterSubscriptionStore(storage)
        assertEquals(false, restored.settings.value.useHostsToBlockWebsite)
        assertEquals(true, restored.settings.value.autoUpdateEnabled)
        assertEquals(365, restored.settings.value.autoUpdateIntervalDays)
        assertEquals(16, restored.settings.value.downloadParts)
        assertTrue(!restored.isAutoUpdateDue(1_000_000L + 86_400_000L))
        assertTrue(restored.isAutoUpdateDue(1_000_000L + 365L * 86_400_000L))
        restored.resetDefaults()
        assertEquals(FilterSettings(), restored.settings.value)
    }

    @Test fun `setSourceEnabled only updates matching subscription id`() {
        val store = FilterSubscriptionStore(MemoryFilterPreferenceStorage())
        val added = store.addSubscription("Hosts", "https://filters.example/hosts.txt") as FilterEditResult.Added
        store.setSourceEnabled(added.id, false)
        assertTrue(store.sources.value.first { it.id == "builtin" }.enabled)
        assertTrue(!store.sources.value.first { it.id == added.id }.enabled)
    }
}

class MemoryFilterPreferenceStorage : FilterPreferenceStorage {
    private val map = mutableMapOf<String, String>()
    override fun read(key: String): String? = map[key]
    override fun write(key: String, value: String) { map[key] = value }
    override fun remove(key: String) { map.remove(key) }
}
