package com.hyperdm.storage.savedpages

import com.hyperdm.core.network.UrlRedaction
import com.hyperdm.storage.database.wave8.SavedPageDao
import com.hyperdm.storage.database.wave8.SavedPageEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/** UI-facing saved-page record. [locationUri] is used only to open/share/delete the file. */
data class SavedPage(
    val id: String,
    val title: String,
    val fileName: String,
    val locationUri: String,
    val urlLabel: String,
    val mimeType: String,
    val savedAtEpochMs: Long,
    val sizeBytes: Long,
    val readerMode: Boolean,
    val sourceUrl: String = "",
)

interface SavedPageStore {
    suspend fun all(): List<SavedPage>
    suspend fun save(page: SavedPage): SavedPage
    suspend fun delete(ids: List<String>)
    suspend fun clear()
}

/** Room-backed [SavedPageStore]. */
class RoomSavedPageStore(private val dao: SavedPageDao) : SavedPageStore {

    override suspend fun all(): List<SavedPage> = withContext(Dispatchers.IO) {
        dao.all().map { it.toDomain() }
    }

    override suspend fun save(page: SavedPage): SavedPage = withContext(Dispatchers.IO) {
        val extension = if (page.mimeType.equals("application/pdf", ignoreCase = true)) {
            SavedPageFilenamePolicy.PDF_EXTENSION
        } else {
            SavedPageFilenamePolicy.HTML_EXTENSION
        }
        val taken = dao.all().filter { it.id != page.id }.map { it.fileName }
        val safeName = SavedPageFilenamePolicy.filename(page.title, extension, taken)
        val normalized = page.copy(
            urlLabel = page.urlLabel.ifBlank { UrlRedaction.hostLabel(page.sourceUrl) },
            fileName = safeName,
        )
        dao.upsert(normalized.toEntity())
        normalized
    }

    override suspend fun delete(ids: List<String>): Unit = withContext(Dispatchers.IO) {
        if (ids.isNotEmpty()) dao.delete(ids)
    }

    override suspend fun clear(): Unit = withContext(Dispatchers.IO) { dao.clear() }

    private fun SavedPageEntity.toDomain() = SavedPage(
        id = id,
        title = title,
        fileName = fileName,
        locationUri = locationUri,
        urlLabel = urlLabel,
        mimeType = mimeType,
        savedAtEpochMs = savedAtEpochMs,
        sizeBytes = sizeBytes,
        readerMode = readerMode,
        sourceUrl = sourceUrl,
    )

    private fun SavedPage.toEntity() = SavedPageEntity(
        id = id.ifBlank { UUID.randomUUID().toString() },
        title = title,
        fileName = fileName,
        locationUri = locationUri,
        sourceUrl = sourceUrl,
        urlLabel = urlLabel,
        mimeType = mimeType,
        savedAtEpochMs = savedAtEpochMs,
        sizeBytes = sizeBytes,
        readerMode = readerMode,
    )
}
