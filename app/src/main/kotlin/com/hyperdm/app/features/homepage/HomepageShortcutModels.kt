package com.hyperdm.app.features.homepage

enum class ShortcutKind { WEBSITE, INTERNAL_SCREEN, BOOKMARK }

/**
 * Homepage shortcut model. [value] is the target URL for [ShortcutKind.WEBSITE], the
 * [InternalScreenTarget.name] for [ShortcutKind.INTERNAL_SCREEN], and the bookmark URL for
 * [ShortcutKind.BOOKMARK] (resolved live by [bookmarkId] when still saved). Pure JVM model.
 */
data class HomepageShortcut(
    val id: String,
    val title: String,
    val kind: ShortcutKind,
    val value: String,
    val customIconUrl: String? = null,
    val bookmarkId: String? = null,
) {
    val internalTarget: InternalScreenTarget?
        get() = if (kind == ShortcutKind.INTERNAL_SCREEN) InternalScreenTarget.fromId(value) else null
}

/** Internal 1DM screens that can be pinned as homepage shortcuts (2.3.3). */
enum class InternalScreenTarget(val id: String, val defaultRoute: String?) {
    BOOKMARKS("bookmarks", "feature/bookmarks"),
    HISTORY("history", "feature/history"),
    DOWNLOADS("downloads", "downloads"),
    USERSCRIPTS("userscripts", "manage"),
    LINK_GRABBER("link_grabber", "feature/link-grabber"),
    SCHEDULER("scheduler", "feature/scheduler"),
    CLIPBOARD_LINKS("clipboard_links", "feature/clipboard-links"),
    PAGE_RESOURCES("page_resources", "feature/page-resources"),
    QR_SCAN("qr_scan", "feature/qr"),
    SETTINGS("settings", "settings"),
    SEARCH_ENGINE("search_engine", "settings/search-engine"),
    BROWSER_SETTINGS("browser_settings", "settings/browser"),
    PRIVACY_SETTINGS("privacy", "settings/privacy"),
    FILTER_SETTINGS("filters", "settings/filters"),
    SITE_CONTROLS("site_controls", "settings/site-controls"),
    MEDIA_DETECTION("media_detection", "settings/media-detection"),
    AI_RANKING("ai_ranking", "settings/ai-ranking"),
    ABOUT("about", "settings/about"),
    ;

    companion object {
        fun fromId(raw: String): InternalScreenTarget? {
            val trimmed = raw.trim()
            return entries.firstOrNull { it.name == trimmed || it.id.equals(trimmed, ignoreCase = true) }
        }
    }
}

/**
 * Pure list operations for homepage shortcuts with the 100-item limit (2.3.2), stable ordering,
 * bounds-checked reorder (2.3.1), and multi-select removal (2.3.4).
 */
object ShortcutListLogic {
    const val MAX_SHORTCUTS = 100

    fun add(items: List<HomepageShortcut>, shortcut: HomepageShortcut): List<HomepageShortcut> {
        if (items.size >= MAX_SHORTCUTS) return items
        if (items.any { it.id == shortcut.id }) return items
        val clean = sanitize(shortcut) ?: return items
        return items + clean
    }

    fun addAll(items: List<HomepageShortcut>, additions: Collection<HomepageShortcut>): List<HomepageShortcut> {
        if (items.size >= MAX_SHORTCUTS || additions.isEmpty()) return items
        val result = ArrayList(items)
        val ids = items.mapTo(HashSet()) { it.id }
        for (candidate in additions) {
            if (result.size >= MAX_SHORTCUTS) break
            if (candidate.id in ids) continue
            val clean = sanitize(candidate) ?: continue
            result += clean
            ids += clean.id
        }
        return result
    }

    fun update(
        items: List<HomepageShortcut>,
        id: String,
        title: String,
        value: String,
        customIconUrl: String? = null,
    ): List<HomepageShortcut> {
        val cleanTitle = title.trim().ifBlank { value.trim() }.take(120)
        val cleanValue = value.trim()
        val cleanIcon = customIconUrl?.trim()?.takeIf { it.isNotEmpty() }?.take(2048)
        return items.map { current ->
            if (current.id == id) current.copy(title = cleanTitle, value = cleanValue, customIconUrl = cleanIcon)
            else current
        }
    }

    fun remove(items: List<HomepageShortcut>, id: String): List<HomepageShortcut> =
        items.filterNot { it.id == id }

    fun removeMany(items: List<HomepageShortcut>, ids: Set<String>): List<HomepageShortcut> {
        if (ids.isEmpty()) return items
        return items.filterNot { it.id in ids }
    }

    /** Moves an item from [fromIndex] to [toIndex] (both 0-based); out-of-range indices are no-ops. */
    fun move(items: List<HomepageShortcut>, fromIndex: Int, toIndex: Int): List<HomepageShortcut> {
        if (fromIndex !in items.indices || toIndex !in items.indices || fromIndex == toIndex) return items
        val mutable = items.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        return mutable
    }

    fun moveBy(items: List<HomepageShortcut>, id: String, delta: Int): List<HomepageShortcut> {
        val from = items.indexOfFirst { it.id == id }
        if (from < 0 || delta == 0) return items
        val to = (from + delta).coerceIn(0, items.lastIndex)
        return move(items, from, to)
    }

    fun moveToTop(items: List<HomepageShortcut>, id: String): List<HomepageShortcut> = moveBy(items, id, -items.size)

    fun moveToBottom(items: List<HomepageShortcut>, id: String): List<HomepageShortcut> = moveBy(items, id, items.size)

    /** Reorders known items to [orderedIds], keeping any unlisted items after them in prior order. */
    fun reorder(items: List<HomepageShortcut>, orderedIds: List<String>): List<HomepageShortcut> {
        val byId = items.associateBy { it.id }
        val out = ArrayList<HomepageShortcut>(items.size)
        val seen = HashSet<String>()
        for (id in orderedIds) {
            val item = byId[id]
            if (item != null && seen.add(id)) out += item
        }
        items.forEach { if (it.id !in seen) out += it }
        return out
    }

    private fun sanitize(shortcut: HomepageShortcut): HomepageShortcut? {
        val value = shortcut.value.trim()
        if (value.isEmpty()) return null
        val title = shortcut.title.trim().ifBlank { value }.take(120)
        val icon = shortcut.customIconUrl?.trim()?.takeIf { it.isNotEmpty() }?.take(2048)
        return shortcut.copy(title = title, value = value, customIconUrl = icon)
    }
}
