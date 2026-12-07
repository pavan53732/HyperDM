package com.hyperdm.downloads.transfer

/**
 * The common transfer-plan boundary (Assignment 14).
 *
 * The download layer consumes [TransferPlan] implementations and never inspects media-internal
 * types. Direct single-file downloads are a first-class shape ([DirectFilePlan]) side by side
 * with segmented plans ([SegmentedTransferPlan]) that HLS/DASH plan adapters produce.
 *
 * Adapting media plans:
 * - `:media`'s `HlsTransferPlan` maps to [SegmentedTransferPlan] with one [SegmentRequest] per
 *   `HlsSegment` (uri, byteRange.offset, byteRange.length), `initSegment` from `initSegment`,
 *   and `estimatedBytes` from `estimatedBytes`.
 * - A future DASH MPD segment plan maps the same way.
 *
 * Adapters live at the `:app` wiring boundary; this module only defines the contract.
 */
sealed interface TransferPlan {
    /** Best-known total transfer size in bytes, or null when unknown. */
    val estimatedTotalBytes: Long?
}

/** A single-file (direct) transfer: one HTTP resource written into the output file. */
data class DirectFilePlan(
    val url: String,
    val expectedBytes: Long? = null,
) : TransferPlan {
    override val estimatedTotalBytes: Long? get() = expectedBytes
}

/** One byte range of a resource (an HLS/DASH media segment, or an init segment). */
data class SegmentRequest(
    val uri: String,
    /** Absent when the whole resource is requested. */
    val byteRangeOffset: Long? = null,
    val byteRangeLength: Long? = null,
)

/** The initialization segment (fMP4) that must be fetched before the first media segment. */
data class InitSegmentRequest(
    val uri: String,
    val byteRangeOffset: Long? = null,
    val byteRangeLength: Long? = null,
)

/**
 * A segmented transfer: an ordered list of byte-range requests (init segment first when present),
 * each of which is fetched and appended in order. Completion is recorded per segment in a
 * checkpoint so an interrupted transfer resumes where it stopped.
 */
data class SegmentedTransferPlan(
    val requests: List<SegmentRequest>,
    val initSegment: InitSegmentRequest? = null,
    val estimatedBytes: Long? = null,
) : TransferPlan {
    override val estimatedTotalBytes: Long? get() = estimatedBytes
}
