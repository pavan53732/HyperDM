package com.hyperdm.media.output

/**
 * Assembly contract models (Assignment 16).
 *
 * The planner side is pure: it defines the ordered, metadata-propagating assembly plan a device
 * muxer consumes. The actual muxing implementation ([MediaAssembler]) is a later, device-verified
 * step and is intentionally not implemented here.
 */

/** One media segment in playlist order, as planned for assembly. */
data class SegmentInfo(
    /** Position in playlist order, 0-based. */
    val index: Int,
    val uri: String,
    val durationMs: Long,
    val byteRange: ByteRange? = null,
    /** True when an `#EXT-X-DISCONTINUITY` precedes this segment. */
    val discontinuityBefore: Boolean = false,
) {
    /** The segment's byte length when known (declared byte range). */
    val knownLength: Long?
        get() = byteRange?.length
}

/** The initialization segment (fMP4) that must precede its stream's first segment. */
data class InitSegmentInfo(
    val uri: String,
    val byteRange: ByteRange? = null,
)

/** One ordered input stream to assembly: video (required, first), then audio/subtitle. */
data class StreamPlan(
    val kind: TrackKind,
    val init: InitSegmentInfo? = null,
    val segments: List<SegmentInfo>,
    val track: TrackOption? = null,
)

/** Metadata that propagates from the transfer plan/variant into the assembled output. */
data class AssemblyMetadata(
    val containerHint: ContainerKind? = null,
    val codecs: String? = null,
    val resolutionWidth: Int? = null,
    val resolutionHeight: Int? = null,
    val bandwidthBps: Long? = null,
    /** Expected output duration = the longest stream's total (video for a normal assembly). */
    val expectedDurationMs: Long,
    /** Sum of known segment byte lengths across streams; null when none are known. */
    val expectedBytes: Long? = null,
    /** Languages of the included tracks, propagated to the output metadata. */
    val languages: Set<String> = emptySet(),
    val includesSubtitles: Boolean = false,
    val includesAlternativeAudio: Boolean = false,
)

/** One unit of work in an assembly, in execution order. */
sealed interface AssemblyStep {
    data class InitSeg(val init: InitSegmentInfo) : AssemblyStep
    data class MediaSegment(val segment: SegmentInfo) : AssemblyStep
}

/**
 * The ordered assembly plan. [streams] lists input streams with the video stream first;
 * initialization segments precede their stream's segments, and segments keep strict playlist
 * order. [requiresMuxing] is true when more than one stream is selected (interleaving is the
 * device muxer's job, not byte concatenation).
 */
data class AssemblyPlan(
    val streams: List<StreamPlan>,
    val containerHint: ContainerKind? = null,
    val expectedDurationMs: Long,
    val expectedBytes: Long? = null,
    val requiresMuxing: Boolean,
    val metadata: AssemblyMetadata,
    val warnings: List<String> = emptyList(),
) {
    /**
     * The byte-concatenation order for a single-stream assembly (init first, then segments).
     *
     * @throws IllegalArgumentException when the plan requires muxing.
     */
    fun toConcatOrder(): List<AssemblyStep> {
        require(streams.size == 1) { "multi-stream assembly requires a device muxer, not byte concatenation" }
        val stream = streams.single()
        return buildList {
            stream.init?.let { add(AssemblyStep.InitSeg(it)) }
            stream.segments.forEach { add(AssemblyStep.MediaSegment(it)) }
        }
    }
}

/** The outcome of [AssemblyPlanner.plan]. */
sealed interface AssemblyPlanResult {
    data class Ready(val plan: AssemblyPlan) : AssemblyPlanResult
    data class Rejected(val reason: String) : AssemblyPlanResult
}

/** Planner input: ordered streams plus variant metadata to propagate. */
data class AssemblyInput(
    val streams: List<StreamPlan>,
    val containerHint: ContainerKind? = null,
    val variantCodecs: String? = null,
    val variantWidth: Int? = null,
    val variantHeight: Int? = null,
    val variantBandwidth: Long? = null,
)

/** The outcome of a device-side assembly. */
sealed interface AssemblyResult {
    data class Completed(val outputFile: String, val totalBytes: Long) : AssemblyResult
    data class Failed(val reason: String) : AssemblyResult
}

/**
 * The assembly execution port. Implementations perform the actual muxing/remuxing into an
 * app-private staging file; this is a later, device-verified step (wired by `:app`/`:downloads`
 * processing) and is not implemented in this assignment. The contract inputs are pure
 * [AssemblyPlan]s produced by [AssemblyPlanner].
 */
interface MediaAssembler {
    /**
     * Assembles [plan] into [targetFile] (an app-private staging path). The caller owns staging
     * and publication; [onProgress] reports (doneBytes, totalBytes).
     */
    suspend fun assemble(
        plan: AssemblyPlan,
        targetFile: String,
        onProgress: suspend (done: Long, total: Long) -> Unit,
    ): AssemblyResult
}
