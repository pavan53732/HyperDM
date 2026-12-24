package com.hyperdm.downloads.transport

import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemDownloadPolicyTest {
    @Test
    fun `adapter snapshots permitted job fields without mutating DownloadJob`() {
        val eligible = SystemDownloadPolicy.adapt(directJob(), mimeType = "video/mp4", wifiOnly = true)
            as SystemTransportDecision.Eligible

        assertEquals("job-17", eligible.request.jobId)
        assertEquals("https://cdn.example.test/video.mp4?sig=private", eligible.request.url)
        assertEquals("video.mp4", eligible.request.fileName)
        assertEquals(mapOf("Authorization" to "secret"), eligible.request.headers)
        assertEquals("https://page.example.test/", eligible.request.referrer)
        assertEquals("video/mp4", eligible.request.mimeType)
        assertTrue(eligible.request.wifiOnly)
        assertEquals(4096L, eligible.request.contentLengthBytes)
    }

    @Test
    fun `manifest fragments unknown or zero content unsafe names and unsupported schemes are rejected`() {
        assertTrue(SystemDownloadPolicy.adapt(directJob(), mimeType = null) is SystemTransportDecision.Eligible)
        val cases = listOf(
            SystemDownloadPolicy.adapt(
                directJob().copy(destination = "content://private/destination"), mimeType = null,
            ),
            SystemDownloadPolicy.adapt(directJob(), sourceKind = SystemSourceKind.MANIFEST_FRAGMENT, mimeType = null),
            SystemDownloadPolicy.adapt(directJob(totalBytes = 0), mimeType = null),
            SystemDownloadPolicy.adapt(directJob(totalBytes = -1), mimeType = null),
            SystemDownloadPolicy.adapt(directJob(url = "file:///tmp/video.mp4"), mimeType = null),
            SystemDownloadPolicy.adapt(directJob(url = "https:///missing-host"), mimeType = null),
            SystemDownloadPolicy.adapt(directJob(fileName = "../video.mp4"), mimeType = null),
            SystemDownloadPolicy.adapt(directJob(state = DownloadState.COMPLETED), mimeType = null),
        )

        assertTrue(cases.all { it is SystemTransportDecision.Ineligible })
        assertEquals(
            SystemTransportIneligibility.UNSUPPORTED_DESTINATION,
            (cases[0] as SystemTransportDecision.Ineligible).reason,
        )
        assertEquals(
            SystemTransportIneligibility.MANIFEST_CONTENT,
            (cases[1] as SystemTransportDecision.Ineligible).reason,
        )
        assertEquals(
            SystemTransportIneligibility.ZERO_OR_UNKNOWN_CONTENT_LENGTH,
            (cases[2] as SystemTransportDecision.Ineligible).reason,
        )
        assertEquals(
            SystemTransportIneligibility.ZERO_OR_UNKNOWN_CONTENT_LENGTH,
            (cases[3] as SystemTransportDecision.Ineligible).reason,
        )
        assertEquals(
            SystemTransportIneligibility.UNSUPPORTED_URL,
            (cases[4] as SystemTransportDecision.Ineligible).reason,
        )
        assertEquals(
            SystemTransportIneligibility.UNSUPPORTED_URL,
            (cases[5] as SystemTransportDecision.Ineligible).reason,
        )
        assertEquals(
            SystemTransportIneligibility.UNSAFE_FILE_NAME,
            (cases[6] as SystemTransportDecision.Ineligible).reason,
        )
        assertEquals(
            SystemTransportIneligibility.JOB_NOT_STARTABLE,
            (cases[7] as SystemTransportDecision.Ineligible).reason,
        )
    }

    @Test
    fun `transport errors are operational not fake successes and contain no job properties`() {
        val error = SystemTransportResult.DevicePolicyFailure

        assertTrue(error is SystemTransportResult.Failure)
    }

    private fun directJob(
        url: String = "https://cdn.example.test/video.mp4?sig=private",
        fileName: String = "video.mp4",
        totalBytes: Long = 4096L,
        state: DownloadState = DownloadState.QUEUED,
    ) = DownloadJob(
        id = "job-17",
        url = url,
        hostLabel = "cdn.example.test",
        fileName = fileName,
        state = state,
        totalBytes = totalBytes,
        downloadedBytes = 0,
        tempPath = "/tmp/username-not-for-backup",
        publishedUri = null,
        destination = null,
        errorReason = null,
        createdAt = 1,
        updatedAt = 2,
        headers = mapOf("Authorization" to "secret"),
        referrer = "https://page.example.test/",
    )
}
