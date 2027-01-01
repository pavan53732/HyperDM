package com.hyperdm.storage.tabs

import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.session.TabMetadata
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for the Wave 1 tab persistence adapters.
 *
 * A hand-written in-memory [TabPersistenceDao] stands in for Room, so no Robolectric or
 * instrumentation runner is required.
 */
class RoomTabMediaCacheTest {

    private class FakeTabPersistenceDao : TabPersistenceDao {

        private val tabs = LinkedHashMap<String, TabRecordEntity>()
        private val media = LinkedHashMap<String, TabMediaCacheEntity>()

        override suspend fun upsertTab(row: TabRecordEntity) {
            tabs[row.tabId] = row
        }

        override suspend fun deleteTab(tabId: String) {
            tabs.remove(tabId)
        }

        override suspend fun getAllTabsOrdered(): List<TabRecordEntity> =
            tabs.values.sortedWith(
                compareBy({ it.position }, { -it.lastAccessedAtEpochMs }),
            )

        override suspend fun clearAllTabs() {
            tabs.clear()
        }

        override suspend fun insertTabs(rows: List<TabRecordEntity>) {
            rows.forEach { tabs[it.tabId] = it }
        }

        override suspend fun replaceOrdinaryTabs(rows: List<TabRecordEntity>) {
            clearAllTabs()
            insertTabs(rows)
        }

        override suspend fun upsertMedia(row: TabMediaCacheEntity) {
            media[row.id] = row
        }

        override suspend fun upsertAllMedia(rows: List<TabMediaCacheEntity>) {
            rows.forEach { media[it.id] = it }
        }

        override suspend fun getMediaForTab(tabId: String): List<TabMediaCacheEntity> =
            media.values.filter { it.tabId == tabId }.sortedByDescending { it.capturedAtMs }

        override suspend fun countMediaForTab(tabId: String): Int =
            media.values.count { it.tabId == tabId }

        override fun observeMediaCountForTab(tabId: String): Flow<Int> = flow {
            emit(countMediaForTab(tabId))
        }

        override fun observeAllMediaCounts(): Flow<List<TabMediaCount>> = flow {
            emit(
                media.values
                    .groupingBy { it.tabId }
                    .eachCount()
                    .map { (tabId, count) -> TabMediaCount(tabId = tabId, count = count) },
            )
        }

        override suspend fun deleteMediaForTab(tabId: String) {
            media.entries.removeAll { it.value.tabId == tabId }
        }

        override suspend fun getTabIdsWithMedia(): List<String> =
            media.values.map { it.tabId }.distinct()
    }

    private fun ordinaryTab(index: Int): TabMetadata = TabMetadata(
        tabId = "tab-$index",
        documentId = "doc-$index",
        url = "https://example.com/page/$index?token=secret-$index",
        title = "Tab $index",
        privacyMode = PrivacyMode.NORMAL,
        lastActivityAtEpochMs = index.toLong(),
    )

    @Test
    fun upsertAndRetrieveAcross550Tabs() = runBlocking {
        val dao = FakeTabPersistenceDao()
        val store = RoomTabStore(dao)
        val tabs = (0 until 550).map { ordinaryTab(it) }

        store.saveOrdinaryTabs(tabs)

        val loaded = store.loadOrdinaryTabs()
        assertEquals(550, loaded.size)
        assertEquals(tabs.map { it.tabId }.toSet(), loaded.map { it.tabId }.toSet())
        assertEquals("tab-0", loaded.first().tabId)
        assertEquals("tab-549", loaded.last().tabId)
        assertTrue(loaded.all { it.privacyMode == PrivacyMode.NORMAL })
        assertEquals(
            "https://example.com/page/7?token=secret-7",
            loaded.first { it.tabId == "tab-7" }.url,
        )
    }

    @Test
    fun singleRowUpsertReplacesExistingRecord() = runBlocking {
        val dao = FakeTabPersistenceDao()
        val store = RoomTabStore(dao)

        store.upsertTab(ordinaryTab(1), position = 0)
        store.upsertTab(ordinaryTab(1).copy(title = "Renamed"), position = 0)

        val loaded = store.loadOrdinaryTabs()
        assertEquals(1, loaded.size)
        assertEquals("Renamed", loaded.single().title)
    }

    @Test
    fun countForTabCountsOnlyThatTab() = runBlocking {
        val dao = FakeTabPersistenceDao()
        val cache = RoomTabMediaCache(dao)

        cache.putAll(
            (0 until 5).map {
                CachedTabMedia(id = "m-a-$it", tabId = "tab-a", url = "https://cdn.example.com/a$it.mp4", title = "A$it")
            },
        )
        cache.putAll(
            (0 until 3).map {
                CachedTabMedia(id = "m-b-$it", tabId = "tab-b", url = "https://cdn.example.com/b$it.mp4", title = "B$it")
            },
        )

        assertEquals(5, cache.countForTab("tab-a"))
        assertEquals(3, cache.countForTab("tab-b"))
        assertEquals(0, cache.countForTab("tab-missing"))
        assertEquals(5, cache.observeCountForTab("tab-a").first())
        assertEquals(5, cache.getForTab("tab-a").size)
        assertEquals(listOf("tab-a", "tab-b"), dao.getTabIdsWithMedia())
    }

    @Test
    fun observeAllTabMediaCountsEmitsPerTabCounts() = runBlocking {
        val dao = FakeTabPersistenceDao()
        val cache = RoomTabMediaCache(dao)

        cache.putAll(
            (0 until 4).map {
                CachedTabMedia(id = "m-a-$it", tabId = "tab-a", url = "https://cdn.example.com/a$it.mp4", title = "A$it")
            },
        )
        cache.putAll(
            (0 until 2).map {
                CachedTabMedia(id = "m-b-$it", tabId = "tab-b", url = "https://cdn.example.com/b$it.mp4", title = "B$it")
            },
        )
        cache.put(
            CachedTabMedia(id = "m-c-0", tabId = "tab-c", url = "https://cdn.example.com/c0.mp4", title = "C0"),
        )

        assertEquals(
            mapOf("tab-a" to 4, "tab-b" to 2, "tab-c" to 1),
            cache.observeAllTabMediaCounts().first(),
        )

        cache.deleteForTab("tab-b")
        assertEquals(
            mapOf("tab-a" to 4, "tab-c" to 1),
            cache.observeAllTabMediaCounts().first(),
        )
    }

    @Test
    fun deleteForTabCleansOnlyTheClosedTab() = runBlocking {
        val dao = FakeTabPersistenceDao()
        val cache = RoomTabMediaCache(dao)
        val store = RoomTabStore(dao)

        store.saveOrdinaryTabs(listOf(ordinaryTab(1), ordinaryTab(2)))
        cache.putAll(
            (0 until 4).map {
                CachedTabMedia(id = "m-1-$it", tabId = "tab-1", url = "https://cdn.example.com/1-$it.mp4", title = "1-$it")
            },
        )
        cache.putAll(
            (0 until 2).map {
                CachedTabMedia(id = "m-2-$it", tabId = "tab-2", url = "https://cdn.example.com/2-$it.mp4", title = "2-$it")
            },
        )

        store.deleteTab("tab-1")
        cache.deleteForTab("tab-1")

        assertEquals(0, cache.countForTab("tab-1"))
        assertEquals(2, cache.countForTab("tab-2"))
        assertEquals(listOf("tab-2"), dao.getTabIdsWithMedia())
        assertEquals(listOf("tab-2"), store.loadOrdinaryTabs().map { it.tabId })
    }

    @Test
    fun roomTabStoreExcludesPrivateTabs() = runBlocking {
        val dao = FakeTabPersistenceDao()
        val store = RoomTabStore(dao)

        val privateTab = ordinaryTab(9).copy(privacyMode = PrivacyMode.PRIVATE)
        store.saveOrdinaryTabs(listOf(ordinaryTab(1), privateTab, ordinaryTab(2)))

        val loaded = store.loadOrdinaryTabs()
        assertEquals(listOf("tab-1", "tab-2"), loaded.map { it.tabId })
        assertTrue(loaded.none { it.isPrivate })

        store.upsertTab(privateTab, position = 5)
        assertEquals(2, store.loadOrdinaryTabs().size)
    }

    @Test
    fun importLegacyIfEmptyOnlyRunsOnce() = runBlocking {
        val dao = FakeTabPersistenceDao()
        val store = RoomTabStore(dao)
        val legacy = listOf(ordinaryTab(1), ordinaryTab(2).copy(privacyMode = PrivacyMode.PRIVATE))

        assertTrue(store.importLegacyIfEmpty(legacy))
        assertEquals(listOf("tab-1"), store.loadOrdinaryTabs().map { it.tabId })
        assertFalse(store.importLegacyIfEmpty(legacy))
        assertEquals(1, store.loadOrdinaryTabs().size)
    }

    @Test
    fun redactedToStringNeverContainsRawUrls() {
        val rawUrl = "https://example.com/watch?token=super-secret"
        val rawReferrer = "https://referrer.example.com/from?session=super-secret"

        val record = TabRecordEntity(
            tabId = "tab-1",
            documentId = "doc-1",
            url = rawUrl,
            title = "Title",
            position = 0,
            muted = false,
            lastAccessedAtEpochMs = 1L,
        )
        val mediaEntity = TabMediaCacheEntity(
            id = "m-1",
            tabId = "tab-1",
            url = rawUrl,
            title = "Media",
            mimeType = "video/mp4",
            qualityLabel = "1080p",
            referrer = rawReferrer,
            capturedAtMs = 1L,
        )
        val cached = CachedTabMedia(
            id = "m-1",
            tabId = "tab-1",
            url = rawUrl,
            title = "Media",
            referrer = rawReferrer,
            capturedAtMs = 1L,
        )

        listOf(record.toString(), mediaEntity.toString(), cached.toString()).forEach { rendered ->
            assertFalse(rendered.contains(rawUrl))
            assertFalse(rendered.contains(rawReferrer))
            assertFalse(rendered.contains("super-secret"))
            assertTrue(rendered.contains("[redacted]"))
        }
    }

    @Test
    fun enrichedMediaRoundTripsThroughCache() = runBlocking {
        val dao = FakeTabPersistenceDao()
        val cache = RoomTabMediaCache(dao)

        val item = CachedTabMedia(
            id = "m-hls",
            tabId = "tab-1",
            url = "https://cdn.example.com/master.m3u8?token=master-secret",
            title = "HLS stream",
            mimeType = "application/vnd.apple.mpegurl",
            qualityLabel = "auto",
            referrer = "https://example.com/watch?session=ref-secret",
            capturedAtMs = 42L,
            variants = listOf(
                CachedTabMediaVariant(
                    url = "https://cdn.example.com/1080/index.m3u8?token=variant-secret",
                    resolution = "1920x1080",
                    codecs = "avc1.640028,mp4a.40.2",
                    bandwidth = 5_000_000,
                    width = 1920,
                    height = 1080,
                ),
                CachedTabMediaVariant(url = "https://cdn.example.com/480/index.m3u8"),
            ),
            tracks = listOf(
                CachedTabMediaTrack(
                    url = "https://cdn.example.com/audio/en.m3u8?token=track-secret",
                    kind = "audio",
                    label = "English",
                    language = "en",
                ),
                CachedTabMediaTrack(url = "https://cdn.example.com/subs/en.vtt", kind = "subtitles"),
            ),
            durationMs = 1_800_000L,
            estimatedSizeBytes = 750_000_000L,
            segmentCount = 1_200,
        )

        cache.put(item)

        val loaded = cache.getForTab("tab-1").single()
        assertEquals(item, loaded)
        assertEquals(2, loaded.variants.size)
        assertEquals("1920x1080", loaded.variants.first().resolution)
        assertEquals("avc1.640028,mp4a.40.2", loaded.variants.first().codecs)
        assertEquals(5_000_000, loaded.variants.first().bandwidth)
        assertEquals(1920, loaded.variants.first().width)
        assertEquals(1080, loaded.variants.first().height)
        assertEquals(null, loaded.variants[1].resolution)
        assertEquals(2, loaded.tracks.size)
        assertEquals("audio", loaded.tracks.first().kind)
        assertEquals("English", loaded.tracks.first().label)
        assertEquals("en", loaded.tracks.first().language)
        assertEquals(null, loaded.tracks[1].label)
        assertEquals(1_800_000L, loaded.durationMs)
        assertEquals(750_000_000L, loaded.estimatedSizeBytes)
        assertEquals(1_200, loaded.segmentCount)
    }

    @Test
    fun enrichedToStringNeverLeaksVariantOrTrackUrls() {
        val variantUrl = "https://cdn.example.com/1080/index.m3u8?token=variant-secret"
        val trackUrl = "https://cdn.example.com/audio/en.m3u8?token=track-secret"
        val item = CachedTabMedia(
            id = "m-1",
            tabId = "tab-1",
            url = "https://cdn.example.com/master.m3u8?token=master-secret",
            title = "Stream",
            variants = listOf(CachedTabMediaVariant(url = variantUrl, resolution = "1920x1080")),
            tracks = listOf(CachedTabMediaTrack(url = trackUrl, kind = "audio", language = "en")),
            durationMs = 1_000L,
            estimatedSizeBytes = 2_000L,
            segmentCount = 3,
        )

        val rendered = item.toString()
        listOf(variantUrl, trackUrl, "variant-secret", "track-secret", "master-secret").forEach {
            assertFalse(rendered.contains(it))
        }
        assertTrue(rendered.contains("[redacted]"))
        assertFalse(item.variants.single().toString().contains(variantUrl))
        assertFalse(item.tracks.single().toString().contains(trackUrl))
        assertTrue(item.variants.single().toString().contains("[redacted]"))
        assertTrue(item.tracks.single().toString().contains("[redacted]"))
    }

    @Test
    fun malformedEnrichedJsonDecodesToEmptyLists() = runBlocking {
        val dao = FakeTabPersistenceDao()
        val cache = RoomTabMediaCache(dao)

        dao.upsertMedia(
            TabMediaCacheEntity(
                id = "m-bad",
                tabId = "tab-1",
                url = "https://cdn.example.com/master.m3u8",
                title = "Broken",
                mimeType = null,
                qualityLabel = null,
                referrer = null,
                capturedAtMs = 1L,
                variantsJson = "{not-json",
                tracksJson = "[{\"kind\":\"audio\"}]",
            ),
        )

        val loaded = cache.getForTab("tab-1").single()
        assertTrue(loaded.variants.isEmpty())
        assertTrue(loaded.tracks.isEmpty())
        assertEquals(null, loaded.durationMs)
        assertEquals(null, loaded.estimatedSizeBytes)
        assertEquals(null, loaded.segmentCount)
    }
}
