package com.hyperdm.media

import com.hyperdm.core.media.MediaObservation

/**
 * Owns one [MediaCatalog] per tab, so observations from one tab can never clear or mix into
 * another tab's media list.
 *
 * Each tab's catalog tracks only that tab's current document: [MediaCatalog.reset] is scoped to
 * one tab. Catalogs are created on demand and kept in an LRU order bounded by [maxCatalogs];
 * creating a catalog for a new tab evicts the least recently used one. Call [clear] when a tab
 * closes (and [prune] to drop catalogs for tabs that no longer exist).
 *
 * All state is guarded by a single lock. [observe] releases that lock before suspending on the
 * target catalog's own mutex. Retrieving a catalog through [catalogFor] or [active] counts as a
 * use for LRU purposes.
 */
class MediaCatalogRegistry(private val maxCatalogs: Int = 32) {

    init {
        require(maxCatalogs > 0) { "maxCatalogs must be positive, was $maxCatalogs" }
    }

    private val lock = Any()
    @Volatile
    private var configuredSkip = MediaSnifferSkip()

    /**
     * Access-order map: iteration starts at the least recently used catalog and ends at the most
     * recently used one, which is exactly the eviction order.
     */
    private val catalogs = LinkedHashMap<String, MediaCatalog>(16, 0.75f, true)

    /**
     * Returns the catalog for [tabId], creating it on first use. The tab becomes the most
     * recently used one; when the bound is exceeded the oldest catalog is evicted.
     */
    fun catalogFor(tabId: String): MediaCatalog = synchronized(lock) {
        catalogs[tabId] ?: MediaCatalog(configuredSkip).also { catalog ->
            catalogs[tabId] = catalog
            evictOverBound()
        }
    }

    /**
     * Routes [observation] to its tab's catalog. Observations with a null or blank [tabId] are
     * ignored rather than attributed to some other tab.
     *
     * The registry lock is not held while the catalog processes the observation; it may suspend
     * on the catalog's mutex.
     */
    suspend fun observe(observation: MediaObservation) {
        val tabId = observation.tabId?.takeUnless { it.isBlank() } ?: return
        catalogFor(tabId).observe(observation)
    }

    /** Drops [tabId]'s catalog. Call when the tab closes; unknown ids are a no-op. */
    fun clear(tabId: String) {
        synchronized(lock) { catalogs.remove(tabId) }
    }

    /** Drops catalogs for every tab that is not in [activeTabIds]. */
    fun prune(activeTabIds: Set<String>) {
        synchronized(lock) {
            val iterator = catalogs.keys.iterator()
            while (iterator.hasNext()) {
                if (iterator.next() !in activeTabIds) iterator.remove()
            }
        }
    }

    /**
     * Returns [tabId]'s catalog if it exists, without creating one. Null when [tabId] is null or
     * has no catalog. A hit counts as a use for LRU purposes.
     */
    fun active(tabId: String?): MediaCatalog? = synchronized(lock) {
        if (tabId == null) null else catalogs[tabId]
    }

    fun configureSkip(skip: MediaSnifferSkip) {
        synchronized(lock) {
            configuredSkip = skip
            catalogs.values.forEach { it.updateSkip(skip) }
        }
    }

    /** Number of live catalogs, never more than [maxCatalogs]. */
    fun size(): Int = synchronized(lock) { catalogs.size }

    /** Evicts least recently used catalogs until the bound holds. Caller holds [lock]. */
    private fun evictOverBound() {
        while (catalogs.size > maxCatalogs) {
            catalogs.remove(catalogs.keys.first())
        }
    }
}
