package com.hyperdm.storage.tabs

import kotlinx.coroutines.flow.Flow

/**
 * A media item captured for a tab.
 *
 * [url] and [referrer] are redacted in [toString] so they can never leak into logs.
 */
data class CachedTabMedia(
    val id: String,
    val tabId: String,
    val url: String,
    val title: String,
    val mimeType: String? = null,
    val qualityLabel: String? = null,
    val referrer: String? = null,
    val capturedAtMs: Long = System.currentTimeMillis(),
) {
    override fun toString(): String =
        "CachedTabMedia(id=$id, tabId=$tabId, url=${redactForLog(url)}, title=$title, " +
            "mimeType=$mimeType, qualityLabel=$qualityLabel, " +
            "referrer=${redactForLog(referrer)}, capturedAtMs=$capturedAtMs)"
}

/**
 * Room-backed per-tab media cache (Wave 1).
 *
 * Keeps the media a tab surfaced so it can be restored after a restart, and exposes a
 * per-tab count for badge rendering.
 */
class RoomTabMediaCache(
    private val dao: TabPersistenceDao,
) {

    suspend fun put(item: CachedTabMedia) {
        dao.upsertMedia(item.toEntity())
    }

    suspend fun putAll(items: List<CachedTabMedia>) {
        if (items.isEmpty()) return
        dao.upsertAllMedia(items.map { it.toEntity() })
    }

    suspend fun getForTab(tabId: String): List<CachedTabMedia> =
        dao.getMediaForTab(tabId).map { it.toCached() }

    suspend fun countForTab(tabId: String): Int = dao.countMediaForTab(tabId)

    fun observeCountForTab(tabId: String): Flow<Int> = dao.observeMediaCountForTab(tabId)

    suspend fun deleteForTab(tabId: String) {
        dao.deleteMediaForTab(tabId)
    }

    private fun CachedTabMedia.toEntity(): TabMediaCacheEntity =
        TabMediaCacheEntity(
            id = id,
            tabId = tabId,
            url = url,
            title = title,
            mimeType = mimeType,
            qualityLabel = qualityLabel,
            referrer = referrer,
            capturedAtMs = capturedAtMs,
        )

    private fun TabMediaCacheEntity.toCached(): CachedTabMedia =
        CachedTabMedia(
            id = id,
            tabId = tabId,
            url = url,
            title = title,
            mimeType = mimeType,
            qualityLabel = qualityLabel,
            referrer = referrer,
            capturedAtMs = capturedAtMs,
        )
}
