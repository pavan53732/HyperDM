package com.hyperdm.media

import com.hyperdm.core.media.MediaObservation
import java.net.URI

/** Captured links explicitly excluded by the user, plus stream segments that are never standalone media. */
data class MediaSnifferSkip(
    val extensions: Set<String> = emptySet(),
    val contentTypes: Set<String> = emptySet(),
) {
    fun allows(observation: MediaObservation): Boolean {
        if (isStreamSegment(observation)) return false
        val path = runCatching { URI(observation.url).path.orEmpty().lowercase() }.getOrDefault("")
        val extension = path.substringAfterLast('.', "")
        val type = observation.contentType.orEmpty().substringBefore(';').trim().lowercase()
        return extensions.none { it.trim().trimStart('.').equals(extension, true) || it.trim().equals(type, true) } &&
            contentTypes.none { it.trim().trimStart('.').equals(extension, true) || it.trim().equals(type, true) }
    }

    fun allows(candidate: MediaCandidate) = allows(MediaObservation(
url = candidate.url, contentType = candidate.contentType, statusCode = 200,
        tabId = candidate.tabId, documentId = candidate.documentId, contentDisposition = null, resourceType = null, contentLength = candidate.contentLength,
    ))

    companion object {
        fun isStreamSegment(observation: MediaObservation): Boolean {
            val path = runCatching { URI(observation.url).path.orEmpty().lowercase() }.getOrDefault("")
            val type = observation.contentType.orEmpty().substringBefore(';').trim().lowercase()
            return type == "video/mp2t" || type == "video/iso.segment" || path.endsWith(".ts") || path.endsWith(".m4s") ||
                Regex("/(?:seg|segment|chunk|fragment|frag|part)[-_]?\\d+(?:[-_.][^/]*)?$").containsMatchIn(path) &&
                path.substringAfterLast('.', "") in setOf("ts", "m4s", "m2ts", "cmfv", "cmfa")
        }
    }
}
