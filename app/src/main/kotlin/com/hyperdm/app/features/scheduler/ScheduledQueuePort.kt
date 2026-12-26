package com.hyperdm.app.features.scheduler

import com.hyperdm.downloads.DownloadJob

/** Retry is carried across the integration seam even on the pre-DownloadOptions base. */
data class ScheduledEnqueueRequest(val job: DownloadJob, val retryOnFailure: Boolean?)
