package com.hyperdm.app.features.notifications

import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState

/** Rendering-independent notification state, including lifecycle and lock-screen policy. */
class DownloadNotificationPlanner(private val showOnLockScreen: Boolean = false) {
    fun plan(downloads: List<DownloadJob>): DownloadNotificationModel {
        val active = downloads.filter { it.state in transferStates }
        val total = active.sumOf { it.totalBytes.coerceAtLeast(0) }
        val transferBytes = active.sumOf { it.downloadedBytes.coerceAtLeast(0) }
        val progress = if (total > 0) ((transferBytes * 100) / total).toInt().coerceIn(0, 100) else null
        val controls = if (active.isEmpty()) emptyList() else listOf(
            NotificationControl.START_ALL,
            NotificationControl.STOP_ALL,
        )
        val activeIds = active.mapTo(linkedSetOf()) { it.id }
        val inactiveIds = downloads.mapTo(linkedSetOf()) { it.id }.apply { removeAll(activeIds) }
        return DownloadNotificationModel(
            summary = SummaryNotification(
                channel = NotificationChannelKind.DOWNLOADS,
                progressPercent = progress,
                visibleOnLockScreen = showOnLockScreen,
                controls = controls,
            ),
            jobs = active.map { job ->
                JobNotification(
                    id = job.id,
                    state = job.state,
                    progressPercent = if (job.totalBytes > 0) {
                        ((job.downloadedBytes.coerceAtLeast(0) * 100) / job.totalBytes).toInt().coerceIn(0, 100)
                    } else null,
                    actions = when (job.state) {
                        DownloadState.PAUSED -> listOf(NotificationControl.RESUME, NotificationControl.CANCEL)
                        DownloadState.RETRY_PENDING, DownloadState.FINALIZING ->
                            listOf(NotificationControl.PAUSE, NotificationControl.CANCEL)
                        else -> listOf(NotificationControl.CANCEL)
                    },
                )
            },
            showIdleMessage = active.isEmpty(),
            cancelNotificationIds = (previousJobIds + inactiveIds) - activeIds,
        ).also { previousJobIds = activeIds }
    }

    fun startAllRequested() = trackedCommand(NotificationControl.START_ALL)
    fun stopAllRequested() = trackedCommand(NotificationControl.STOP_ALL)
    fun command(id: String, control: NotificationControl) = trackedCommand(control, id)
    fun persistentCommands() = setOf(NotificationControl.START_ALL, NotificationControl.STOP_ALL)

    private var previousJobIds: Set<String> = emptySet()

    private fun trackedCommand(control: NotificationControl, id: String? = null): NotificationCommand =
        NotificationCommand(id, control)

    private companion object {
        val transferStates = setOf(
            DownloadState.QUEUED, DownloadState.RUNNING, DownloadState.PAUSED,
            DownloadState.FINALIZING, DownloadState.RETRY_PENDING,
        )
    }
}

data class DownloadNotificationModel(
    val summary: SummaryNotification,
    val jobs: List<JobNotification>,
    val showIdleMessage: Boolean,
    val cancelNotificationIds: Set<String>,
)

data class SummaryNotification(
    val channel: NotificationChannelKind,
    val progressPercent: Int?,
    val visibleOnLockScreen: Boolean,
    val controls: List<NotificationControl>,
)

data class JobNotification(
    val id: String,
    val state: DownloadState,
    val progressPercent: Int?,
    val actions: List<NotificationControl>,
)

data class NotificationCommand(val jobId: String?, val control: NotificationControl)

enum class NotificationControl { PAUSE, RESUME, CANCEL, START_ALL, STOP_ALL }
enum class NotificationChannelKind { DOWNLOADS, OTHER }
