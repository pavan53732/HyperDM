package com.hyperdm.app.features.downloadmanager

import com.hyperdm.downloads.DownloadJob

class DownloadSelection(val ids: Set<String> = emptySet()) {
    fun toggle(id: String) = DownloadSelection(if (id in ids) ids - id else ids + id)
    fun retain(jobs: List<DownloadJob>) = DownloadSelection(ids.intersect(jobs.mapTo(hashSetOf()) { it.id }))
}

data class SelectionSize(val totalBytes: Long, val knownCount: Int)

fun selectedSize(jobs: List<DownloadJob>): SelectionSize {
    val known = jobs.filter { it.totalBytes > 0 }
    return SelectionSize(
        known.fold(0L) { sum, job ->
            if (Long.MAX_VALUE - sum < job.totalBytes) Long.MAX_VALUE else sum + job.totalBytes
        },
        known.size,
    )
}
