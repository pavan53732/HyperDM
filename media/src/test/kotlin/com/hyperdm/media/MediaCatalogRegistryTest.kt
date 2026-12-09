package com.hyperdm.media

import com.hyperdm.core.media.MediaObservation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCatalogRegistryTest {

    private fun observation(
        tabId: String?,
        url: String = "https://media.example/video.mp4",
        documentId: String? = "doc-a",
        contentType: String? = "video/mp4",
    ) = MediaObservation(
        url = url,
        contentType = contentType,
        statusCode = 200,
        tabId = tabId,
        documentId = documentId,
        contentLength = null,
        contentDisposition = null,
        resourceType = "media",
    )

    @Test
    fun observationIsRoutedToItsTabsCatalog() = runTest {
        val registry = MediaCatalogRegistry()

        registry.observe(observation(tabId = "tab-a", url = "https://media.example/a.mp4"))

        assertEquals(1, registry.size())
        val candidate = registry.active("tab-a")!!.candidates.value.single()
        assertEquals("tab-a", candidate.tabId)
        assertEquals(1, registry.active("tab-a")!!.confirmedCount.value)
        assertNull(registry.active("tab-b"))
        assertNull(registry.active(null))
    }

    @Test
    fun catalogsAreIsolatedBetweenTabs() = runTest {
        val registry = MediaCatalogRegistry()
        val a = registry.catalogFor("tab-a")
        val b = registry.catalogFor("tab-b")
        a.observe(observation(tabId = "tab-a", documentId = "doc-a"))
        b.observe(
            observation(
                tabId = "tab-b",
                url = "https://media.example/b.mp4",
                documentId = "doc-b",
            )
        )

        a.reset("doc-a2")

        assertTrue(a.candidates.value.isEmpty())
        assertEquals(1, b.candidates.value.size)
        assertEquals("doc-b", b.candidates.value.single().documentId)
        assertEquals(1, b.confirmedCount.value)
    }

    @Test
    fun catalogForReturnsTheSameCatalogForATab() {
        val registry = MediaCatalogRegistry()

        assertSame(registry.catalogFor("tab-a"), registry.catalogFor("tab-a"))
        assertEquals(1, registry.size())
    }

    @Test
    fun leastRecentlyUsedCatalogIsEvictedAtTheBound() {
        val registry = MediaCatalogRegistry(maxCatalogs = 2)
        registry.catalogFor("tab-a")
        registry.catalogFor("tab-b")
        registry.catalogFor("tab-a") // tab-a is now the most recently used.
        registry.catalogFor("tab-c") // Evicts tab-b.

        assertEquals(2, registry.size())
        assertNull(registry.active("tab-b"))
        assertNotNull(registry.active("tab-a"))
        assertNotNull(registry.active("tab-c"))
    }

    @Test
    fun observingPromotesItsTabForEviction() = runTest {
        val registry = MediaCatalogRegistry(maxCatalogs = 2)
        registry.catalogFor("tab-a")
        registry.catalogFor("tab-b")

        registry.observe(observation(tabId = "tab-a"))
        registry.catalogFor("tab-c") // Evicts tab-b, not tab-a.

        assertEquals(2, registry.size())
        assertNull(registry.active("tab-b"))
        assertNotNull(registry.active("tab-a"))
    }

    @Test
    fun clearDropsOnlyThatTab() {
        val registry = MediaCatalogRegistry()
        registry.catalogFor("tab-a")
        registry.catalogFor("tab-b")

        registry.clear("tab-a")

        assertEquals(1, registry.size())
        assertNull(registry.active("tab-a"))
        assertNotNull(registry.active("tab-b"))

        registry.clear("tab-a") // Unknown ids are a no-op.
        assertEquals(1, registry.size())
    }

    @Test
    fun pruneDropsCatalogsForClosedTabs() {
        val registry = MediaCatalogRegistry()
        listOf("tab-a", "tab-b", "tab-c").forEach { registry.catalogFor(it) }

        registry.prune(setOf("tab-a", "tab-c"))

        assertEquals(2, registry.size())
        assertNull(registry.active("tab-b"))
        assertNotNull(registry.active("tab-a"))
        assertNotNull(registry.active("tab-c"))
    }

    @Test
    fun blankTabIdIsIgnored() = runTest {
        val registry = MediaCatalogRegistry()

        registry.observe(observation(tabId = null))
        registry.observe(observation(tabId = ""))
        registry.observe(observation(tabId = "   "))

        assertEquals(0, registry.size())
    }

    @Test
    fun manyTabsStayWithinTheBound() {
        val registry = MediaCatalogRegistry(maxCatalogs = 8)

        repeat(100) { registry.catalogFor("tab-$it") }

        assertEquals(8, registry.size())
        assertNull(registry.active("tab-0"))
        assertNotNull(registry.active("tab-99"))
    }

    @Test
    fun observingManyTabsStaysWithinTheBound() = runTest {
        val registry = MediaCatalogRegistry(maxCatalogs = 8)

        repeat(100) { i ->
            registry.observe(observation(tabId = "tab-$i", url = "https://media.example/$i.mp4"))
        }

        assertEquals(8, registry.size())
        assertEquals(1, registry.active("tab-99")!!.candidates.value.size)
    }

    @Test
    fun concurrentAccessNeverExceedsTheBound() = runBlocking {
        val registry = MediaCatalogRegistry(maxCatalogs = 8)

        withContext(Dispatchers.Default) {
            coroutineScope {
                repeat(400) { i ->
                    launch { registry.catalogFor("tab-${i % 20}") }
                }
            }
        }

        assertTrue(registry.size() in 1..8)
    }

    @Test(expected = IllegalArgumentException::class)
    fun boundMustBePositive() {
        MediaCatalogRegistry(maxCatalogs = 0)
    }
}
