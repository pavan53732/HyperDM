package com.hyperdm.media.output

/**
 * Validates a completed transfer output (direct file or assembled segments) before it is
 * published or previewed (Assignment 16).
 *
 * Checks: container/magic recognition from header bytes, size against the transfer plan, and
 * duration sanity from the plan's expected duration. The validator is pure — it reads no files.
 * Exact duration parity and a deep container parse require an on-device demuxer, and the result
 * says so explicitly ([OutputValidationResult.Valid.durationVerified] is always false here);
 * when a check cannot be performed at all, the result is [OutputValidationResult.NotVerifiable]
 * with the missing checks listed.
 */
object MediaOutputValidator {

    /**
     * Validates [input]. Rules:
     *  - an empty file is [OutputValidationResult.Invalid];
     *  - a null/empty header makes the container check [OutputValidationResult.NotVerifiable],
     *    and an unrecognized header does the same (never a guess);
     *  - an exact expected size mismatch fails validation; an estimate mismatch only notes it;
     *  - a declared duration must be positive; parity verification is always reported as
     *    device-side.
     */
    fun validate(input: OutputValidationInput): OutputValidationResult {
        if (input.fileSize <= 0L) {
            return OutputValidationResult.Invalid("output file is empty")
        }

        val header = input.headerBytes
        val missing = mutableSetOf<ValidationCheck>()
        val notes = mutableListOf<String>()
        var container: ContainerKind? = null

        if (header == null || header.isEmpty()) {
            missing += ValidationCheck.CONTAINER
            notes += "no header bytes available to verify the container"
        } else {
            container = ContainerSignature.detect(header)
            if (container == ContainerKind.UNKNOWN) {
                missing += ValidationCheck.CONTAINER
                notes += "header bytes did not match a known container signature"
            }
            if (header.size < ContainerSignature.MIN_HEADER_BYTES) {
                notes += "header shorter than ${ContainerSignature.MIN_HEADER_BYTES} bytes; " +
                    "deep container verification remains device-side"
            }
        }

        val sizeMatch = when {
            input.expectedSizeBytes == null -> {
                notes += "expected size unknown; size not verified"
                null
            }
            input.expectedSizeBytes == input.fileSize -> true
            input.expectedSizeIsEstimate -> {
                notes += "actual size differs from the estimate (expected ${input.expectedSizeBytes}, " +
                    "got ${input.fileSize})"
                false
            }
            else -> {
                return OutputValidationResult.Invalid(
                    "size mismatch: expected ${input.expectedSizeBytes} bytes but output is ${input.fileSize}",
                    container = container,
                )
            }
        }

        val duration = input.expectedDurationMs
        if (duration != null && duration <= 0L) {
            return OutputValidationResult.Invalid("declared duration is not positive", container = container)
        }
        if (duration != null) {
            notes += "expected duration $duration ms; exact duration parity requires an on-device demuxer (not verified here)"
        } else {
            notes += "duration unknown; no plan duration to sanity-check"
        }

        if (missing.isNotEmpty()) {
            return OutputValidationResult.NotVerifiable(missing.toSet(), detail = notes.joinToString("; "))
        }

        val detected = container
            ?: return OutputValidationResult.NotVerifiable(
                setOf(ValidationCheck.CONTAINER),
                detail = "container could not be determined",
            )

        return OutputValidationResult.Valid(
            container = detected,
            sizeExpected = input.expectedSizeBytes,
            sizeActual = input.fileSize,
            sizeMatch = sizeMatch,
            durationExpectedMs = duration,
            durationVerified = false,
            notes = notes,
        )
    }
}
