package com.hyperdm.browser.chrome

import com.hyperdm.browser.tabs.TabEntry

/** Direction of an address-bar tab swipe. */
enum class TabSwipeDirection {
    PREVIOUS,
    NEXT,
}

/**
 * Tab that follows [selectedId] in [direction], wrapping around the ends.
 *
 * Returns null when there are fewer than two tabs to switch between. With no selected tab,
 * [TabSwipeDirection.NEXT] picks the first tab and [TabSwipeDirection.PREVIOUS] the last.
 */
fun adjacentTabId(
    tabs: List<TabEntry>,
    selectedId: String?,
    direction: TabSwipeDirection,
): String? {
    if (tabs.size < 2) return null
    val index = tabs.indexOfFirst { it.tabId == selectedId }
    if (index < 0) {
        return if (direction == TabSwipeDirection.NEXT) tabs.first().tabId else tabs.last().tabId
    }
    val delta = if (direction == TabSwipeDirection.NEXT) 1 else -1
    val next = (index + delta + tabs.size) % tabs.size
    return tabs[next].tabId
}

/**
 * Horizontal swipe distance required to switch tabs, in pixels. A larger threshold than the
 * standard touch slop keeps small taps and text-selection drags from changing tabs.
 */
const val ADDRESS_SWIPE_THRESHOLD_PX: Float = 72f

/** Resolves a completed horizontal swipe on the address bar, or null when it was too short. */
fun tabSwipeDirection(totalDx: Float, threshold: Float = ADDRESS_SWIPE_THRESHOLD_PX): TabSwipeDirection? =
    when {
        totalDx <= -threshold -> TabSwipeDirection.NEXT
        totalDx >= threshold -> TabSwipeDirection.PREVIOUS
        else -> null
    }
