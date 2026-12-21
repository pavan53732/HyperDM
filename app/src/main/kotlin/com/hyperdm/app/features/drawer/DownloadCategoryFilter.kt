package com.hyperdm.app.features.drawer

import com.hyperdm.downloads.DownloadJob

/**
 * Category filter over download jobs. Kept as an interface so the downloads stream can
 * supply an implementation without depending on the drawer UI, matching the contract in
 * `docs/1DM_DEPTH_PARITY.md` (with Hermes's `DownloadCategory` enum, not Buff's proposed
 * duplicate enum).
 */
interface DownloadCategoryFilter {
    fun filter(
        jobs: List<DownloadJob>,
        category: DownloadCategory,
        query: String = "",
    ): List<DownloadJob>

    fun counts(jobs: List<DownloadJob>): Map<DownloadCategory, Int>
}

/** Default implementation: extension-based category match plus a file-name/host query. */
class DefaultDownloadCategoryFilter : DownloadCategoryFilter {

    override fun filter(
        jobs: List<DownloadJob>,
        category: DownloadCategory,
        query: String,
    ): List<DownloadJob> {
        val q = query.trim()
        return jobs
            .filter { job ->
                job.matchesCategory(category) && (
                    q.isBlank() ||
                        job.fileName.contains(q, ignoreCase = true) ||
                        job.hostLabel.contains(q, ignoreCase = true)
                    )
            }
            .sortedByDescending { it.updatedAt }
    }

    override fun counts(jobs: List<DownloadJob>): Map<DownloadCategory, Int> =
        DownloadCategory.entries.associateWith { category ->
            jobs.count { it.matchesCategory(category) }
        }
}
