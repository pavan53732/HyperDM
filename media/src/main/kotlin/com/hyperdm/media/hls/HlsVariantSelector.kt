package com.hyperdm.media.hls

/**
 * Selects the best variant for a quality context. "Best" means the highest bandwidth variant
 * that still fits the caps, with resolution used to break ties; when no compliant variant
 * exists, the closest available one is chosen and [HlsSelection.exceededCap] is set so the UI
 * can explain the choice. Variants without a declared resolution count as conforming for a
 * height cap (they cannot be compared, so they stay eligible).
 */
object HlsVariantSelector {

    private val byQuality = compareBy<HlsVariant> { it.bandwidth }
        .thenBy { it.resolutionHeight ?: 0 }

    /**
     * @throws IllegalArgumentException when [variants] is empty.
     */
    fun select(variants: List<HlsVariant>, quality: HlsQualityContext): HlsSelection {
        require(variants.isNotEmpty()) { "Cannot select from an empty variant list" }

        val maxHeight = quality.maxHeight
        val withinHeight = if (maxHeight == null) {
            variants
        } else {
            variants.filter { it.resolutionHeight == null || it.resolutionHeight <= maxHeight }
        }
        val heightPool = withinHeight.ifEmpty { variants }

        val maxBandwidth = quality.maxBandwidthBps
        val best = if (maxBandwidth == null) {
            heightPool.maxWith(byQuality)
        } else {
            val underBudget = heightPool.filter { it.bandwidth <= maxBandwidth }
            if (underBudget.isNotEmpty()) {
                underBudget.maxWith(byQuality)
            } else {
                heightPool.minWith(compareBy { it.bandwidth })
            }
        }

        val exceeded = (maxHeight != null && best.resolutionHeight != null && best.resolutionHeight > maxHeight) ||
            (maxBandwidth != null && best.bandwidth > maxBandwidth)

        return HlsSelection(variant = best, exceededCap = exceeded)
    }
}
