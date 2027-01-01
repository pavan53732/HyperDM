package com.hyperdm.storage.database

import com.hyperdm.browser.manage.HistoryEntry
import com.hyperdm.browser.manage.HistoryPersistence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Room-backed [HistoryPersistence].
 *
 * The recorder API is synchronous, so each call bridges to the DAO's suspend query with
 * [runBlocking] on [Dispatchers.IO], so the query never runs on the caller's (possibly Main)
 * thread. The calling thread still waits for the result, so callers should prefer a background
 * thread.
 */
class RoomHistoryRepository(private val dao: HistoryDao) : HistoryPersistence {

    override fun loadAll(): List<HistoryEntry> = runBlocking(Dispatchers.IO) { dao.getAll() }.map { it.toDomain() }

    override fun insert(entry: HistoryEntry) {
        runBlocking(Dispatchers.IO) { dao.insert(entry.toEntity()) }
    }

    override fun remove(id: String): Boolean = runBlocking(Dispatchers.IO) { dao.delete(id) } > 0

    override fun clear() {
        runBlocking(Dispatchers.IO) { dao.clear() }
    }

    // Suspend variants call the DAO directly: Room dispatches its own queries, so no
    // runBlocking bridge (and no blocked caller thread) is needed.

    override suspend fun loadAllSuspend(): List<HistoryEntry> = dao.getAll().map { it.toDomain() }

    override suspend fun insertSuspend(entry: HistoryEntry) = dao.insert(entry.toEntity())

    override suspend fun removeSuspend(id: String): Boolean = dao.delete(id) > 0

    override suspend fun clearSuspend() = dao.clear()

    private fun HistoryEntry.toEntity() = HistoryEntity(
        id = id,
        tabId = tabId,
        urlLabel = urlLabel,
        title = title,
        visitedAtEpochMs = visitedAtEpochMs,
        sourceUrl = sourceUrl,
    )

    private fun HistoryEntity.toDomain() = HistoryEntry(
        id = id,
        tabId = tabId,
        urlLabel = urlLabel,
        title = title,
        visitedAtEpochMs = visitedAtEpochMs,
        sourceUrl = sourceUrl,
    )
}
