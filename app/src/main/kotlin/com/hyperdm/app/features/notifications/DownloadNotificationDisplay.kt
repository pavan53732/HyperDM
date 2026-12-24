package com.hyperdm.app.features.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import androidx.core.app.NotificationCompat
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import com.hyperdm.app.R

object DownloadNotificationChannels {
    const val TRANSIENT = "downloads_transient_wave6"
    const val COMPLETED = "downloads_completed_wave6"
    const val FOREGROUND = "downloads_service_wave6"
    const val SCHEDULER = "downloads_scheduler_wave6"
    const val OTHER = "downloads_other_wave6"

    fun ensure(context: Context) {
        val manager=context.getSystemService(NotificationManager::class.java)
        listOf(
            NotificationChannel(TRANSIENT,context.getString(R.string.downloads_notification_channel_progress),NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(COMPLETED,context.getString(R.string.downloads_notification_channel_completions),NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(FOREGROUND,context.getString(R.string.downloads_notification_channel_service),NotificationManager.IMPORTANCE_MIN),
            NotificationChannel(SCHEDULER,context.getString(R.string.downloads_notification_channel_scheduler),NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(OTHER,context.getString(R.string.downloads_notification_channel_other),NotificationManager.IMPORTANCE_DEFAULT),
        ).forEach{manager.createNotificationChannel(it)}
    }
}

class DownloadNotificationPreferences(context: Context) {
    private val prefs:SharedPreferences=context.getSharedPreferences("downloads_notification_display",Context.MODE_PRIVATE)
    fun setShowOnLockScreen(show:Boolean){prefs.edit().putBoolean("lockscreen",show).apply()}
    fun lockScreenVisibility():Int=if(prefs.getBoolean("lockscreen",false))
        NotificationCompat.VISIBILITY_PUBLIC else NotificationCompat.VISIBILITY_SECRET
}

/** API 35+ requires an affirmative idle message instead of a stale 100% notification. */
object DownloadNotificationIdlePolicy {
    fun stopForeground(items:List<DownloadJob>,api:Int):Boolean=
        api>=35&&items.none{it.state in activeStates}
    private val activeStates=setOf(
        DownloadState.QUEUED, DownloadState.RUNNING, DownloadState.PAUSED,
        DownloadState.RETRY_PENDING, DownloadState.FINALIZING, DownloadState.HELD,
    )
}
