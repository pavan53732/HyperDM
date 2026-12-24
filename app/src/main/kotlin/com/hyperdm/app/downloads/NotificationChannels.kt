package com.hyperdm.app.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.hyperdm.app.R

/**
 * Separate notification channels (2.20.1): download progress, background service start/sync,
 * and scheduled-download events. Lock-screen visibility is shared by all channels and off by
 * default (2.20.7): the channel is secret unless the user turns the lock-screen option on.
 */
object NotificationChannels {

    /** Download progress and controls. Name and id are pinned by existing tests. */
    const val DOWNLOADS = "hyperdm_downloads"

    /** Foreground service start/sync notices, such as a scheduled run in progress. */
    const val SERVICE = "hyperdm_service"

    /** Scheduled-download events, such as a scheduled link that is ready to open. */
    const val EVENTS = "hyperdm_events"

    const val DOWNLOAD_GROUP = "hyperdm_downloads_group"

    /** Channel lock-screen visibility for the saved option. */
    fun visibility(showOnLockScreen: Boolean): Int =
        if (showOnLockScreen) Notification.VISIBILITY_PUBLIC else Notification.VISIBILITY_SECRET

    /** Creates (or updates the visibility of) every channel. Safe to call repeatedly. */
    fun createAll(context: Context, showOnLockScreen: Boolean) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val visibility = visibility(showOnLockScreen)
        manager.createNotificationChannel(
            NotificationChannel(
                DOWNLOADS,
                context.getString(R.string.notification_channel_downloads),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { lockscreenVisibility = visibility },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                SERVICE,
                context.getString(R.string.notification_channel_service),
                NotificationManager.IMPORTANCE_MIN,
            ).apply { lockscreenVisibility = visibility },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                EVENTS,
                context.getString(R.string.notification_channel_events),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { lockscreenVisibility = visibility },
        )
    }

    /** Applies a changed lock-screen option to the existing channels at once. */
    fun syncLockScreenVisibility(context: Context, showOnLockScreen: Boolean) {
        createAll(context, showOnLockScreen)
    }
}
