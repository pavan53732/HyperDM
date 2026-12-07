package com.hyperdm.media.output

/**
 * Local preview contract (Assignment 16).
 *
 * Preview here plays the locally assembled/saved output — the file that passed output validation
 * — never remote streams. The interface is implemented by `:app` with a local Media3 Player
 * (no network data source, no disk cache, lifetime scoped to the selected output). Authorization
 * was established at transfer time; preview itself performs no requests. DRM/live/unsupported
 * streams can never reach a local output, and the eligibility gate still reports them as clear
 * signals so the UI can explain why preview is unavailable.
 */

/** Reasons a preview can fail or be refused; each is an explicit, user-facing signal. */
enum class PreviewErrorReason {
    /** The source is DRM-protected; no local output exists or can be previewed. */
    DRM,

    /** The source is live/ongoing; no finite local output exists. */
    LIVE,

    /** The source kind (encryption/format) is unsupported for output. */
    SOURCE_UNSUPPORTED,

    /** The assembled container is not recognized as playable. */
    UNSUPPORTED_CONTAINER,

    /** The local output did not pass validation. */
    VALIDATION_FAILED,

    /** No local output file exists yet. */
    OUTPUT_NOT_READY,

    /** Unknown/unexpected failure. */
    UNKNOWN,
}

/** Lifecycle signals emitted by the preview pipeline. */
sealed interface PreviewSignal {
    data class Started(val durationMs: Long?) : PreviewSignal
    data class Ended(val completed: Boolean) : PreviewSignal
    data class Failed(val reason: PreviewErrorReason, val detail: String? = null) : PreviewSignal
}

/** The local output a preview plays. */
data class LocalOutput(
    val path: String,
    val container: ContainerKind? = null,
    val sizeBytes: Long? = null,
)

/** The result of preparing a local output for playback. */
sealed interface PreviewPrepareResult {
    data class Ready(val durationMs: Long? = null) : PreviewPrepareResult
    data class Refused(val reason: PreviewErrorReason, val detail: String? = null) : PreviewPrepareResult
}

/**
 * The local preview port. Implemented by `:app` with Media3 over a local file; never performs
 * network I/O. The preview must stop on dismissal and its lifetime is limited to the selected
 * output — it must not touch the browser document or the download queue.
 */
interface LocalPreviewPlayer {
    /** Prepares [output] for playback. Refuses with an explicit signal when unplayable. */
    suspend fun prepare(output: LocalOutput): PreviewPrepareResult

    suspend fun play()

    suspend fun pause()

    /** Stops playback and releases the local output handle. */
    suspend fun stop()

    /** Receives playback lifecycle signals. */
    var onSignal: ((PreviewSignal) -> Unit)?
}
