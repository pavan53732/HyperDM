package com.hyperdm.media.ranking

/**
 * Synthetic candidates for Test Connection. The connection test runs the exact ranking contract
 * against these IDs, so the model response is validated without any real page data.
 */
object SyntheticCandidates {

    private val SNAPSHOT = CandidateSnapshot(
        tabId = "synthetic-tab",
        documentId = "synthetic-doc",
        candidateIds = listOf("c1", "c2", "c3"),
    )

    fun snapshot(): CandidateSnapshot = SNAPSHOT

    fun metadata(): Map<String, CandidateRankingMetadata> =
        SNAPSHOT.candidateIds.associateWith { id ->
            CandidateRankingMetadata(
                candidateId = id,
                streamType = "video",
                durationMs = when (id) {
                    "c1" -> 420_000L
                    "c2" -> 84_000L
                    else -> 3_600_000L
                },
                qualityCount = 3,
                playbackAssociated = true,
            )
        }
}
