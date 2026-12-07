package com.hyperdm.media.ranking

import com.hyperdm.media.CandidateRanker
import com.hyperdm.media.MediaCandidate

/**
 * Orchestrates ranking for both Test Connection and live ranking.
 *
 * Live ranking:
 *  - model disabled or no candidates -> local ranking stays in effect;
 *  - any transport failure -> local ranking stays in effect;
 *  - invalid response (violates the ranking contract) -> local ranking stays in effect;
 *  - result applied only when the request snapshot still matches the current tab/document/candidates.
 *
 * Test Connection uses synthetic candidates ([SyntheticCandidates]) and reports a ranking-format
 * failure when the model response violates the contract. Assignment 17 (AI settings UI) consumes
 * [testConnection] and [parseRankedIds] and owns the draft-revision staleness bookkeeping.
 */
class RankingClient(
    private val parser: RankParser = RankParser,
    private val builder: RankingRequestBuilder = RankingRequestBuilder(),
    private val localRanker: (List<MediaCandidate>) -> List<MediaCandidate> = CandidateRanker::rank,
) {

    /**
     * Live ranking with local fallback. [current] is the snapshot at apply time; results are
     * discarded when it no longer matches the [snapshot] the request was built from.
     *
     * @param transport null means no model transport is wired; local ranking is used.
     */
    suspend fun rank(
        snapshot: CandidateSnapshot,
        candidates: List<MediaCandidate>,
        metadata: Map<String, CandidateRankingMetadata> = emptyMap(),
        transport: RankingTransport? = null,
        modelId: String = DEFAULT_MODEL_ID,
        enabled: Boolean = true,
        current: CandidateSnapshot = snapshot,
    ): RankingOutcome {
        if (!enabled) return RankingOutcome.LocalRanking(LocalRankingReason.MODEL_DISABLED)
        if (snapshot.candidateIds.isEmpty()) return RankingOutcome.LocalRanking(LocalRankingReason.NO_CANDIDATES)
        if (!current.matches(snapshot)) return RankingOutcome.LocalRanking(LocalRankingReason.OUTDATED_SNAPSHOT)
        if (transport == null) return RankingOutcome.LocalRanking(LocalRankingReason.TRANSPORT_ERROR)

        val request = builder.build(modelId, snapshot, metadata)
        val content = try {
            transport.postChatCompletion(request)
        } catch (e: TransportException) {
            return RankingOutcome.LocalRanking(LocalRankingReason.TRANSPORT_ERROR)
        }
        val ids = try {
            parser.parse(content, snapshot.candidateIds)
        } catch (e: RankingFormatException) {
            return RankingOutcome.LocalRanking(LocalRankingReason.INVALID_RESPONSE)
        }
        return RankingOutcome.ModelRanking(ids)
    }

    /**
     * Tests the configured endpoint with synthetic candidates. Returns [TestConnectionResult.Verified]
     * only when the model returned every supplied synthetic ID exactly once, in order; a contract
     * violation is reported as [TestConnectionFailure.RANKING_FORMAT].
     */
    suspend fun testConnection(
        transport: RankingTransport,
        modelId: String = DEFAULT_MODEL_ID,
        snapshot: CandidateSnapshot = SyntheticCandidates.snapshot(),
        metadata: Map<String, CandidateRankingMetadata> = SyntheticCandidates.metadata(),
    ): TestConnectionResult {
        if (snapshot.candidateIds.isEmpty()) {
            return TestConnectionResult.Failed(TestConnectionFailure.TRANSPORT, "No candidate ids supplied")
        }
        val request = builder.build(modelId, snapshot, metadata)
        val content = try {
            transport.postChatCompletion(request)
        } catch (e: TransportException) {
            return TestConnectionResult.Failed(TestConnectionFailure.TRANSPORT, e.message)
        }
        return try {
            TestConnectionResult.Verified(parser.parse(content, snapshot.candidateIds))
        } catch (e: RankingFormatException) {
            TestConnectionResult.Failed(TestConnectionFailure.RANKING_FORMAT, e.message)
        }
    }

    /** Strict contract parser, exposed for consumers that validate responses directly. */
    fun parseRankedIds(content: String, candidateIds: List<String>): List<String> =
        parser.parse(content, candidateIds)

    /** The default local ranking order, used when model ranking is off or unavailable. */
    fun localRank(candidates: List<MediaCandidate>): List<String> =
        localRanker(candidates).map { it.id }

    companion object {
        const val DEFAULT_MODEL_ID = "hyperdm-ranking"
    }
}
