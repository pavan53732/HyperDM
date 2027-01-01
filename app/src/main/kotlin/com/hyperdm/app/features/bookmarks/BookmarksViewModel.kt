package com.hyperdm.app.features.bookmarks

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.BookmarkPersistence
import com.hyperdm.browser.manage.BookmarkStore
import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.tabs.TabManager
import com.hyperdm.core.network.UrlRedaction
import com.hyperdm.storage.bookmarks.BookmarkFolder
import com.hyperdm.storage.bookmarks.BookmarkHtmlCodec
import com.hyperdm.storage.bookmarks.BookmarkRowItem
import com.hyperdm.storage.bookmarks.BookmarkSortMode
import com.hyperdm.storage.bookmarks.BookmarkTreeLogic
import com.hyperdm.storage.bookmarks.BookmarkUiPreferences
import com.hyperdm.storage.bookmarks.RoomBookmarkTreeStore
import com.hyperdm.storage.database.HyperDatabase
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

enum class BookmarkExportFormat { HTML, TAB_DELIMITED }

/** One-time UI notice mapped to string resources in [BookmarksScreen]. */
data class BookmarkNotice(
    val kind: Kind,
    val count: Int = 0,
    val skipped: Int = 0,
) {
    enum class Kind {
        IMPORT_RESULT,
        BOOKMARK_ALL_DONE,
        INVALID_URL,
        INVALID_FOLDER,
        EXPORT_DONE,
        EXPORT_FAILED,
        IMPORT_FAILED,
        FOLDER_INVALID_MOVE,
    }
}

data class BookmarksUiState(
    val bookmarks: List<Bookmark> = emptyList(),
    val folders: List<BookmarkFolder> = emptyList(),
    val placements: Map<String, String> = emptyMap(),
    val prefs: BookmarkUiPreferences = BookmarkUiPreferences(),
    val currentFolderId: String = BookmarkTreeLogic.ROOT_FOLDER_ID,
    val selectedIds: Set<String> = emptySet(),
    val loading: Boolean = true,
    val notice: BookmarkNotice? = null,
)

@HiltViewModel
class BookmarksViewModel @Inject constructor(
    private val persistence: BookmarkPersistence,
    private val bookmarkStore: BookmarkStore,
    private val tabManager: TabManager,
    db: HyperDatabase,
    @ApplicationContext context: Context,
) : ViewModel() {

    private val treeStore = RoomBookmarkTreeStore(context, db.wave8BookmarkDao())
    private val _ui = MutableStateFlow(BookmarksUiState())
    val ui: StateFlow<BookmarksUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) { reloadInternal() }
    }

    suspend fun reload() = withContext(Dispatchers.IO) { reloadInternal() }

    private suspend fun reloadInternal() {
        val bookmarks = runCatching { persistence.loadAllSuspend() }.getOrDefault(emptyList())
        val folders = runCatching { treeStore.loadFolders() }.getOrDefault(emptyList())
        val placements = runCatching { treeStore.loadPlacements() }.getOrDefault(emptyMap())
        val prefs = runCatching { treeStore.loadPreferences() }.getOrDefault(BookmarkUiPreferences())
        val currentFolder = _ui.value.currentFolderId.let { current ->
            if (current != BookmarkTreeLogic.ROOT_FOLDER_ID && folders.none { it.id == current }) {
                BookmarkTreeLogic.ROOT_FOLDER_ID
            } else {
                current
            }
        }
        val liveIds = bookmarks.map { it.id }.toSet()
        _ui.value = _ui.value.copy(
            bookmarks = bookmarks,
            folders = folders,
            placements = placements,
            prefs = prefs,
            currentFolderId = currentFolder,
            selectedIds = _ui.value.selectedIds intersect liveIds,
            loading = false,
        )
    }

    fun consumeNotice() {
        _ui.value = _ui.value.copy(notice = null)
    }

    private fun postNotice(kind: BookmarkNotice.Kind, count: Int = 0, skipped: Int = 0) {
        _ui.value = _ui.value.copy(notice = BookmarkNotice(kind, count, skipped))
    }

    /** Breadcrumb from root to the current folder (empty list for root). */
    fun breadcrumb(): List<BookmarkFolder> {
        val state = _ui.value
        val byId = state.folders.associateBy { it.id }
        val chain = ArrayList<BookmarkFolder>()
        var current: String? = state.currentFolderId
        val seen = mutableSetOf<String>()
        while (current != null && current != BookmarkTreeLogic.ROOT_FOLDER_ID && seen.add(current)) {
            val folder = byId[current] ?: break
            chain.add(folder)
            current = folder.parentId
        }
        return chain.asReversed()
    }

    /** Rows visible for the current folder (or global search results when query is non-blank). */
    fun visibleRows(query: String): List<BookmarkRowItem> {
        val state = _ui.value
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            return BookmarkTreeLogic.visibleRows(
                folders = state.folders,
                folderId = state.currentFolderId,
                placements = state.placements,
                bookmarks = state.bookmarks,
                prefs = state.prefs,
            )
        }
        val folderHits = state.folders
            .filter { it.name.lowercase().contains(q) }
            .sortedWith(compareBy<BookmarkFolder> { it.position }.thenBy { it.name.lowercase() })
            .map { folder ->
                val subtree = BookmarkTreeLogic.descendantFolderIds(state.folders, folder.id)
                BookmarkRowItem.Folder(folder, state.placements.values.count { it in subtree })
            }
        val bookmarkHits = state.bookmarks.filter {
            it.title.lowercase().contains(q) || it.urlLabel.lowercase().contains(q)
        }.map { bm ->
            BookmarkRowItem.Bookmark(bm, state.placements[bm.id] ?: BookmarkTreeLogic.ROOT_FOLDER_ID)
        }
        val sortedHits = BookmarkTreeLogic.sortBookmarks(
            bookmarkHits.map { it.bookmark },
            state.prefs.sort,
        ).associateBy { it.id }
        val orderedBookmarks = bookmarkHits
            .map { sortedHits[it.bookmark.id] ?: it.bookmark }
            .distinctBy { it.id }
            .map { bm -> BookmarkRowItem.Bookmark(bm, state.placements[bm.id] ?: BookmarkTreeLogic.ROOT_FOLDER_ID) }
        return if (state.prefs.foldersFirst) folderHits + orderedBookmarks else orderedBookmarks + folderHits
    }

    /** Folder options flattened depth-first for dropdown pickers: (folderId, labelIndentLevel, name). */
    fun folderOptions(): List<Triple<String, Int, String>> {
        val folders = _ui.value.folders
        val out = ArrayList<Triple<String, Int, String>>()
        out.add(Triple(BookmarkTreeLogic.ROOT_FOLDER_ID, 0, ""))
        val visited = mutableSetOf(BookmarkTreeLogic.ROOT_FOLDER_ID)
        fun walk(parentId: String, depth: Int) {
            for (child in BookmarkTreeLogic.childFolders(folders, parentId)) {
                if (!visited.add(child.id)) continue
                out.add(Triple(child.id, depth + 1, child.name))
                walk(child.id, depth + 1)
            }
        }
        walk(BookmarkTreeLogic.ROOT_FOLDER_ID, 0)
        return out
    }

    fun openFolder(folderId: String) {
        _ui.value = _ui.value.copy(currentFolderId = folderId, selectedIds = emptySet())
    }

    fun navigateUp(): Boolean {
        val current = _ui.value.currentFolderId
        if (current == BookmarkTreeLogic.ROOT_FOLDER_ID) return false
        val parent = _ui.value.folders.firstOrNull { it.id == current }?.parentId
            ?: BookmarkTreeLogic.ROOT_FOLDER_ID
        _ui.value = _ui.value.copy(currentFolderId = parent, selectedIds = emptySet())
        return true
    }

    fun navigateToBreadcrumb(indexFromRoot: Int) {
        if (indexFromRoot < 0) {
            openFolder(BookmarkTreeLogic.ROOT_FOLDER_ID)
        } else {
            val trail = breadcrumb()
            trail.getOrNull(indexFromRoot)?.let { openFolder(it.id) }
        }
    }

    fun toggleSelected(id: String) {
        val next = _ui.value.selectedIds.toMutableSet()
        if (!next.add(id)) next.remove(id)
        _ui.value = _ui.value.copy(selectedIds = next)
    }

    fun selectAllVisible(query: String) {
        val ids = visibleRows(query).mapNotNull { row ->
            (row as? BookmarkRowItem.Bookmark)?.bookmark?.id
        }.toSet()
        _ui.value = _ui.value.copy(selectedIds = ids)
    }

    fun deselectAll() {
        if (_ui.value.selectedIds.isNotEmpty()) {
            _ui.value = _ui.value.copy(selectedIds = emptySet())
        }
    }

    fun moveSelectedTo(folderId: String) {
        val ids = _ui.value.selectedIds.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            treeStore.place(ids, folderId)
            withContext(Dispatchers.Main) { _ui.value = _ui.value.copy(selectedIds = emptySet()) }
            reloadInternal()
        }
    }

    fun deleteSelected() {
        val ids = _ui.value.selectedIds.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            ids.forEach { id -> runCatching { persistence.remove(id) } }
            treeStore.removePlacements(ids)
            withContext(Dispatchers.Main) { _ui.value = _ui.value.copy(selectedIds = emptySet()) }
            reloadInternal()
        }
    }

    fun removeBookmark(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { persistence.remove(id) }
            treeStore.removePlacements(listOf(id))
            reloadInternal()
        }
    }

    fun createFolder(parentId: String, rawName: String) {
        val clean = BookmarkTreeLogic.normalizeFolderName(rawName)
        if (clean == null) {
            postNotice(BookmarkNotice.Kind.INVALID_FOLDER)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { treeStore.createFolder(parentId, clean) }
            reloadInternal()
        }
    }

    fun renameFolder(id: String, rawName: String) {
        val clean = BookmarkTreeLogic.normalizeFolderName(rawName)
        if (clean == null) {
            postNotice(BookmarkNotice.Kind.INVALID_FOLDER)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { treeStore.renameFolder(id, clean) }
            reloadInternal()
        }
    }

    fun deleteFolder(folder: BookmarkFolder, deleteBookmarksToo: Boolean) {
        if (folder.id == BookmarkTreeLogic.ROOT_FOLDER_ID) return
        viewModelScope.launch(Dispatchers.IO) {
            val state = _ui.value
            val subtree = BookmarkTreeLogic.descendantFolderIds(state.folders, folder.id)
            if (deleteBookmarksToo) {
                val affected = state.placements.filter { it.value in subtree }.keys.toList()
                affected.forEach { id -> runCatching { persistence.remove(id) } }
                treeStore.removePlacements(affected)
            }
            val targetParent = if (deleteBookmarksToo) {
                BookmarkTreeLogic.ROOT_FOLDER_ID
            } else {
                folder.parentId ?: BookmarkTreeLogic.ROOT_FOLDER_ID
            }
            treeStore.deleteFolder(folder.id, targetParent)
            if (_ui.value.currentFolderId in subtree) {
                _ui.value = _ui.value.copy(currentFolderId = BookmarkTreeLogic.ROOT_FOLDER_ID)
            }
            reloadInternal()
        }
    }

    fun moveFolder(folderId: String, newParentId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = treeStore.moveFolder(folderId, newParentId)
            if (!ok) {
                withContext(Dispatchers.Main) { postNotice(BookmarkNotice.Kind.FOLDER_INVALID_MOVE) }
            }
            reloadInternal()
        }
    }

    fun saveBookmark(existingId: String?, rawUrl: String, rawTitle: String, folderId: String) {
        val normalized = BookmarkTreeLogic.normalizePageUrl(rawUrl)
        if (normalized == null) {
            postNotice(BookmarkNotice.Kind.INVALID_URL)
            return
        }
        val title = BookmarkTreeLogic.sanitizeTitle(rawTitle)
        viewModelScope.launch(Dispatchers.IO) {
            if (existingId == null) {
                val created = runCatching { bookmarkStore.add(null, normalized, title) }.getOrNull()
                    ?: Bookmark(
                        id = UUID.randomUUID().toString(),
                        tabId = null,
                        title = title.ifBlank { BookmarkTreeLogic.redactedLabel(normalized) },
                        urlLabel = BookmarkTreeLogic.redactedLabel(normalized),
                        savedAtEpochMs = System.currentTimeMillis(),
                        sourceUrl = normalized,
                    ).also { runCatching { persistence.upsert(it) } }
                treeStore.place(listOf(created.id), folderId)
            } else {
                val current = _ui.value.bookmarks.firstOrNull { it.id == existingId }
                val urlLabel = UrlRedaction.hostLabel(normalized)
                val base = current ?: Bookmark(
                    id = existingId,
                    tabId = null,
                    title = "",
                    urlLabel = urlLabel,
                    savedAtEpochMs = System.currentTimeMillis(),
                    sourceUrl = normalized,
                )
                runCatching {
                    persistence.upsert(
                        base.copy(
                            title = title.ifBlank { base.title },
                            sourceUrl = normalized,
                            urlLabel = urlLabel,
                        ),
                    )
                }
                treeStore.place(listOf(existingId), folderId)
            }
            reloadInternal()
        }
    }

    /** Bookmark all ordinary open tabs into a fresh subfolder of [currentFolderId] (2.17.5). */
    fun bookmarkAllTabs(folderName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val tabs = tabManager.entries.value.filter {
                it.privacyMode == PrivacyMode.NORMAL
            }
            val seenUrls = LinkedHashSet<String>()
            val tabByUrl = LinkedHashMap<String, Triple<String, String, String>>() // url -> (tabId, title, url)
            for (tab in tabs) {
                val normalized = BookmarkTreeLogic.normalizePageUrl(tab.url) ?: continue
                if (seenUrls.add(normalized)) {
                    tabByUrl[normalized] = Triple(tab.tabId, BookmarkTreeLogic.sanitizeTitle(tab.title), normalized)
                }
            }
            if (tabByUrl.isEmpty()) {
                withContext(Dispatchers.Main) { postNotice(BookmarkNotice.Kind.BOOKMARK_ALL_DONE, 0) }
                return@launch
            }
            val parent = _ui.value.currentFolderId
            val folder = treeStore.createFolder(parent, folderName)
            val createdIds = ArrayList<String>()
            for ((tabId, title, url) in tabByUrl.values) {
                val bm = runCatching { bookmarkStore.add(tabId, url, title) }.getOrNull()
                if (bm != null) createdIds.add(bm.id)
            }
            treeStore.place(createdIds, folder.id)
            withContext(Dispatchers.Main) {
                postNotice(BookmarkNotice.Kind.BOOKMARK_ALL_DONE, createdIds.size)
            }
            reloadInternal()
        }
    }

    /** Open all bookmark URLs in current folder, excluding or including subfolders (2.17.6). */
    fun urlsInCurrentFolder(includeSubfolders: Boolean): List<String> {
        val state = _ui.value
        return BookmarkTreeLogic.bookmarksInTree(
            folders = state.folders,
            folderId = state.currentFolderId,
            placements = state.placements,
            bookmarks = state.bookmarks,
            includeSubfolders = includeSubfolders,
        ).map { it.sourceUrl }.distinct()
    }

    fun setSort(mode: BookmarkSortMode) = updatePrefs { it.copy(sort = mode) }
    fun setFoldersFirst(enabled: Boolean) = updatePrefs { it.copy(foldersFirst = enabled) }
    fun setItemWidthDp(widthDp: Int) = updatePrefs { it.copy(itemWidthDp = widthDp) }
    fun setDesktopModeInDrawer(enabled: Boolean) = updatePrefs { it.copy(desktopModeInDrawer = enabled) }
    fun setDefaultFolder(folderId: String) = updatePrefs { it.copy(defaultFolderId = folderId) }

    private fun updatePrefs(transform: (BookmarkUiPreferences) -> BookmarkUiPreferences) {
        val updated = transform(_ui.value.prefs)
        _ui.value = _ui.value.copy(prefs = updated)
        viewModelScope.launch(Dispatchers.IO) { treeStore.savePreferences(updated) }
    }

    suspend fun buildExport(format: BookmarkExportFormat): String = withContext(Dispatchers.IO) {
        val bookmarks = persistence.loadAllSuspend()
        val folders = treeStore.loadFolders()
        val placements = treeStore.loadPlacements()
        when (format) {
            BookmarkExportFormat.HTML -> BookmarkHtmlCodec.exportHtml(bookmarks, folders, placements)
            BookmarkExportFormat.TAB_DELIMITED ->
                BookmarkHtmlCodec.exportTabDelimited(bookmarks, folders, placements)
        }
    }

    /** Imports HTML or tab-delimited bookmarks, merging into matching existing folder names. */
    suspend fun importContent(text: String): Unit = withContext(Dispatchers.IO) {
        val parsed = BookmarkHtmlCodec.parseAny(text)
        val workingFolders = treeStore.loadFolders().toMutableList()
        var imported = 0

        suspend fun resolveFolderId(path: List<String>): String {
            var parent = BookmarkTreeLogic.ROOT_FOLDER_ID
            for (segment in path) {
                val clean = BookmarkTreeLogic.normalizeFolderName(segment) ?: continue
                val existing = workingFolders.firstOrNull {
                    (it.parentId ?: BookmarkTreeLogic.ROOT_FOLDER_ID) == parent && it.name == clean
                }
                val folder = existing ?: runCatching { treeStore.createFolder(parent, clean) }.getOrNull()
                if (folder != null) {
                    parent = folder.id
                    if (existing == null) workingFolders.add(folder)
                }
            }
            return parent
        }

        val knownByUrl = persistence.loadAllSuspend().associateBy { it.sourceUrl }.toMutableMap()
        for (item in parsed.items) {
            val folderId = resolveFolderId(item.folderPath)
            val existing = knownByUrl[item.url]
            if (existing != null) {
                treeStore.place(listOf(existing.id), folderId)
            } else {
                val created = runCatching { bookmarkStore.add(null, item.url, item.title) }.getOrNull()
                    ?: Bookmark(
                        id = UUID.randomUUID().toString(),
                        tabId = null,
                        title = item.title,
                        urlLabel = BookmarkTreeLogic.redactedLabel(item.url),
                        savedAtEpochMs = System.currentTimeMillis(),
                        sourceUrl = item.url,
                    ).also { runCatching { persistence.upsert(it) } }
                treeStore.place(listOf(created.id), folderId)
                knownByUrl[item.url] = created
            }
            imported++
        }
        reloadInternal()
        withContext(Dispatchers.Main) {
            postNotice(BookmarkNotice.Kind.IMPORT_RESULT, imported, parsed.skippedCount)
        }
    }

    suspend fun reportImportFailure() = withContext(Dispatchers.Main) {
        postNotice(BookmarkNotice.Kind.IMPORT_FAILED)
    }

    suspend fun reportExportResult(success: Boolean) = withContext(Dispatchers.Main) {
        postNotice(if (success) BookmarkNotice.Kind.EXPORT_DONE else BookmarkNotice.Kind.EXPORT_FAILED)
    }

    suspend fun scrollOffset(folderId: String): Int = withContext(Dispatchers.IO) {
        runCatching { treeStore.scrollOffset(folderId) }.getOrDefault(0)
    }

    fun saveScrollOffset(folderId: String, offsetPx: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { treeStore.saveScrollOffset(folderId, offsetPx) }
        }
    }
}
