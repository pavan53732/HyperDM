package com.hyperdm.storage.database

import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.BookmarkPersistence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Room-backed [BookmarkPersistence].
 *
 * The store API is synchronous, so each call bridges to the DAO's suspend query with
 * [runBlocking] on [Dispatchers.IO], so the query never runs on the caller's (possibly Main)
 * thread. The calling thread still waits for the result, so callers should prefer a background
 * thread.
 */
class RoomBookmarkRepository(private val dao: BookmarkDao) : BookmarkPersistence {

    override fun loadAll(): List<Bookmark> = runBlocking(Dispatchers.IO) { dao.getAll() }.map { it.toDomain() }

    override fun upsert(bookmark: Bookmark) {
        runBlocking(Dispatchers.IO) { dao.upsert(bookmark.toEntity()) }
    }

    override fun remove(id: String): Boolean = runBlocking(Dispatchers.IO) { dao.delete(id) } > 0

    override fun clear() {
        runBlocking(Dispatchers.IO) { dao.clear() }
    }

    // Suspend variants call the DAO directly: Room dispatches its own queries, so no
    // runBlocking bridge (and no blocked caller thread) is needed.

    override suspend fun loadAllSuspend(): List<Bookmark> = dao.getAll().map { it.toDomain() }

    override suspend fun upsertSuspend(bookmark: Bookmark) = dao.upsert(bookmark.toEntity())

    override suspend fun removeSuspend(id: String): Boolean = dao.delete(id) > 0

    override suspend fun clearSuspend() = dao.clear()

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
