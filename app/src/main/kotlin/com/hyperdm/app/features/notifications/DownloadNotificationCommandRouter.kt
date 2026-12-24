package com.hyperdm.app.features.notifications

/** The service adapter supplies known queue operations; no guessed resume API is invoked. */
interface DownloadNotificationCommands {
    suspend fun resume(id: String)
    suspend fun startAll()
    suspend fun stopAll()
}

data class JobDownloadNotificationCommand(val jobId: String?, val control: NotificationControl)

class DownloadNotificationCommandRouter(private val commands: DownloadNotificationCommands) {
    suspend fun dispatch(command: JobDownloadNotificationCommand) = when (command.control) {
        NotificationControl.RESUME -> commands.resume(requireNotNull(command.jobId))
        NotificationControl.START_ALL -> commands.startAll()
        NotificationControl.STOP_ALL -> commands.stopAll()
        else -> Unit
    }
}
