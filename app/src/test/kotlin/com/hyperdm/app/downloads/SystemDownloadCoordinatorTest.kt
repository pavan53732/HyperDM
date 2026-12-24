package com.hyperdm.app.downloads

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.transport.SystemDownloadRequest
import com.hyperdm.downloads.transport.SystemSourceKind
import com.hyperdm.downloads.transport.SystemTransferState
import com.hyperdm.downloads.transport.SystemTransportIneligibility
import com.hyperdm.downloads.transport.SystemTransportResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class SystemDownloadCoordinatorTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun reset() {
        context.getSharedPreferences("wave5_system_downloads", Context.MODE_PRIVATE).edit().clear().commit()
        SystemDownloadCompletionHub.active.set(null)
    }

    @Test
    fun `eligible handoff is submitted once and opaque ID recovers status`() = runTest {
        val gateway = FakeGateway()
        val statuses = mutableListOf<com.hyperdm.downloads.transport.SystemDownloadStatus>()
        val coordinator = create(gateway, statuses)
        val submitted = coordinator.submit(job(id = "opaque-job-id"), mimeType = "video/mp4")

        assertEquals(SystemTransportResult.Submitted(101), submitted)
        assertEquals("https://cdn.example.test/video.mp4", gateway.lastRequest?.url)
        assertEquals("opaque-job-id", coordinator.status("opaque-job-id").jobId)
        assertEquals(SystemTransportResult.Submitted(101), coordinator.submit(gateway.lastRequest!!))
        assertEquals(1, gateway.enqueueCount)
        assertEquals("opaque-missing", coordinator.status("opaque-missing").jobId)
        assertEquals(SystemTransferState.MISSING, coordinator.status("opaque-missing").state)

        gateway.snapshot = gateway.snapshot.copy(status = DownloadManager.STATUS_SUCCESSFUL, bytesSoFar = 4_096)
        coordinator.onDownloadComplete(101)
        assertEquals(SystemTransferState.COMPLETED, statuses.single().state)
        assertEquals(4_096, statuses.single().downloadedBytes)
        assertEquals(setOf("jobId", "downloadedBytes", "totalBytes", "state", "platformReason"),
            statuses.single().javaClass.declaredFields.map { it.name }.toSet())
    }

    @Test
    fun `completion broadcast is durably replayed for a fresh application coordinator`() = runTest {
        val gateway = FakeGateway()
        val firstStatuses = mutableListOf<com.hyperdm.downloads.transport.SystemDownloadStatus>()
        val first = create(gateway, firstStatuses)
        first.submit(job(), mimeType = null)
        gateway.snapshot = gateway.snapshot.copy(status = DownloadManager.STATUS_SUCCESSFUL)
        gateway.lastRequest = null
        // Receiver can run before app dependency initialization has recreated the coordinator.
        SystemDownloadCompletionHub.active.set(null)
        SystemDownloadCompleteReceiver().onReceive(context, Intent(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
            .putExtra(DownloadManager.EXTRA_DOWNLOAD_ID, 101L))
        val persisted = context.getSharedPreferences("wave5_system_downloads", Context.MODE_PRIVATE)
        assertTrue(persisted.getBoolean("pending_download_101", false))
        gateway.lastRequest = SystemDownloadRequest(
            "opaque-job-id", "https://cdn.example.test/video.mp4", "video.mp4", 4_096,
        )

        val restoredStatuses = mutableListOf<com.hyperdm.downloads.transport.SystemDownloadStatus>()
        create(gateway, restoredStatuses)
        runCurrent()
        assertEquals("opaque-job-id", restoredStatuses.single().jobId)
        assertEquals(SystemTransferState.COMPLETED, restoredStatuses.single().state)
        assertFalse(context.getSharedPreferences("wave5_system_downloads", Context.MODE_PRIVATE)
            .getBoolean("pending_download_101", false))
    }

    @Test
    fun `policy failure and manifest rejection never report a successful fallback`() = runTest {
        val gateway = FakeGateway(devicePolicyFailure = true)
        val coordinator = create(gateway, mutableListOf())

        assertEquals(SystemTransportResult.DevicePolicyFailure, coordinator.submit(job(), mimeType = null))
        val result = coordinator.submit(job(), SystemSourceKind.MANIFEST_FRAGMENT, null) as SystemTransportResult.Ineligible
        assertEquals(SystemTransportIneligibility.MANIFEST_CONTENT, result.reason)
        assertTrue(coordinator.setEnabled(true))
        assertTrue(coordinator.enabled.first())
        assertFalse(coordinator.cancel("not-enqueued"))
    }

    private fun create(
        gateway: FakeGateway,
        statuses: MutableList<com.hyperdm.downloads.transport.SystemDownloadStatus>,
    ) = SystemDownloadCoordinator(
        context = context,
        applicationScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher()),
        gateway = gateway,
        onStatusChanged = { statuses += it },
    )

    private fun job(id: String = "opaque-job-id") = DownloadJob(
        id = id,
        url = "https://cdn.example.test/video.mp4",
        hostLabel = "cdn.example.test",
        fileName = "video.mp4",
        state = DownloadState.QUEUED,
        totalBytes = 4_096,
        downloadedBytes = 0,
        tempPath = null,
        publishedUri = null,
        destination = null,
        errorReason = null,
        createdAt = 1,
        updatedAt = 2,
    )
}

private class FakeGateway(
    private val devicePolicyFailure: Boolean = false,
) : SystemDownloadGateway {
    var lastRequest: SystemDownloadRequest? = null
    var enqueueCount = 0
    var snapshot = AndroidDownloadSnapshot(DownloadManager.STATUS_RUNNING, 0, 4_096, 0)

    override fun enqueue(request: SystemDownloadRequest): Long {
        if (devicePolicyFailure) throw SecurityException("No service test marker")
        lastRequest = request
        enqueueCount++
        return 101L
    }

    override fun query(platformId: Long): AndroidDownloadSnapshot? =
        snapshot.takeIf { lastRequest != null && platformId == 101L }

    override fun remove(platformId: Long): Boolean {
        lastRequest = null
        return platformId == 101L
    }

    override fun showSavedDownloads(): Boolean = true
}
