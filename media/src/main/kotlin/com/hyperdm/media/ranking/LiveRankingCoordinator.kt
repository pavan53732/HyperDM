package com.hyperdm.media.ranking

import com.hyperdm.media.MediaCandidate
import kotlinx.coroutines.CancellationException

/** Identity of the tab and document a candidate list belongs to. */
data class RankingTarget(
    val tabId: String? = null,
    val documentId: String? = null,
)

/**
 * A snapshot of the saved AI-ranking configuration, without the secret itself.
 *
 * [hasCredential] is only a reference: it records that an API key is available to whoever creates
 * the transport. The key never enters this type, the ranking request, or any status text.
 */
data class LiveRankingConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val modelId: String = RankingClient.DEFAULT_MODEL_ID,
    val hasCredential: Boolean = false,
) {
    /** True when an endpoint and model are configured well enough to attempt a request. */
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && modelId.isNotBlank()
}

/**
 * Creates the transport for [config], or returns null when no usable endpoint is available.
 *
 * The implementation owns credential lookup and endpoint policy (HTTPS, redirect scope); the
 * coordinator never sees the API key.
 */
fun interface RankingTransportFactory {
    fun create(config: LiveRankingConfig): RankingTransport?
}

/** The final ranking decision for one candidate snapshot. */
sealed interface LiveRankingOutcome {
    /**
     * The model order is valid for the current snapshot. [order] lists existing opaque IDs only;
     * it can never name a candidate that was not already in the snapshot.
     */
    data class ModelApplied(val order: List<String>) : LiveRankingOutcome

    /** Model ranking was not used; the caller keeps its local ranking. */
    data class LocalFallback(val reason: LocalRankingReason) : LiveRankingOutcome
}

/**
 * Outcome plus a short, redacted status suitable for the browser UI. It never repeats the Base
 * URL, the Model ID, a candidate URL, or anything else from the request.
 */
data class LiveRankingResult(
    val outcome: LiveRankingOutcome,
    val status: String,
)

/**
 * Applies optional model ranking to one candidate snapshot without ever changing the candidate set.
 *
 * Guarantees:
 *  - A model result only reorders existing candidates by opaque ID. It cannot add or remove a
 *    candidate, supply a URL, change ad decisions, navigate the page, or start a download: the
 *    result carries IDs only, and the order is validated as a permutation of the snapshot.
 *  - The result is applied only when the tab, document, and candidate IDs still match after the
 *    response arrives. A result for an outdated tab or document is discarded and local ranking
 *    stays in effect.
 *  - The request carries only [CandidateRankingMetadata] fields, as built by
 *    [RankingRequestBuilder]. No page text, raw URL, cookie, header, or signed token is sent.
 *  - Every failure keeps local ranking and never propagates to the browser.
 *
 * [currentSnapshot] is read once before the request and again before applying the result. In the
 * app it should read the live catalog snapshot, so a navigation during the request invalidates it.
 */
class LiveRankingCoordinator(
    private val transportFactory: RankingTransportFactory,
    private val rankingClient: RankingClient = RankingClient(),
) {

    suspend fun rank(
        target: RankingTarget,
        candidates: List<MediaCandidate>,
        config: LiveRankingConfig,
        currentSnapshot: () -> CandidateSnapshot = {
            CandidateSnapshot.of(candidates, target.tabId, target.documentId)
        },
    ): LiveRankingResult {
        if (!config.enabled) return fallback(LocalRankingReason.MODEL_DISABLED)
        if (candidates.isEmpty()) return fallback(LocalRankingReason.NO_CANDIDATES)
        if (!config.isConfigured) {
            return LiveRankingResult(
                LiveRankingOutcome.LocalFallback(LocalRankingReason.MODEL_DISABLED),
                "AI ranking is not configured. Using local ranking.",
            )
        }

        val snapshot = CandidateSnapshot.of(candidates, target.tabId, target.documentId)
        val currentAtRequest = currentSnapshot()
        if (!currentAtRequest.matches(snapshot)) {
            return fallback(LocalRankingReason.OUTDATED_SNAPSHOT)
        }

        val transport = transportFactory.create(config)
            ?: return fallback(LocalRankingReason.TRANSPORT_ERROR)

        val outcome = try {
            rankingClient.rank(
                snapshot = snapshot,
                candidates = candidates,
                metadata = metadataFor(candidates),
                transport = transport,
                modelId = config.modelId,
                enabled = true,
                current = currentAtRequest,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Ranking is best-effort: a broken transport must never break the browser.
            return fallback(LocalRankingReason.TRANSPORT_ERROR)
        }

        return when (outcome) {
            is RankingOutcome.LocalRanking -> fallback(outcome.reason)
            is RankingOutcome.ModelRanking -> {
                // Re-check at apply time: the page may have changed while the model was thinking.
                if (!currentSnapshot().matches(snapshot)) {
                    fallback(LocalRankingReason.OUTDATED_SNAPSHOT)
                } else if (!isValidReorder(outcome.rankedCandidateIds, snapshot.candidateIds)) {
                    fallback(LocalRankingReason.INVALID_RESPONSE)
                } else {
                    LiveRankingResult(
                        LiveRankingOutcome.ModelApplied(outcome.rankedCandidateIds),
                        "AI ranking applied.",
                    )
                }
            }
        }
    }

    /** Local ranking order for [candidates]; the order the UI keeps on any fallback. */
    fun localOrder(candidates: List<MediaCandidate>): List<String> = rankingClient.localRank(candidates)

    /**
     * Reorders [candidates] to follow [order]. Returns [candidates] unchanged unless [order] is a
     * permutation of their IDs, so a model result can never add, remove, duplicate, or rewrite an
     * entry (including its URL).
     */
    fun applyOrder(candidates: List<MediaCandidate>, order: List<String>): List<MediaCandidate> {
        if (!isValidReorder(order, candidates.map { it.id })) return candidates
        val byId = candidates.associateBy { it.id }
        return order.map { byId.getValue(it) }
    }

    /**
     * The only data an external model receives per candidate: the fixed
     * [CandidateRankingMetadata] fields. URLs, labels, and page text are never included.
     */
    private fun metadataFor(candidates: List<MediaCandidate>): Map<String, CandidateRankingMetadata> =
        // Only the fixed fields: stream type, duration, variant count, and the browser-confirmed
        // (playback-associated) flag. URL, host label, display name, and headers stay local.
        candidates.associate { candidate ->
            candidate.id to CandidateRankingMetadata(
                candidateId = candidate.id,
                streamType = candidate.sourceType.name.lowercase(),
                durationMs = candidate.durationMs,
                qualityCount = candidate.variants.size,
                playbackAssociated = candidate.confirmed,
            )
        }

    private fun fallback(reason: LocalRankingReason): LiveRankingResult =
        LiveRankingResult(LiveRankingOutcome.LocalFallback(reason), statusFor(reason))

    private fun statusFor(reason: LocalRankingReason): String = when (reason) {
        LocalRankingReason.MODEL_DISABLED -> "AI ranking is off. Using local ranking."
        LocalRankingReason.NO_CANDIDATES -> "No media candidates. Using local ranking."
        LocalRankingReason.TRANSPORT_ERROR -> "AI ranking is unavailable. Using local ranking."
        LocalRankingReason.INVALID_RESPONSE -> "AI ranking returned an invalid response. Using local ranking."
        LocalRankingReason.OUTDATED_SNAPSHOT -> "The page changed while ranking. Using local ranking."
    }

    companion object {
        /**
         * True when [order] lists exactly the [ids] once each: same size, same distinct set, and
         * no duplicates. This rejects missing, duplicate, unknown, and extra IDs.
         */
        internal fun isValidReorder(order: List<String>, ids: List<String>): Boolean =
            order.size == ids.size &&
                order.distinct().size == order.size &&
                order.toSet() == ids.toSet()
    }
}
