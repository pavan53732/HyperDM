package com.hyperdm.downloads

/**
 * Decides whether an HLS/DASH transfer may be assembled from a partial set of parts.
 *
 * Safe partial merge is allowed only when more than 95% of the parts completed and at most
 * 25 parts are missing (1DM 2.7.6). The resulting output may contain gaps; the caller must
 * surface that to the user. Pure, JVM-testable.
 */
object PartialMerge {
    const val MISSING_PARTS_LIMIT = 25
    const val MIN_COMPLETION_RATIO = 0.95

    fun allowed(totalParts: Int, completedParts: Int, missingParts: Int): Boolean {
        if (totalParts <= 0) return false
        if (missingParts < 0 || missingParts > MISSING_PARTS_LIMIT) return false
        if (completedParts < 0 || completedParts > totalParts) return false
        if (completedParts + missingParts > totalParts) return false
        val ratio = completedParts.toDouble() / totalParts.toDouble()
        return ratio > MIN_COMPLETION_RATIO
    }
}
