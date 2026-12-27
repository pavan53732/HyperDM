package com.hyperdm.core.sdk

/** Coarse classification of an [SdkResultCode]; callers switch on this before the exact code. */
enum class SdkResultCategory {
    /** The request completed or was accepted for processing. */
    SUCCESS,

    /** The operation or transfer was cancelled by the caller. */
    CANCELLED,

    /** The request was rejected before any transfer work started. */
    REQUEST_REJECTED,

    /** The request conflicts with the current state of the addressed download or queue. */
    STATE_CONFLICT,

    /** A transfer or service operation failed while running. */
    RUNTIME_FAILURE,
}

/**
 * Typed result codes of the HyperDM Downloader SDK contract (`1DM_COMPLETE_FEATURE_CAPTURE` 2.23.11).
 *
 * HyperDM publishes its own coherent 28-code taxonomy instead of claiming wire parity with the
 * reference SDK 1.0.0 (whose exact 28-code list is not published in the feature capture). The
 * numeric [code] values are stable for the bound-service wire mapping (`W15-02`): never renumber
 * or reuse a code. Codes are grouped in bands:
 *
 * - `0..2`   success / cancellation
 * - `100..199` request rejection (validation, policy, caller permission)
 * - `200..299` state conflicts (queue and download lifecycle)
 * - `300..399` runtime failures (network, storage, remote service)
 *
 * No code carries free-form server detail or a raw URL; callers render localized text from the
 * code. YouTube downloading and DRM circumvention are never attempted: [YOUTUBE_NOT_SUPPORTED],
 * [DRM_PROTECTED] and [ENCRYPTED_STREAM_NOT_SUPPORTED] are permanent rejections.
 */
enum class SdkResultCode(
    val code: Int,
    val category: SdkResultCategory,
) {
    // --- Success / cancellation (0..2) ---

    /** The operation completed successfully. */
    OK(0, SdkResultCategory.SUCCESS),

    /** The start request was accepted and the download is queued or running. */
    ACCEPTED(1, SdkResultCategory.SUCCESS),

    /** The download or operation was cancelled by the caller. */
    CANCELLED(2, SdkResultCategory.CANCELLED),

    // --- Request rejection (100..199) ---

    /** The request is malformed: blank or invalid id, filename, destination or correlation id. */
    INVALID_REQUEST(100, SdkResultCategory.REQUEST_REJECTED),

    /** The URL is blank, unparseable, missing a host, or embeds credentials. */
    INVALID_URL(101, SdkResultCategory.REQUEST_REJECTED),

    /** The URL scheme is not `http` or `https` (for example `ftp:`, `file:`, `content:`, `magnet:`). */
    UNSUPPORTED_SCHEME(102, SdkResultCategory.REQUEST_REJECTED),

    /** YouTube hosts, short links and deep-link schemes are excluded from SDK downloads. */
    YOUTUBE_NOT_SUPPORTED(103, SdkResultCategory.REQUEST_REJECTED),

    /** The request targets a DRM-protected stream or licence endpoint; circumvention is never attempted. */
    DRM_PROTECTED(104, SdkResultCategory.REQUEST_REJECTED),

    /** The request targets an encrypted stream that cannot be downloaded as a clear file. */
    ENCRYPTED_STREAM_NOT_SUPPORTED(105, SdkResultCategory.REQUEST_REJECTED),

    /** The content type is not supported by the downloader SDK (for example a web page or stream manifest paired with a forbidden policy). */
    UNSUPPORTED_CONTENT(106, SdkResultCategory.REQUEST_REJECTED),

    /** The requested destination folder name is invalid (blank, hidden, a path, or too long). */
    INVALID_DESTINATION(107, SdkResultCategory.REQUEST_REJECTED),

    /** The caller lacks the Android permission or user consent required for this operation. */
    PERMISSION_DENIED(108, SdkResultCategory.REQUEST_REJECTED),

    /** The calling package is not authorized to bind to the SDK service (identity/signature gate). */
    CALLER_NOT_AUTHORIZED(109, SdkResultCategory.REQUEST_REJECTED),

    // --- State conflicts (200..299) ---

    /** No download exists for the supplied id. */
    NOT_FOUND(200, SdkResultCategory.STATE_CONFLICT),

    /** The same caller correlation id was already used for a different request. */
    DUPLICATE_REQUEST(201, SdkResultCategory.STATE_CONFLICT),

    /** A download for the same URL is already queued, running or paused. */
    ALREADY_STARTED(202, SdkResultCategory.STATE_CONFLICT),

    /** The requested transition is not valid for the download's current state. */
    INVALID_STATE(203, SdkResultCategory.STATE_CONFLICT),

    /** The downloader service or queue cannot accept more work right now. */
    BUSY(204, SdkResultCategory.STATE_CONFLICT),

    /** The download has not completed yet, so a completed-file operation is unavailable. */
    NOT_COMPLETED(205, SdkResultCategory.STATE_CONFLICT),

    // --- Runtime failures (300..399) ---

    /** The transfer could not reach or stay connected to the network. */
    NETWORK_ERROR(300, SdkResultCategory.RUNTIME_FAILURE),

    /** The connection or a transfer read timed out. */
    TIMEOUT(301, SdkResultCategory.RUNTIME_FAILURE),

    /** The destination storage is missing, removed or not writable. */
    STORAGE_UNAVAILABLE(302, SdkResultCategory.RUNTIME_FAILURE),

    /** There is not enough free space at the destination. */
    INSUFFICIENT_STORAGE(303, SdkResultCategory.RUNTIME_FAILURE),

    /** A local read or write failed while persisting the transfer. */
    IO_ERROR(304, SdkResultCategory.RUNTIME_FAILURE),

    /** The origin answered with an HTTP error status. */
    HTTP_ERROR(305, SdkResultCategory.RUNTIME_FAILURE),

    /** The origin requires an authenticated session that the SDK request does not carry. */
    AUTH_REQUIRED(306, SdkResultCategory.RUNTIME_FAILURE),

    /** The origin or queue throttled the request; retry later. */
    RATE_LIMITED(307, SdkResultCategory.RUNTIME_FAILURE),

    /** An unexpected internal failure occurred; the request may be retried after reporting. */
    INTERNAL_ERROR(399, SdkResultCategory.RUNTIME_FAILURE),
    ;

    /** True only for [OK] and [ACCEPTED]. */
    val isSuccess: Boolean get() = category == SdkResultCategory.SUCCESS

    /** True when this code is not [isSuccess]; includes [CANCELLED]. */
    val isFailure: Boolean get() = !isSuccess

    /**
     * True when retrying the same request later may succeed without any caller change.
     * [HTTP_ERROR] is intentionally not marked retryable at code level because retryability
     * depends on the underlying status (for example 503 vs 404).
     */
    val isRetryable: Boolean
        get() = this == NETWORK_ERROR || this == TIMEOUT || this == BUSY || this == RATE_LIMITED

    companion object {
        /** Maps a wire code back to its typed result; unknown codes return `null`. */
        fun fromCode(code: Int): SdkResultCode? = entries.firstOrNull { it.code == code }
    }
}
