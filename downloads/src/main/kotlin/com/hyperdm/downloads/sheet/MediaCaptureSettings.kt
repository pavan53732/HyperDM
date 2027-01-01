package com.hyperdm.downloads.sheet

/** Bounded non-secret sniffer and list preferences; transient search is kept separately. */
data class MediaCaptureSettings(
    val captureEnabled: Boolean = true,
    val pausedCaptureHosts: Set<String> = emptySet(),
    val skippedExtensions: Set<String> = emptySet(),
    val skippedContentTypes: Set<String> = emptySet(),
    val filter: CaptureListFilter = CaptureListFilter.DEFAULT,
    val showPageTitle: Boolean = true,
)
