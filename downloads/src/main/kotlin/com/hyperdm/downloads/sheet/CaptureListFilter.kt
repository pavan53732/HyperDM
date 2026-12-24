package com.hyperdm.downloads.sheet

/** Captured-list search examines only labels and MIME types, never URLs or filesystem paths. */
data class CaptureListFilter(
    val query: String = "",
    val useRegex: Boolean = false,
    val minDurationSeconds: Int? = null,
    val maxDurationSeconds: Int? = null,
    val minSizeMiB: Double? = null,
    val maxSizeMiB: Double? = null,
    val mediaType: CaptureMediaType = CaptureMediaType.ALL,
) {
    companion object { val DEFAULT = CaptureListFilter() }
    val isValid: Boolean get() {
        val range = minDurationSeconds?.let { it in 0..86400 } != false &&
            maxDurationSeconds?.let { it in 0..86400 } != false &&
            minSizeMiB?.let { it.isFinite() && it in 0.0..1048576.0 } != false &&
            maxSizeMiB?.let { it.isFinite() && it in 0.0..1048576.0 } != false &&
            (minDurationSeconds == null || maxDurationSeconds == null || minDurationSeconds <= maxDurationSeconds) &&
            (minSizeMiB == null || maxSizeMiB == null || minSizeMiB <= maxSizeMiB)
        return range && query.length <= 200 && (!useRegex || try { Regex(query); true } catch (_: IllegalArgumentException) { false })
    }
}

enum class CaptureMediaType { ALL, VIDEO, AUDIO }

/** Only redacted labels, source types and non-secret metadata enter the searchable text. */
fun VideoGroup.matchesCaptureFilter(filter: CaptureListFilter): Boolean {
    if (!filter.isValid) return false
    val labels = listOf(hostLabel, displayName.orEmpty()) + searchLabels + qualities.map { it.label }
    val matchesType = when (filter.mediaType) {
        CaptureMediaType.ALL -> true
        CaptureMediaType.VIDEO -> (sourceType == SheetSourceType.HLS || sourceType == SheetSourceType.DASH) &&
            qualities.any { !it.resolution.isNullOrBlank() } ||
            qualities.any { (it.contentType ?: "").startsWith("video/") }
        CaptureMediaType.AUDIO -> qualities.any { (it.contentType ?: "").startsWith("audio/") }
    }
    val textMatch = filter.query.isBlank() || if (filter.useRegex) {
        Regex(filter.query, RegexOption.IGNORE_CASE).containsMatchIn(labels.joinToString(" "))
    } else labels.any { it.contains(filter.query, ignoreCase = true) }
    val durationSeconds = durationMs?.div(1000)
    val sizeMiB = (contentLength ?: estimatedSizeBytes)?.div(1048576.0)
    return matchesType && textMatch &&
        (filter.minDurationSeconds == null || durationSeconds != null && durationSeconds >= filter.minDurationSeconds) &&
        (filter.maxDurationSeconds == null || durationSeconds != null && durationSeconds <= filter.maxDurationSeconds) &&
        (filter.minSizeMiB == null || sizeMiB != null && sizeMiB >= filter.minSizeMiB) &&
        (filter.maxSizeMiB == null || sizeMiB != null && sizeMiB <= filter.maxSizeMiB)
}

internal fun CaptureListFilter.accepts(group: VideoGroup) = group.matchesCaptureFilter(this)
