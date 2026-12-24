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
        assertTrue(restored.manualRules.value.isEmpty())
    }
}

class MemoryFilterPreferenceStorage : FilterPreferenceStorage {
    private val map = mutableMapOf<String, String>()
    override fun read(key: String): String? = map[key]
    override fun write(key: String, value: String) { map[key] = value }
    override fun remove(key: String) { map.remove(key) }
}
