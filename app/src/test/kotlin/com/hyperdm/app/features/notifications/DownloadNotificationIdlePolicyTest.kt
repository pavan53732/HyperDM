package com.hyperdm.app.features.notifications

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import org.junit.Test

class DownloadNotificationIdlePolicyTest {
    @Test
    fun api35IdleRequiresExplicitAcknowledgmentAndVisibilityIsSeparate() {
        assertThat(DownloadNotificationIdlePolicy.stopForeground(emptyList(), 35)).isTrue()
        assertThat(DownloadNotificationIdlePolicy.stopForeground(listOf(job(DownloadState.RUNNING)), 35)).isFalse()
        assertThat(DownloadNotificationIdlePolicy.stopForeground(listOf(job(DownloadState.COMPLETED)), 35)).isTrue()
        assertThat(DownloadNotificationIdlePolicy.stopForeground(emptyList(), 34)).isFalse()
    }

    private fun job(state: DownloadState) = DownloadJob(
        id = "id", url = "https://example.com/file", hostLabel = "example.com", fileName = "name",
        state = state, totalBytes = 0, downloadedBytes = 0, tempPath = null, publishedUri = null,
        destination = null, errorReason = null, createdAt = 0, updatedAt = 0,
    )
}
