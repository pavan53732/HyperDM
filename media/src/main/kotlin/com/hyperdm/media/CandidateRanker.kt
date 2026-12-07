package com.hyperdm.media

/**
 * Local, offline ranking of candidates the browser already observed. A short clip may be genuine,
 * so ranking only orders candidates; it never removes them.
 */
object CandidateRanker {

    fun rank(candidates: List<MediaCandidate>): List<MediaCandidate> = candidates.sortedWith(
        compareByDescending<MediaCandidate> { it.confirmed }
            .thenByDescending { it.variants.size }
            .thenByDescending { it.durationMs ?: 0L }
            .thenByDescending { it.contentLength ?: 0L },
    )
}