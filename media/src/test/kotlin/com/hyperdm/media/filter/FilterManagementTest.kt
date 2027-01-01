package com.hyperdm.media.filter

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterManagementTest {
    @Test fun `allow wins and block reports the exact rule and source`() {
        val block = FilterRuleParser.parseLine("||ads.example^")!!.copy(sourceName = "Subscription")
        val allow = FilterRuleParser.parseLine("@@||ads.example^")!!
        val match = FilterRuleMatcher(listOf(block, allow)).matchSubresource("https://ads.example/file")
        assertEquals(MatchAction.ALLOW, match?.action)
        assertEquals(block.source, FilterRuleMatcher(listOf(block)).matchSubresource("https://ads.example/file")?.rule?.source)
        assertEquals("Subscription", FilterRuleMatcher(listOf(block)).matchSubresource("https://ads.example/file")?.sourceName)
    }

    @Test fun `cosmetic scope and export round trip with no executable css`() {
        val rule = CosmeticRuleParser.parse("example.com,~private.example.com##.advert,#player").single()
        assertTrue(rule.appliesTo("www.example.com"))
        assertFalse(rule.appliesTo("private.example.com"))
        assertTrue(CosmeticRuleParser.parse("example.com##img[src=javascript:alert(1)]").isEmpty())
        assertTrue(CosmeticRuleParser.parse(CosmeticRuleCodec.export(listOf(rule))) == listOf(rule))
        val script = CosmeticRuleParser.script(listOf(rule))
        assertTrue(script.contains("display:none !important"))
        assertFalse(script.contains("example.com"))
    }

    @Test fun `one rebuild freezes enabled sources and processes one coalesced queued request`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val calls = mutableListOf<List<String>>()
        val enabled = mutableListOf("one")
        val rebuilder = SingleQueuedFilterRebuilder(this) { report ->
            calls += enabled.toSet().toList()
            report(RebuildProgress(1, 1, 0))
            gate.await()
            FilterSnapshot(listOf(FilterRuleParser.parseLine("||ads.example^")!!))
        }
            rebuilder.requestRebuild()
        advanceUntilIdle()
        enabled += "two"
            rebuilder.requestRebuild()
            rebuilder.requestRebuild()
        advanceUntilIdle()
        assertEquals(RebuildProgress(1, 1, 0, running = true), rebuilder.progress.value)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, calls.size)
        assertEquals(listOf("one"), calls[0])
        assertEquals(listOf("one", "two"), calls[1])
        assertFalse(rebuilder.progress.value.running)
        assertEquals(1, rebuilder.snapshot.value.rules.size)
    }

    @Test fun `failed rebuild retains the last good snapshot and exposes truthful status`() = runTest {
        var fail = false
        val rebuilder = SingleQueuedFilterRebuilder(this) { _: (RebuildProgress) -> Unit ->
            if (fail) throw FilterRebuildException("subscription unavailable")
            FilterSnapshot(listOf(FilterRuleParser.parseLine("||ads.example^")!!))
        }
        rebuilder.requestRebuild()
        advanceUntilIdle()
        fail = true
        rebuilder.requestRebuild()
        advanceUntilIdle()
        assertEquals(1, rebuilder.snapshot.value.rules.size)
        assertEquals("subscription unavailable", rebuilder.progress.value.error)
        assertFalse(rebuilder.progress.value.running)
    }

    @Test fun `hosts entries promote to document rules when useHostsToBlockWebsite is enabled`() = runTest {
        val store = FilterSubscriptionStore(MemoryFilterPreferenceStorage())
        val added = store.addSubscription("Hosts", "https://filters.example/hosts.txt") as FilterEditResult.Added
        store.saveSettings(FilterSettings(useHostsToBlockWebsite = true, downloadParts = 6))
        var receivedParts = 0
        val receiver = object : SubscriptionReceiver {
            override suspend fun receive(source: FilterSubscription): String = ""
            override suspend fun receive(source: FilterSubscription, parts: Int): String {
                receivedParts = parts
                return "0.0.0.0 ads.example.test tracker.example.test"
            }
        }
        val builder = FilterSnapshotBuilder(store, receiver)
        val snapshot = builder {}
        assertEquals(6, receivedParts)
        assertTrue(snapshot.rules.any { it.hostPattern == "ads.example.test" && it.category == FilterRuleCategory.DOCUMENT })
        assertTrue(snapshot.rules.any { it.hostPattern == "tracker.example.test" && it.category == FilterRuleCategory.SUBRESOURCE })
        assertEquals(2, store.sourceStatuses.value[added.id]?.ruleCount)

        store.saveSettings(FilterSettings(useHostsToBlockWebsite = false, downloadParts = 6))
        val subresourceOnly = builder {}
        assertFalse(subresourceOnly.rules.any { it.category == FilterRuleCategory.DOCUMENT })
    }
}
