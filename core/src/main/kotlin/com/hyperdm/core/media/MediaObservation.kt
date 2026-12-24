package com.hyperdm.core.media

/**
 * A media response the browser observed during normal navigation or playback.
 *
 * The native media catalog turns these into candidates. [tabId] is the engine tab identifier the
 * observation came from; attribution is validated before a candidate is confirmed.
 */
data class MediaObservation(
    val url: String,
    val contentType: String?,
    val statusCode: Int,
    val tabId: String?,
    val documentId: String?,
    val contentLength: Long?,
    val contentDisposition: String?,
    val resourceType: String?,
    /** Raw `Content-Range` header when present (e.g. `bytes 0-230399/104857600`). */
    val contentRange: String? = null,
    /** Full resource size parsed from `Content-Range`, distinct from a partial chunk length. */
    val totalLength: Long? = null,
    /** True when the extension identified a streaming segment rather than a standalone video. */
    val isSegment: Boolean = false,
)