package com.hyperdm.storage.database

import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.BookmarkPersistence
import kotlinx.coroutines.runBlocking

/**
 * Room-backed [BookmarkPersistence].
 *
 * The store API is synchronous, so each call bridges to the DAO's suspend query with
 * [runBlocking]. Callers must invoke this from a background thread: the query itself runs on
 * Room's executor, but the calling thread waits for it.
 */
class RoomBookmarkRepository(private val dao: BookmarkDao) : BookmarkPersistence {

    override fun loadAll(): List<Bookmark> = runBlocking { dao.getAll() }.map { it.toDomain() }

    override fun upsert(bookmark: Bookmark) {
        runBlocking { dao.upsert(bookmark.toEntity()) }
    }

    override fun remove(id: String): Boolean = runBlocking { dao.delete(id) } > 0

    override fun clear() {
        runBlocking { dao.clear() }
    }

    private fun Bookmark.toEntity() = BookmarkEntity(
        id = id,
        tabId = tabId,
        title = title,
        urlLabel = urlLabel,
        savedAtEpochMs = savedAtEpochMs,
        sourceUrl = sourceUrl,
    )

    private fun BookmarkEntity.toDomain() = Bookmark(
        id = id,
        tabId = tabId,
        title = title,
        urlLabel = urlLabel,
        savedAtEpochMs = savedAtEpochMs,
        sourceUrl = sourceUrl,
    )
}
