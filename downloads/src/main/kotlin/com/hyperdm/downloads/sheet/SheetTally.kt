package com.hyperdm.downloads.sheet

/**
 * Why the page produced more responses than the sheet can offer as files, as shown in the
 * sheet header.
 *
 * This is pure accounting: it carries counts only, never a URL. The sheet therefore explains the
 * difference between "what the page requested" and "what you can download" without retaining, or
 * ever being able to reveal, the rejected links themselves.
 */
data class SheetTally(
    /** Media responses the browser intercepted for this document. */
    val intercepted: Int = 0,
    /** Rejected as streaming chunks: pieces of one video, not files of their own. */
    val segments: Int = 0,
    /** Rejected because the response was not video, audio, HLS or DASH. */
    val nonMedia: Int = 0,
    /** Rejected because the response did not succeed. */
    val nonSuccess: Int = 0,
    /** Repeat requests for a URL already recorded. */
    val duplicates: Int = 0,
    /** Late responses from a page the tab already left. */
    val staleDocument: Int = 0,
    /** Distinct files the sheet lists (one per quality). */
    val downloadable: Int = 0,
) {

    /** True when there is something to explain: the page yielded more than the sheet lists. */
    val hasGap: Boolean get() = intercepted > downloadable

    /**
     * The reasons that actually account for something, largest first, each with its count.
     * Zero-count reasons are excluded, so the expanded list stays short and every line means
     * something. Ties keep the declaration order of [SheetTallyReason].
     */
    val reasons: List<Pair<SheetTallyReason, Int>>
        get() = buildList {
            if (segments > 0) add(SheetTallyReason.SEGMENTS to segments)
            if (nonMedia > 0) add(SheetTallyReason.NON_MEDIA to nonMedia)
            if (nonSuccess > 0) add(SheetTallyReason.NON_SUCCESS to nonSuccess)
            if (duplicates > 0) add(SheetTallyReason.DUPLICATES to duplicates)
            if (staleDocument > 0) add(SheetTallyReason.STALE_DOCUMENT to staleDocument)
        }
            // sortedByDescending is stable, so equal counts keep the declaration order above.
            .filter { it.second > 0 }
            .sortedByDescending { it.second }

    companion object {
        val EMPTY = SheetTally()
    }
}

/** One line of the expanded breakdown. The UI maps each to its own localized label. */
enum class SheetTallyReason {
    SEGMENTS,
    NON_MEDIA,
    NON_SUCCESS,
    DUPLICATES,
    STALE_DOCUMENT,
}
