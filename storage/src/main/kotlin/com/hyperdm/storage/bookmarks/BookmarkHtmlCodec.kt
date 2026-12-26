package com.hyperdm.storage.bookmarks

import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.storage.savedpages.HtmlEntities
import com.hyperdm.storage.savedpages.SavedPageArchive
import java.util.Locale

/** One imported bookmark entry with its folder path segments (empty = root). */
data class ImportedBookmark(
    val url: String,
    val title: String,
    val folderPath: List<String>,
)

/** Result of parsing an HTML or tab-delimited bookmark file. */
data class BookmarkParseResult(
    val items: List<ImportedBookmark>,
    val skippedCount: Int,
)

/**
 * Chrome/Firefox Netscape bookmark HTML and tab-delimited text codecs (2.17.4).
 *
 * Only normalized http(s) URLs enter the model: userinfo, fragments, `javascript:` and
 * non-network schemes are rejected and counted as skipped. Titles and folder names are
 * entity-decoded and stripped of control characters; raw URLs are never rendered by callers.
 */
object BookmarkHtmlCodec {

    private val TOKEN = Regex("<!--[\\s\\S]*?-->|<[^>]+>")
    private val HREF_ATTR = Regex(
        """HREF\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""",
        RegexOption.IGNORE_CASE,
    )
    private val A_OPEN = Regex("^<A(?=[\\s>])", RegexOption.IGNORE_CASE)
    private val H3_OPEN = Regex("^<H3(?=[\\s>])", RegexOption.IGNORE_CASE)
    private val DL_OPEN = Regex("^<DL(?=[\\s>])", RegexOption.IGNORE_CASE)

    fun exportHtml(
        bookmarks: List<Bookmark>,
        folders: List<BookmarkFolder>,
        placements: Map<String, String>,
    ): String = buildString {
        append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n")
        append("<meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\">\n")
        append("<TITLE>Bookmarks</TITLE>\n")
        append("<H1>Bookmarks</H1>\n")
        append("<DL><p>\n")
        val byId = bookmarks.associateBy { it.id }
        val knownFolderIds = folders.map { it.id }.toSet()

        fun emitLevel(folderId: String, depth: Int) {
            val indent = "    ".repeat(depth)
            val children = BookmarkTreeLogic.childFolders(folders, folderId)
            for (folder in children) {
                append(indent).append("<DT><H3 ADD_DATE=\"")
                    .append(folder.position.toString())
                    .append("\">").append(SavedPageArchive.escapeHtml(folder.name))
                    .append("</H3>\n")
                append(indent).append("<DL><p>\n")
                emitLevel(folder.id, depth + 1)
                append(indent).append("</DL><p>\n")
            }
            val rootItems = BookmarkTreeLogic.bookmarksInTree(
                folders = folders,
                folderId = folderId,
                placements = placements,
                bookmarks = bookmarks,
                includeSubfolders = false,
            )
            // Unplaced bookmarks belong at the root folder.
            val unplaced = if (folderId == BookmarkTreeLogic.ROOT_FOLDER_ID) {
                val rootItemsById = rootItems.associateBy { it.id }
                val orphans = byId.values.filter { b ->
                    val place = placements[b.id]
                    place !in knownFolderIds && place != BookmarkTreeLogic.ROOT_FOLDER_ID
                }
                (rootItemsById.values + orphans).distinctBy { it.id }
            } else {
                rootItems
            }
            val sorted = BookmarkTreeLogic.sortBookmarks(unplaced, BookmarkSortMode.NEWEST_FIRST)
            for (bookmark in sorted) {
                append(indent).append("<DT><A HREF=\"")
                    .append(SavedPageArchive.escapeHtml(bookmark.sourceUrl))
                    .append("\" ADD_DATE=\"")
                    .append((bookmark.savedAtEpochMs / 1000L).toString())
                    .append("\">")
                    .append(SavedPageArchive.escapeHtml(bookmark.title.ifBlank { bookmark.urlLabel }))
                    .append("</A>\n")
            }
        }
        emitLevel(BookmarkTreeLogic.ROOT_FOLDER_ID, 1)
        append("</DL><p>\n")
    }

    fun exportTabDelimited(
        bookmarks: List<Bookmark>,
        folders: List<BookmarkFolder>,
        placements: Map<String, String>,
    ): String {
        val byId = folders.associateBy { it.id }

        fun folderPath(folderId: String?): String {
            if (folderId.isNullOrBlank() || folderId == BookmarkTreeLogic.ROOT_FOLDER_ID) return ""
            val segments = ArrayList<String>()
            var current: String? = folderId
            val seen = mutableSetOf<String>()
            while (current != null && current != BookmarkTreeLogic.ROOT_FOLDER_ID && seen.add(current)) {
                val folder = byId[current] ?: break
                segments.add(folder.name)
                current = folder.parentId
            }
            return segments.asReversed().joinToString("/")
        }

        val sorted = BookmarkTreeLogic.sortBookmarks(bookmarks, BookmarkSortMode.NEWEST_FIRST)
        return sorted.joinToString("\n") { bookmark ->
            val path = folderPath(placements[bookmark.id])
            val safeTitle = BookmarkTreeLogic.sanitizeTitle(bookmark.title)
                .ifBlank { bookmark.urlLabel }
            if (path.isEmpty()) "${bookmark.sourceUrl}\t$safeTitle" else "${bookmark.sourceUrl}\t$safeTitle\t$path"
        } + if (sorted.isEmpty()) "" else "\n"
    }

    /** Auto-detects Netscape HTML vs tab-delimited text and parses it. */
    fun parseAny(content: String): BookmarkParseResult {
        val head = content.take(4096).lowercase(Locale.ROOT)
        val looksHtml = head.contains("<!doctype netscape") || head.contains("<dt") ||
            head.contains("<dl") || head.contains("<a ") || head.contains("<h3")
        return if (looksHtml) parseHtml(content) else parseTabDelimited(content)
    }

    fun parseHtml(html: String): BookmarkParseResult {
        val items = LinkedHashMap<String, ImportedBookmark>()
        var skipped = 0
        val folderStack = ArrayList<String?>()
        var pendingFolder: String? = null
        var openAnchorHref: String? = null
        var anchorOpen = false
        val anchorText = StringBuilder()
        var openH3 = false
        val h3Text = StringBuilder()
        var lastEnd = 0

        fun feedText(text: String) {
            if (anchorOpen) anchorText.append(text)
            if (openH3) h3Text.append(text)
        }

        fun finishAnchor() {
            if (anchorOpen) {
                val rawUrl = openAnchorHref.orEmpty()
                val normalized = BookmarkTreeLogic.normalizePageUrl(rawUrl)
                if (normalized != null) {
                    val title = BookmarkTreeLogic.sanitizeTitle(HtmlEntities.decode(anchorText.toString()))
                        .ifBlank { BookmarkTreeLogic.redactedLabel(normalized) }
                    val path = folderStack.filterNotNull()
                    items[normalized] = ImportedBookmark(normalized, title, path)
                } else {
                    skipped++
                }
            }
            anchorOpen = false
            openAnchorHref = null
            anchorText.setLength(0)
        }

        for (match in TOKEN.findAll(html)) {
            feedText(html.substring(lastEnd, match.range.first))
            val token = match.value
            lastEnd = match.range.last + 1
            if (token.startsWith("<!--")) continue
            val upper = token.uppercase(Locale.ROOT)
            when {
                H3_OPEN.containsMatchIn(token) -> {
                    openH3 = true
                    h3Text.setLength(0)
                }
                upper.startsWith("</H3") -> {
                    openH3 = false
                    pendingFolder = BookmarkTreeLogic.normalizeFolderName(
                        HtmlEntities.decode(h3Text.toString()),
                    )
                }
                DL_OPEN.containsMatchIn(token) -> {
                    folderStack.add(pendingFolder)
                    pendingFolder = null
                }
                upper.startsWith("</DL") -> {
                    if (folderStack.isNotEmpty()) folderStack.removeAt(folderStack.lastIndex)
                }
                upper.startsWith("</A") -> finishAnchor()
                A_OPEN.containsMatchIn(token) -> {
                    pendingFolder = null
                    if (anchorOpen) finishAnchor()
                    val attrMatch = HREF_ATTR.find(token)
                    val href = attrMatch?.let { m ->
                        m.groupValues[1].ifEmpty { m.groupValues[2].ifEmpty { m.groupValues[3] } }
                    }
                    anchorOpen = true
                    openAnchorHref = href?.let { HtmlEntities.decode(it) }
                    anchorText.setLength(0)
                }
                upper.startsWith("<DT") && anchorOpen -> finishAnchor()
            }
        }
        feedText(html.substring(lastEnd.coerceAtMost(html.length)))
        if (anchorOpen) finishAnchor()
        return BookmarkParseResult(items.values.toList(), skipped)
    }

    fun parseTabDelimited(text: String): BookmarkParseResult {
        val items = LinkedHashMap<String, ImportedBookmark>()
        var skipped = 0
        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trimEnd('\r')
            if (line.isBlank() || line.trimStart().startsWith("#")) return@forEach
            val cols = line.split('\t', limit = 3)
            val normalized = BookmarkTreeLogic.normalizePageUrl(cols[0])
            if (normalized == null || cols.size < 2) {
                skipped++
                return@forEach
            }
            val title = BookmarkTreeLogic.sanitizeTitle(cols[1]).ifBlank {
                BookmarkTreeLogic.redactedLabel(normalized)
            }
            val folderPath = if (cols.size >= 3) {
                cols[2].split('/').mapNotNull { BookmarkTreeLogic.normalizeFolderName(it) }
            } else {
                emptyList()
            }
            items[normalized] = ImportedBookmark(normalized, title, folderPath)
        }
        return BookmarkParseResult(items.values.toList(), skipped)
    }
}
