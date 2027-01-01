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
}
