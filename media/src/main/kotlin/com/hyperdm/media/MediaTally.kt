package com.hyperdm.media

/**
 * Why an offered observation did not become a downloadable file. Every rejection in
 * [MediaCatalog] is attributed to exactly one of these reasons, so the counts always add up to
 * [MediaTally.intercepted].
 */
enum class RejectReason {
    /** Streaming chunk (`.ts`, `.m4s`, `seg-<n>`, `video/mp2t`, …) — part of a video, not a file. */
    SEGMENT,

    /** A response whose content type is not video, audio, HLS or DASH (HTML, JS, images, …). */
    NON_MEDIA,

    /** A response that did not succeed (redirect, 304, 403, aborted). */
    NON_SUCCESS,

    /** The same URL had already been recorded; the repeat merged into the existing candidate. */
    DUPLICATE,

    /** A late response from a document the tab has already navigated away from. */
    STALE_DOCUMENT,
}

/**
 * Read-only accounting for one catalog, so the sheet can explain the difference between "how many
 * media responses did the page produce" and "how many files can I download".
 *
 * These are counters only: no rejected URL is retained, which keeps the diagnostic free of the
 * tokens those URLs carry. Counters are per document and reset with the catalog.
 */
data class MediaTally(
    /** Wire observations offered by the browser. */
    val intercepted: Int = 0,
    /** Page-declared media offered by the content script (never confirmed by declaration alone). */
    val declared: Int = 0,
    /** Rejected as streaming chunks. */
    val segments: Int = 0,
    /** Rejected because the content type is not media. */
    val nonMedia: Int = 0,
    /** Rejected because the response did not succeed. */
    val nonSuccess: Int = 0,
    /** Repeats of a URL already recorded. */
    val duplicates: Int = 0,
    /** Late responses from a document the tab has already left. */
    val staleDocument: Int = 0,
    /** Distinct candidates retained by the catalog. */
    val admitted: Int = 0,
    /** Candidates the sheet can actually download (confirmed and available). */
    val downloadable: Int = 0,
) {

    /** Total rejections attributed to a reason; equals [intercepted] minus unclassified in-flight. */
    val rejected: Int get() = segments + nonMedia + nonSuccess

    /** Every rejection, including merged duplicates. */
    val dropped: Int get() = rejected + duplicates

    /** True when the page produced more responses than the sheet can offer as files. */
    val hidesAnything: Boolean get() = intercepted > downloadable

    /** The reason that accounts for most of the gap, or null when no rejection was recorded. */
    fun dominantReason(): RejectReason? {
        val ranked = listOf(
            RejectReason.SEGMENT to segments,
            RejectReason.NON_MEDIA to nonMedia,
            RejectReason.NON_SUCCESS to nonSuccess,
            RejectReason.DUPLICATE to duplicates,
        )
        return ranked.maxByOrNull { it.second }?.takeIf { it.second > 0 }?.first
    }

    companion object {
        val EMPTY = MediaTally()
    }
}
