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
}

class MemoryFilterPreferenceStorage : FilterPreferenceStorage {
    private val map = mutableMapOf<String, String>()
    override fun read(key: String): String? = map[key]
    override fun write(key: String, value: String) { map[key] = value }
    override fun remove(key: String) { map.remove(key) }
}
