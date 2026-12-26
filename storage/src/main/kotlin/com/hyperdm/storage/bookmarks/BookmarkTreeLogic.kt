package com.hyperdm.storage.bookmarks

import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.core.network.UrlRedaction
import java.net.URI
import java.util.Locale

/** A bookmark folder in the tree. [parentId] is null for the top-level Bookmarks root. */
data class BookmarkFolder(
    val id: String,
    val parentId: String?,
    val name: String,
    val position: Int,
)

enum class BookmarkSortMode {
    MANUAL,
    TITLE_ASC,
    TITLE_DESC,
    NEWEST_FIRST,
    OLDEST_FIRST,
}

/** UI preferences persisted with the folder tree. */
data class BookmarkUiPreferences(
    val sort: BookmarkSortMode = BookmarkSortMode.NEWEST_FIRST,
    val foldersFirst: Boolean = true,
    val itemWidthDp: Int = 48,
    val defaultFolderId: String = BookmarkTreeLogic.ROOT_FOLDER_ID,
    val desktopModeInDrawer: Boolean = false,
)

/** One rendered row in the Bookmarks screen. */
sealed interface BookmarkRowItem {
    data class Folder(val folder: BookmarkFolder, val count: Int) : BookmarkRowItem
    data class Bookmark(
        val bookmark: com.hyperdm.browser.manage.Bookmark,
        val folderId: String,
    ) : BookmarkRowItem
}

/**
 * Pure JVM bookmark-tree logic: folder hierarchy, sort, folders-first, multi-move, open-all
 * traversal, and folder-name validation. All UI strings and URLs stay untouched here; the
 * redacted host label is only used for display via [Bookmark.urlLabel].
 */
object BookmarkTreeLogic {

    const val ROOT_FOLDER_ID = "root"
    const val MAX_FOLDER_NAME_LENGTH = 80
    const val MIN_ITEM_WIDTH_DP = 32
    const val MAX_ITEM_WIDTH_DP = 96

    /** Folder names may contain punctuation and unicode but no path separators or controls. */
    fun normalizeFolderName(raw: String): String? {
        val cleaned = raw.trim()
            .filterNot { it == '/' || it == '\\' || it == '\t' || it == '\n' || it == '\r' || Character.isISOControl(it) }
            .take(MAX_FOLDER_NAME_LENGTH)
            .trim()
        return cleaned.ifEmpty { null }
    }

    /** Returns true when [folderId] is [ancestorId] or a descendant of it. */
    fun isWithin(folders: List<BookmarkFolder>, folderId: String, ancestorId: String): Boolean {
        if (folderId == ancestorId) return true
        val byId = folders.associateBy { it.id }
        var current = byId[folderId]?.parentId
        val seen = mutableSetOf<String>()
        while (current != null && seen.add(current)) {
            if (current == ancestorId) return true
            current = byId[current]?.parentId
        }
        return false
    }

    /** All folder ids in the subtree rooted at [folderId], including itself. */
    fun descendantFolderIds(folders: List<BookmarkFolder>, folderId: String): Set<String> {
        val result = mutableSetOf(folderId)
        var changed = true
        while (changed) {
            changed = false
            folders.forEach { folder ->
                val parent = folder.parentId ?: ROOT_FOLDER_ID
                if (parent in result && result.add(folder.id)) changed = true
            }
        }
        return result
    }

    /** Direct child folders of [folderId], sorted by position then name. */
    fun childFolders(folders: List<BookmarkFolder>, folderId: String): List<BookmarkFolder> =
        folders.filter { (it.parentId ?: ROOT_FOLDER_ID) == folderId }
            .sortedWith(compareBy<BookmarkFolder> { it.position }.thenBy { it.name.lowercase() })

    /** Bookmarks in [folderId] and its subfolders, using the real folder tree for traversal. */
    fun bookmarksInTree(
        folders: List<BookmarkFolder>,
        folderId: String,
        placements: Map<String, String>,
        bookmarks: List<Bookmark>,
        includeSubfolders: Boolean,
    ): List<Bookmark> {
        val allowed = if (includeSubfolders) {
            descendantFolderIds(folders, folderId)
        } else {
            setOf(folderId)
        }
        val byId = bookmarks.associateBy { it.id }
        val order = placements.keys.toList()
        return order.mapNotNull { id ->
            val place = placements[id] ?: return@mapNotNull null
            if (place in allowed) byId[id] else null
        }
    }

    /** Builds the visible rows for one folder, respecting sort and folders-first. */
    fun visibleRows(
        folders: List<BookmarkFolder>,
        folderId: String,
        placements: Map<String, String>,
        bookmarks: List<Bookmark>,
        prefs: BookmarkUiPreferences,
    ): List<BookmarkRowItem> {
        val children = childFolders(folders, folderId).map { folder ->
            val subtree = descendantFolderIds(folders, folder.id)
            val count = placements.values.count { it in subtree }
            BookmarkRowItem.Folder(folder, count)
        }
        val items = bookmarksInTree(
            folders = folders,
            folderId = folderId,
            placements = placements,
            bookmarks = bookmarks,
            includeSubfolders = false,
        ).let { list -> sortBookmarks(list, prefs.sort) }.map { bookmark ->
            BookmarkRowItem.Bookmark(bookmark, placements[bookmark.id] ?: folderId)
        }
        return if (prefs.foldersFirst) children + items else items + children
    }

    fun sortBookmarks(bookmarks: List<Bookmark>, mode: BookmarkSortMode): List<Bookmark> =
        when (mode) {
            BookmarkSortMode.MANUAL -> bookmarks
            BookmarkSortMode.TITLE_ASC -> bookmarks.sortedWith(
                compareBy<Bookmark, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
                    .thenByDescending { it.savedAtEpochMs },
            )
            BookmarkSortMode.TITLE_DESC -> bookmarks.sortedWith(
                compareByDescending<Bookmark, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
                    .thenByDescending { it.savedAtEpochMs },
            )
            BookmarkSortMode.NEWEST_FIRST -> bookmarks.sortedWith(
                compareByDescending<Bookmark> { it.savedAtEpochMs }.thenByDescending { it.id },
            )
            BookmarkSortMode.OLDEST_FIRST -> bookmarks.sortedWith(
                compareBy<Bookmark> { it.savedAtEpochMs }.thenBy { it.id },
            )
        }

    /** Filters on sanitized titles and redacted host labels; never matches raw source URLs. */
    fun filterRows(
        rows: List<BookmarkRowItem>,
        query: String,
        folders: List<BookmarkFolder>,
    ): List<BookmarkRowItem> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return rows
        return rows.filter { row ->
            when (row) {
                is BookmarkRowItem.Folder -> row.folder.name.lowercase(Locale.ROOT).contains(q) ||
                    descendantFolderIds(folders, row.folder.id).any { folderId ->
                        folders.any { it.id == folderId && it.name.lowercase(Locale.ROOT).contains(q) }
                    }
                is BookmarkRowItem.Bookmark -> row.bookmark.title.lowercase(Locale.ROOT).contains(q) ||
                    row.bookmark.urlLabel.lowercase(Locale.ROOT).contains(q)
            }
        }
    }

    /**
     * Validates a normalized HTTP(S) page URL for import/edit. Drops userinfo and fragments so
     * credentials and signed fragments never enter the bookmark store.
     */
    fun normalizePageUrl(raw: String): String? {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() } ?: return null
        val defaultPort = if (scheme == "https") 443 else 80
        val portPart = when {
            uri.port == -1 || uri.port == defaultPort -> ""
            else -> ":${uri.port}"
        }
        return "$scheme://$host$portPart${uri.rawPath.orEmpty()}${uri.rawQuery?.let { "?$it" }.orEmpty()}"
    }

    fun sanitizeTitle(raw: String): String = raw.trim()
        .filterNot { it == '\n' || it == '\r' || it == '\t' || Character.isISOControl(it) }
        .take(200)

    fun redactedLabel(url: String): String = UrlRedaction.hostLabel(url)

    /** Prevent moving a folder into itself or one of its descendants. */
    fun canMoveFolder(folders: List<BookmarkFolder>, folderId: String, targetParentId: String): Boolean {
        if (folderId == ROOT_FOLDER_ID || targetParentId == ROOT_FOLDER_ID) return true
        if (folderId == targetParentId) return false
        return !isWithin(folders, targetParentId, folderId)
    }
}
