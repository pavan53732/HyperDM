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
)