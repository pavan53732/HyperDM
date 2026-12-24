package com.hyperdm.app.features.notifications

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlinx.coroutines.test.runTest

class DownloadNotificationCommandRouterTest {
    @Test
    fun `routes control actions without confusing a job id with bulk actions`() = runTest {
        val events = mutableListOf<String>()
        val ports = object : DownloadNotificationCommands {
            override suspend fun resume(id: String) { events += "resume:$id" }
            override suspend fun startAll() { events += "start-all" }
            override suspend fun stopAll() { events += "stop-all" }
        }
        val router = DownloadNotificationCommandRouter(ports)

        router.dispatch(JobDownloadNotificationCommand("one", NotificationControl.RESUME))
        router.dispatch(JobDownloadNotificationCommand(null, NotificationControl.START_ALL))
        router.dispatch(JobDownloadNotificationCommand(null, NotificationControl.STOP_ALL))

        assertEquals(listOf("resume:one", "start-all", "stop-all"), events)
    }
}
