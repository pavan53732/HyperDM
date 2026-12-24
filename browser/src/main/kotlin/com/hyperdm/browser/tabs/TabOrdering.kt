package com.hyperdm.browser.tabs

/**
 * Reorders [ids] by moving the element at [fromIndex] to [toIndex]. Out-of-range indexes are
 * clamped to the list bounds; an empty list or a no-op move returns the input order unchanged.
 */
fun movedOrder(ids: List<String>, fromIndex: Int, toIndex: Int): List<String> {
    if (ids.isEmpty() || fromIndex !in ids.indices) return ids
    val target = toIndex.coerceIn(0, ids.lastIndex)
    if (fromIndex == target) return ids
    val result = ids.toMutableList()
    val moved = result.removeAt(fromIndex)
    result.add(target, moved)
    return result
}

/**
 * Inserts [newId] directly after [afterId] when that id is present; otherwise appends it.
 * A blank or unknown anchor appends, so a link click always opens a tab.
 */
fun orderAfterInsert(ids: List<String>, newId: String, afterId: String?): List<String> {
    if (afterId == null) return ids + newId
    val anchor = ids.indexOf(afterId)
    if (anchor < 0) return ids + newId
    return ids.toMutableList().also { it.add(anchor + 1, newId) }
}

/** Every non-blank tab URL, one per line, for "Copy all tab links". */
fun tabLinksText(tabs: List<TabEntry>): String =
    tabs.mapNotNull { tab -> tab.url.trim().takeIf { it.isNotEmpty() } }.joinToString("\n")

/** Snapshot of [this] as a restorable closed-tab record at [index]. */
fun TabEntry.toClosedTab(index: Int): ClosedTab = ClosedTab(
    tabId = tabId,
    url = url,
    title = title,
    privacyMode = privacyMode,
    muted = muted,
    desktopMode = desktopMode,
    index = index,
)
