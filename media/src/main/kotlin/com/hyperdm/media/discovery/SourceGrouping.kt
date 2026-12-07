package com.hyperdm.media.discovery

/**
 * Groups candidates by their origin source (page markup vs player/network observation vs
 * user-shared link) without ever mixing raw URLs into group mechanics. Each candidate belongs to
 * exactly one group, its [DiscoveryCandidate.primaryOrigin] (the first source that produced it);
 * later corroborating sources are recorded in [DiscoveryCandidate.origins] but do not move the
 * candidate between groups. See ARCHITECTURE.md "Data and ownership" / media candidate provenance.
 */
object SourceGrouping {

    /** Stable presentation order for groups. */
    val ORDER: List<SourceOrigin> = listOf(
        SourceOrigin.MARKUP,
        SourceOrigin.NETWORK,
        SourceOrigin.USER_SHARED,
    )

    /** Grouped candidates in [ORDER], with candidates in each group in first-seen order. */
    fun grouped(candidates: List<DiscoveryCandidate>): Map<SourceOrigin, List<DiscoveryCandidate>> {
        val result = LinkedHashMap<SourceOrigin, List<DiscoveryCandidate>>()
        for (origin in ORDER) {
            result[origin] = candidates.filter { it.primaryOrigin == origin }
        }
        return result
    }

    /**
     * The ordinal (1-based) of a candidate within its group, used by [RedactedLabel] to build a
     * stable short label such as `cdn.example · 2`. Ordinals are stable for a given candidate list.
     */
    fun ordinalInGroup(candidate: DiscoveryCandidate, all: List<DiscoveryCandidate>): Int {
        val peers = all.filter { it.primaryOrigin == candidate.primaryOrigin }
        val index = peers.indexOfFirst { it.key == candidate.key }
        return if (index < 0) 1 else index + 1
    }

    /** Counts per origin, preserving [ORDER]. */
    fun counts(candidates: List<DiscoveryCandidate>): Map<SourceOrigin, Int> =
        grouped(candidates).mapValues { it.value.size }
}
