package com.hyperdm.media.ranking

import com.hyperdm.media.MediaCandidate

/**
 * The immutable snapshot of candidates sent with a ranking request. Live results are applied only
 * when [matches] the current snapshot; any change to the tab, document, or candidate IDs makes a
 * result outdated.
 */
data class CandidateSnapshot(
    val tabId: String?,
    val documentId: String?,
    val candidateIds: List<String>,
) {
    /** Exact, case-sensitive comparison of IDs; any difference means the snapshot is stale. */
    fun matches(other: CandidateSnapshot): Boolean =
        tabId == other.tabId &&
            documentId == other.documentId &&
            candidateIds == other.candidateIds

    companion object {
        fun of(candidates: List<MediaCandidate>, tabId: String? = null, documentId: String? = null): CandidateSnapshot =
            CandidateSnapshot(tabId, documentId, candidates.map { it.id })
    }
}

/**
 * The only per-candidate metadata an external model may receive. Field set is fixed by the
 * architecture: stream type, duration, quality count, and playback association. No URL, page text,
 * or other private data can be expressed in this type.
 */
data class CandidateRankingMetadata(
    val candidateId: String,
    val streamType: String? = null,
    val durationMs: Long? = null,
    val qualityCount: Int? = null,
    val playbackAssociated: Boolean? = null,
)

/** Why the model ranking was not used and local ranking remained in effect. */
enum class LocalRankingReason {
    MODEL_DISABLED,
    NO_CANDIDATES,
    TRANSPORT_ERROR,
    INVALID_RESPONSE,
    OUTDATED_SNAPSHOT,
}

sealed interface RankingOutcome {
    /** Model ranking was valid and is applied for the current snapshot. */
    data class ModelRanking(val rankedCandidateIds: List<String>) : RankingOutcome

    /** Model ranking was not used; local ranking remains in effect. */
    data class LocalRanking(val reason: LocalRankingReason) : RankingOutcome
}

sealed interface TestConnectionResult {
    /** The model returned every synthetic candidate ID exactly once, in order. */
    data class Verified(val rankedCandidateIds: List<String>) : TestConnectionResult

    data class Failed(val reason: TestConnectionFailure, val detail: String? = null) : TestConnectionResult
}

enum class TestConnectionFailure {
    /** Endpoint unreachable, HTTP error, or non-JSON envelope. */
    TRANSPORT,

    /** The model response violated the ranking response contract. */
    RANKING_FORMAT,
}

/** Thrown by [RankingTransport] when the endpoint cannot be reached or the envelope is unusable. */
class TransportException(message: String) : Exception(message)
