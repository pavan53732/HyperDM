package com.hyperdm.media.regressions

import com.hyperdm.media.filter.FilterEditResult
import com.hyperdm.media.filter.FilterPreferenceStorage
import com.hyperdm.media.filter.FilterRebuildException
import com.hyperdm.media.filter.FilterRuleMatcher
import com.hyperdm.media.filter.FilterRuleParser
import com.hyperdm.media.filter.FilterRuleStatus
import com.hyperdm.media.filter.FilterSnapshotBuilder
import com.hyperdm.media.filter.FilterSubscription
import com.hyperdm.media.filter.FilterSubscriptionStore
import com.hyperdm.media.filter.MatchAction
import com.hyperdm.media.filter.RemoteFilterRuleSource
import com.hyperdm.media.filter.SingleQueuedFilterRebuilder
import com.hyperdm.media.filter.SubscriptionReceiver
import com.hyperdm.media.filter.SyntheticFilterRules
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Wave 15 regression coverage for a missing or corrupt compiled filter cache.
 *
 * Two real paths own the "compiled" rule state:
 *  - [RemoteFilterRuleSource] keeps the fetched list in a cache file and re-fetches it when the
 *    file is absent, stale, or unparsable;
 *  - [FilterSnapshotBuilder] / [SingleQueuedFilterRebuilder] rebuild the in-memory snapshot from
 *    the source lists and keep the last good rules when a source cannot be reached.
 *
 * In every case the failure mode must be a rebuild or a last-known-good fallback that still
 * blocks, never a silently empty ruleset that disables ad blocking.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class MissingFilterRebuildRegressionTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class MemoryFilterStorage(
        private val values: MutableMap<String, String> = mutableMapOf(),
    ) : FilterPreferenceStorage {
        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    }

    @Test
    fun `missing cache file is rebuilt from the configured source list`() {
        val cacheFile = File(temp.root, "compiled-rules.txt")
        assertFalse(cacheFile.exists())
        var fetches = 0
        val body = "||ads.example.test^\n||tracker.example.test^/pixel.js"
        val source = RemoteFilterRuleSource(
            url = "https://rules.invalid/list.txt",
            cacheFile = cacheFile,
            fetch = { fetches++; RemoteFilterRuleSource.FetchedRules(body, FilterRuleParser.parse(body)) },
        )

        val rules = source.load()

        assertEquals(1, fetches)
        assertEquals(listOf("ads.example.test", "tracker.example.test"), rules.map { it.hostPattern })
        assertTrue("rebuilt rules must be cached again", cacheFile.isFile)
        assertEquals(body, cacheFile.readText())
        assertEquals(FilterRuleStatus.REMOTE, source.status)
        val matcher = FilterRuleMatcher(rules)
        assertEquals(MatchAction.BLOCK, matcher.matchSubresource("https://ADS.EXAMPLE.TEST/banner")?.action)
        assertEquals(MatchAction.BLOCK, matcher.matchSubresource("https://tracker.example.test/pixel.js")?.action)
        assertNull(matcher.matchSubresource("https://cdn.media.test/media/clip.mp4"))
    }

    @Test
    fun `corrupt cache file with unparsable content is discarded and rebuilt from the source list`() {
        val cacheFile = File(temp.root, "compiled-rules.txt")
        cacheFile.writeText("garbage line\n((( [ ] {\n")
        assertEquals(0, FilterRuleParser.parse(cacheFile.readText()).size)
        var fetches = 0
        val body = "||ads.example.test^"
        val source = RemoteFilterRuleSource("https://rules.invalid/list.txt", cacheFile) {
            fetches++
            RemoteFilterRuleSource.FetchedRules(body, FilterRuleParser.parse(body))
        }

        val rules = source.load()

        assertEquals(1, fetches)
        assertEquals(listOf("ads.example.test"), rules.map { it.hostPattern })
        assertEquals("corrupt cache must be replaced by the fresh list", body, cacheFile.readText())
        assertEquals(FilterRuleStatus.REMOTE, source.status)
        assertEquals(
            MatchAction.BLOCK,
            FilterRuleMatcher(rules).matchSubresource("https://ads.example.test/x")?.action,
        )
    }

    @Test
    fun `corrupt cache file with an unreachable source still blocks through the bundled rules`() {
        val cacheFile = File(temp.root, "compiled-rules.txt")
        cacheFile.writeText("not a filter rule\n###\n")
        val source = RemoteFilterRuleSource("https://rules.invalid/list.txt", cacheFile) { null }

        val rules = source.load()

        assertEquals(FilterRuleStatus.FETCH_FAILED, source.status)
        assertEquals(SyntheticFilterRules.rules, rules)
        val matcher = FilterRuleMatcher(rules)
        assertEquals(MatchAction.BLOCK, matcher.matchSubresource("https://cdn.media.test/ads/fill.js")?.action)
        assertNull(matcher.matchSubresource("https://cdn.media.test/media/clip.mp4"))
    }

    @Test
    fun `stale cache file older than the max age is rebuilt from the source list`() {
        val cacheFile = File(temp.root, "compiled-rules.txt")
        cacheFile.writeText("||stale.example.test^")
        assertTrue(cacheFile.setLastModified(System.currentTimeMillis() - 10_000))
        var fetches = 0
        val body = "||fresh.example.test^"
        val source = RemoteFilterRuleSource(
            url = "https://rules.invalid/list.txt",
            cacheFile = cacheFile,
            maxCacheAgeMs = 1_000,
            fetch = { fetches++; RemoteFilterRuleSource.FetchedRules(body, FilterRuleParser.parse(body)) },
        )

        val rules = source.load()

        assertEquals(1, fetches)
        assertEquals(listOf("fresh.example.test"), rules.map { it.hostPattern })
        assertEquals(body, cacheFile.readText())
        val matcher = FilterRuleMatcher(rules)
        assertEquals(MatchAction.BLOCK, matcher.matchSubresource("https://fresh.example.test/x")?.action)
        assertNull(matcher.matchSubresource("https://stale.example.test/x"))
    }

    @Test
    fun `failed subscription refresh reuses the cached rule text instead of disabling blocking`() = runTest {
        val store = FilterSubscriptionStore(MemoryFilterStorage())
        val id = (store.addSubscription("Fixture list", "https://rules.invalid/list.txt") as FilterEditResult.Added).id
        store.cacheSubscription(id, "||ads.example.test^/ads.js")
        val receiver = object : SubscriptionReceiver {
            override suspend fun receive(source: FilterSubscription): String =
                throw FilterRebuildException("Subscription server returned 503")
        }
        val builder = FilterSnapshotBuilder(store, receiver)

        val snapshot = builder { }

        assertEquals(listOf("ads.example.test"), snapshot.rules.map { it.hostPattern })
        assertEquals(
            MatchAction.BLOCK,
            snapshot.matcher.matchSubresource("https://ads.example.test/ads.js")?.action,
        )
        assertEquals(1, store.cachedRuleCount.value)
    }

    @Test
    fun `clearing the cached filter text keeps the last good blocking snapshot when the source is unreachable`() = runTest {
        val store = FilterSubscriptionStore(MemoryFilterStorage())
        store.addSubscription("Fixture list", "https://rules.invalid/list.txt")
        var reachable = true
        val receiver = object : SubscriptionReceiver {
            override suspend fun receive(source: FilterSubscription): String {
                if (!reachable) throw FilterRebuildException("offline")
                return "||ads.example.test^/ads.js"
            }
        }
        val rebuilder = SingleQueuedFilterRebuilder(this) { report ->
            FilterSnapshotBuilder(store, receiver)(report)
        }

        rebuilder.requestRebuild()
        advanceUntilIdle()
        assertEquals(1, rebuilder.snapshot.value.rules.size)
        assertEquals(
            MatchAction.BLOCK,
            rebuilder.snapshot.value.matcher.matchSubresource("https://ads.example.test/ads.js")?.action,
        )
        assertNull(rebuilder.progress.value.error)

        // The compiled/cached filter file disappears and the source cannot be reached again.
        store.clearCache()
        reachable = false
        rebuilder.requestRebuild()
        advanceUntilIdle()

        assertEquals(1, rebuilder.snapshot.value.rules.size)
        assertEquals(
            MatchAction.BLOCK,
            rebuilder.snapshot.value.matcher.matchSubresource("https://ads.example.test/ads.js")?.action,
        )
        assertEquals("Subscription unavailable: Fixture list", rebuilder.progress.value.error)
        assertFalse(rebuilder.progress.value.running)
    }

    @Test
    fun `a failing rebuild never publishes an empty snapshot over the last good rules`() = runTest {
        val store = FilterSubscriptionStore(MemoryFilterStorage())
        val id = (store.addSubscription("Fixture list", "https://rules.invalid/list.txt") as FilterEditResult.Added).id
        store.saveManualRules("||manual.example.test^/banner.js")
        var fail = false
        val receiver = object : SubscriptionReceiver {
            override suspend fun receive(source: FilterSubscription): String {
                if (fail) throw FilterRebuildException("offline")
                return "||ads.example.test^/ads.js"
            }
        }
        val rebuilder = SingleQueuedFilterRebuilder(this) { report ->
            FilterSnapshotBuilder(store, receiver)(report)
        }

        rebuilder.requestRebuild()
        advanceUntilIdle()
        assertEquals(2, rebuilder.snapshot.value.rules.size)
        assertEquals("ads.example.test", store.cachedText(id)?.let { FilterRuleParser.parse(it).single().hostPattern })

        fail = true
        store.clearCache()
        rebuilder.requestRebuild()
        advanceUntilIdle()

        val retained = rebuilder.snapshot.value
        assertEquals(2, retained.rules.size)
        assertNotNull(rebuilder.progress.value.error)
        assertEquals(
            MatchAction.BLOCK,
            retained.matcher.matchSubresource("https://ads.example.test/ads.js")?.action,
        )
        assertEquals(
            MatchAction.BLOCK,
            retained.matcher.matchSubresource("https://manual.example.test/banner.js")?.action,
        )
    }
}
