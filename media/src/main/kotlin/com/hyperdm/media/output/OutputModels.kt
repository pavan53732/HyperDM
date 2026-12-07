package com.hyperdm.media.output

/**
 * Output validation and preview models (Assignment 16).
 *
 * This package owns the pure, JVM-testable contracts for media output: validating a finished
 * transfer (direct file or assembled segments), selecting tracks before assembly, defining the
 * assembly contract, and gating local preview. Nothing here performs network I/O or device
 * demuxing; on-device verification is reported explicitly when it is required.
 */

/** Container identified from the leading bytes of an output file. */
enum class ContainerKind {
    MP4,
    WEBM,
    MATROSKA,
    OGG,
    MP3,
    WAV,
    MPEG_TS,
    UNKNOWN,
}

/** A byte range within a resource; [offset] is null when the range continues the previous one. */
data class ByteRange(
    val offset: Long?,
    val length: Long,
)

/** The checks in an output validation that could not be performed. */
enum class ValidationCheck {
    CONTAINER,
    SIZE,
    DURATION,
}

/**
 * Input to [MediaOutputValidator.validate]. [headerBytes] are the leading bytes of the output
 * file (read by the caller, up to [ContainerSignature.MIN_HEADER_BYTES]). [expectedSizeBytes]
 * and [expectedDurationMs] come from the transfer plan or candidate metadata; the expected size
 * is exact for a direct file (declared Content-Length) and an estimate for a segmented assembly.
 */
data class OutputValidationInput(
    val fileSize: Long,
    val headerBytes: ByteArray? = null,
    val contentType: String? = null,
    val expectedSizeBytes: Long? = null,
    val expectedSizeIsEstimate: Boolean = false,
    val expectedDurationMs: Long? = null,
)

/**
 * The result of validating a finished output. A [Valid] result means the checks that could run
 * passed; [durationVerified] is always false here because exact duration parity requires an
 * on-device demuxer. [NotVerifiable] reports clearly which checks could not be performed
 * (e.g. no header bytes available, or no known container signature matched).
 */
sealed interface OutputValidationResult {
    data class Valid(
        val container: ContainerKind,
        val sizeExpected: Long?,
        val sizeActual: Long,
        /** True when sizes match exactly; false when an estimate diverged; null when unknown. */
        val sizeMatch: Boolean?,
        val durationExpectedMs: Long?,
        /** Always false in the JVM validator — duration verification requires a device demuxer. */
        val durationVerified: Boolean,
        val notes: List<String>,
    ) : OutputValidationResult

    data class Invalid(
        val reason: String,
        val container: ContainerKind? = null,
    ) : OutputValidationResult

    data class NotVerifiable(
        val missing: Set<ValidationCheck>,
        val detail: String? = null,
    ) : OutputValidationResult
}
