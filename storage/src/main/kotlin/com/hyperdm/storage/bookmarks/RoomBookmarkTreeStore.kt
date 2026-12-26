package com.hyperdm.storage.bookmarks

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.hyperdm.storage.database.wave8.BookmarkFolderEntity
import com.hyperdm.storage.database.wave8.BookmarkPlacementEntity
import com.hyperdm.storage.database.wave8.Wave8BookmarkDao
import com.hyperdm.storage.preferences.dataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.UUID

/** Persistence contract for the Wave 8 bookmark folder tree and UI preferences. */
interface BookmarkTreeStore {
    suspend fun loadFolders(): List<BookmarkFolder>
    suspend fun loadPlacements(): Map<String, String>
    suspend fun createFolder(parentId: String, name: String): BookmarkFolder
    suspend fun renameFolder(id: String, name: String): Boolean
    suspend fun deleteFolder(id: String, moveBookmarksTo: String = BookmarkTreeLogic.ROOT_FOLDER_ID)
    suspend fun moveFolder(id: String, newParentId: String): Boolean
    suspend fun place(bookmarkIds: List<String>, folderId: String)
    suspend fun removePlacements(bookmarkIds: List<String>)
    suspend fun loadPreferences(): BookmarkUiPreferences
    suspend fun savePreferences(prefs: BookmarkUiPreferences)
    suspend fun scrollOffset(folderId: String): Int
    suspend fun saveScrollOffset(folderId: String, offsetPx: Int)
    suspend fun clearAll()
}

/** Room + DataStore adapter. Every call is suspended and off the main thread at the call site. */
class RoomBookmarkTreeStore(
    private val context: Context,
    private val dao: Wave8BookmarkDao,
) : BookmarkTreeStore {

    override suspend fun loadFolders(): List<BookmarkFolder> = withContext(Dispatchers.IO) {
        dao.folders().map { BookmarkFolder(it.id, it.parentId, it.name, it.position) }
    }

    override suspend fun loadPlacements(): Map<String, String> = withContext(Dispatchers.IO) {
        dao.placements().associate { it.bookmarkId to it.folderId }
    }

    override suspend fun createFolder(parentId: String, name: String): BookmarkFolder =
        withContext(Dispatchers.IO) {
            val normalized = BookmarkTreeLogic.normalizeFolderName(name)
                ?: throw IllegalArgumentException("Invalid folder name")
            val folders = loadFolders()
            val safeParent = if (parentId != BookmarkTreeLogic.ROOT_FOLDER_ID &&
                folders.none { it.id == parentId }
            ) {
                BookmarkTreeLogic.ROOT_FOLDER_ID
            } else {
                parentId
            }
            val position = BookmarkTreeLogic.childFolders(folders, safeParent).size
            val folder = BookmarkFolder(UUID.randomUUID().toString(), safeParent, normalized, position)
            dao.upsertFolder(
                BookmarkFolderEntity(folder.id, folder.parentId, folder.name, folder.position),
            )
            folder
        }

    override suspend fun renameFolder(id: String, name: String): Boolean = withContext(Dispatchers.IO) {
        val normalized = BookmarkTreeLogic.normalizeFolderName(name) ?: return@withContext false
        val existing = dao.folders().firstOrNull { it.id == id } ?: return@withContext false
        dao.upsertFolder(existing.copy(name = normalized))
        true
    }

    override suspend fun deleteFolder(id: String, moveBookmarksTo: String): Unit =
        withContext(Dispatchers.IO) {
            if (id == BookmarkTreeLogic.ROOT_FOLDER_ID) return@withContext
            val folders = loadFolders()
            val subtree = BookmarkTreeLogic.descendantFolderIds(folders, id)
            val placements = loadPlacements()
            val affected = placements.filter { it.value in subtree }.map { it.key }
            if (affected.isNotEmpty()) {
                val position = placements.size
                dao.upsertPlacements(
                    affected.map { BookmarkPlacementEntity(it, moveBookmarksTo, position) },
                )
            }
            subtree.forEach { dao.deleteFolder(it) }
        }

    override suspend fun moveFolder(id: String, newParentId: String): Boolean =
        withContext(Dispatchers.IO) {
            val folders = loadFolders()
            if (!BookmarkTreeLogic.canMoveFolder(folders, id, newParentId)) return@withContext false
            val existing = dao.folders().firstOrNull { it.id == id } ?: return@withContext false
            dao.upsertFolder(existing.copy(parentId = newParentId))
            true
        }

    override suspend fun place(bookmarkIds: List<String>, folderId: String): Unit =
        withContext(Dispatchers.IO) {
            if (bookmarkIds.isEmpty()) return@withContext
            val existing = dao.placements()
            val count = existing.count { it.folderId == folderId }
            dao.upsertPlacements(
                bookmarkIds.mapIndexed { index, id ->
                    BookmarkPlacementEntity(id, folderId, count + index)
                },
            )
        }

    override suspend fun removePlacements(bookmarkIds: List<String>): Unit =
        withContext(Dispatchers.IO) {
            if (bookmarkIds.isNotEmpty()) dao.deletePlacements(bookmarkIds)
        }

    override suspend fun loadPreferences(): BookmarkUiPreferences {
        val prefs = context.dataStore.data.first()
        val sortName = prefs[SORT_KEY] ?: BookmarkSortMode.NEWEST_FIRST.name
        val sort = runCatching { BookmarkSortMode.valueOf(sortName) }
            .getOrDefault(BookmarkSortMode.NEWEST_FIRST)
        val width = (prefs[ITEM_WIDTH_KEY] ?: 48).coerceIn(
            BookmarkTreeLogic.MIN_ITEM_WIDTH_DP,
            BookmarkTreeLogic.MAX_ITEM_WIDTH_DP,
        )
        return BookmarkUiPreferences(
            sort = sort,
            foldersFirst = prefs[FOLDERS_FIRST_KEY] ?: true,
            itemWidthDp = width,
            defaultFolderId = prefs[DEFAULT_FOLDER_KEY] ?: BookmarkTreeLogic.ROOT_FOLDER_ID,
            desktopModeInDrawer = prefs[DESKTOP_DRAWER_KEY] ?: false,
        )
    }

    override suspend fun savePreferences(prefs: BookmarkUiPreferences) {
        context.dataStore.edit { store ->
            store[SORT_KEY] = prefs.sort.name
            store[FOLDERS_FIRST_KEY] = prefs.foldersFirst
            store[ITEM_WIDTH_KEY] = prefs.itemWidthDp.coerceIn(
                BookmarkTreeLogic.MIN_ITEM_WIDTH_DP,
                BookmarkTreeLogic.MAX_ITEM_WIDTH_DP,
            )
            store[DEFAULT_FOLDER_KEY] = prefs.defaultFolderId
            store[DESKTOP_DRAWER_KEY] = prefs.desktopModeInDrawer
        }
    }

    override suspend fun scrollOffset(folderId: String): Int =
        context.dataStore.data.first()[scrollKey(folderId)] ?: 0

    override suspend fun saveScrollOffset(folderId: String, offsetPx: Int) {
        context.dataStore.edit { store -> store[scrollKey(folderId)] = offsetPx.coerceAtLeast(0) }
    }

    override suspend fun clearAll(): Unit = withContext(Dispatchers.IO) {
        dao.clearPlacements()
        dao.clearFolders()
        context.dataStore.edit { store ->
            store.remove(SORT_KEY)
            store.remove(FOLDERS_FIRST_KEY)
            store.remove(ITEM_WIDTH_KEY)
            store.remove(DEFAULT_FOLDER_KEY)
            store.remove(DESKTOP_DRAWER_KEY)
            store.asMap().keys.filter { it.name.startsWith(SCROLL_PREFIX) }.forEach { store.remove(it) }
        }
    }

    private fun scrollKey(folderId: String) = intPreferencesKey("$SCROLL_PREFIX${folderId.hashCode()}")

    private companion object {
        const val SCROLL_PREFIX = "wave8_bm_scroll_"
        val SORT_KEY = stringPreferencesKey("wave8_bm_sort")
        val FOLDERS_FIRST_KEY = booleanPreferencesKey("wave8_bm_folders_first")
        val ITEM_WIDTH_KEY = intPreferencesKey("wave8_bm_item_width")
        val DEFAULT_FOLDER_KEY = stringPreferencesKey("wave8_bm_default_folder")
        val DESKTOP_DRAWER_KEY = booleanPreferencesKey("wave8_bm_desktop_drawer")
    }
}

private suspend fun Wave8BookmarkDao.upsertPlacements(items: List<BookmarkPlacementEntity>) {
    items.forEach { upsertPlacement(it) }
}
