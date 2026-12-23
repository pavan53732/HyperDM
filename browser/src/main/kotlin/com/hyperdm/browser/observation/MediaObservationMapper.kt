package com.hyperdm.browser.observation

import com.hyperdm.core.media.MediaObservation
import java.net.URI

/**
 * Pure JVM mapper for the extension's `media` response message.
 *
 * Only response metadata is carried: no page body, cookies, headers or credentials. The mapper
 * normalizes negative sizes and derives a full resource size from [contentRange] when the
 * extension did not supply [totalLength], so a partial HTTP 206 range response is never mistaken
 * for the whole video. [isSegment] flags streaming chunks that must not become standalone videos.
 */
internal object MediaObservationMapper {

    fun map(
        kind: String?,
        url: String?,
        contentType: String?,
        statusCode: Int?,
        tabId: String?,
        documentId: String?,
        contentLength: Long?,
        contentRange: String?,
        totalLength: Long?,
        isSegment: Boolean,
        contentDisposition: String?,
        resourceType: String?,
    ): MediaObservation? {
        if (kind != "media") return null
        val trimmed = url?.trim() ?: return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank()) return null
        val code = statusCode ?: return null
        val range = contentRange?.trim()?.takeIf { it.isNotEmpty() }
        return MediaObservation(
            url = trimmed,
            contentType = contentType?.trim()?.takeIf { it.isNotEmpty() },
            statusCode = code,
            tabId = tabId,
            documentId = documentId,
            contentLength = contentLength?.takeIf { it > 0L },
            contentDisposition = contentDisposition,
            resourceType = resourceType,
            contentRange = range,
            totalLength = totalLength?.takeIf { it > 0L } ?: totalFromContentRange(range),
            isSegment = isSegment,
        )
    }

    /** Parses `bytes 0-230399/104857600` to `104857600`; an unknown total returns null. */
    private fun totalFromContentRange(range: String?): Long? {
        if (range == null) return null
        val suffix = range.substringAfterLast('/', missingDelimiterValue = "").trim()
        return suffix.toLongOrNull()?.takeIf { it > 0L }
    }

}
