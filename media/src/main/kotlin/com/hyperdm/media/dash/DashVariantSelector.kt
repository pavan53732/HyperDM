package com.hyperdm.media.dash

/**
 * Selects the best representation for a quality context. "Best" means the highest-bandwidth
 * representation that still fits the caps, with resolution used to break ties; when no compliant
 * representation exists, the closest available one is chosen and [DashSelection.exceededCap] is
 * set so the UI can explain the choice. Representations without a declared resolution count as
 * conforming for a height cap (they cannot be compared, so they stay eligible).
 */
object DashVariantSelector {

    private val byQuality = compareBy<DashRepCandidate> { it.representation.bandwidth }
        .thenBy { it.representation.height ?: 0 }

    /**
     * @throws IllegalArgumentException when [candidates] is empty.
     */
    fun select(candidates: List<DashRepCandidate>, quality: DashQualityContext): DashSelection {
        require(candidates.isNotEmpty()) { "Cannot select from an empty representation list" }

        val maxHeight = quality.maxHeight
        val withinHeight = if (maxHeight == null) {
            candidates
        } else {
            candidates.filter { it.representation.height == null || it.representation.height <= maxHeight }
        }
        val heightPool = withinHeight.ifEmpty { candidates }

        val maxBandwidth = quality.maxBandwidthBps
        val best = if (maxBandwidth == null) {
            heightPool.maxWith(byQuality)
        } else {
            val underBudget = heightPool.filter { it.representation.bandwidth <= maxBandwidth }
            if (underBudget.isNotEmpty()) {
                underBudget.maxWith(byQuality)
            } else {
                heightPool.minWith(compareBy { it.representation.bandwidth })
            }
        }

        val exceeded = (maxHeight != null && best.representation.height != null &&
            best.representation.height > maxHeight) ||
            (maxBandwidth != null && best.representation.bandwidth > maxBandwidth)

        return DashSelection(candidate = best, exceededCap = exceeded)
    }
}
