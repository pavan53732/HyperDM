package com.hyperdm.storage.database

import com.hyperdm.browser.manage.HistoryEntry
import com.hyperdm.browser.manage.HistoryPersistence
import kotlinx.coroutines.runBlocking

/**
 * Room-backed [HistoryPersistence].
 *
 * The recorder API is synchronous, so each call bridges to the DAO's suspend query with
 * [runBlocking]. Callers must invoke this from a background thread: the query itself runs on
 * Room's executor, but the calling thread waits for it.
 */
class RoomHistoryRepository(private val dao: HistoryDao) : HistoryPersistence {

    override fun loadAll(): List<HistoryEntry> = runBlocking { dao.getAll() }.map { it.toDomain() }

    override fun insert(entry: HistoryEntry) {
        runBlocking { dao.insert(entry.toEntity()) }
    }

    override fun remove(id: String): Boolean = runBlocking { dao.delete(id) } > 0

    override fun clear() {
        runBlocking { dao.clear() }
    }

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
