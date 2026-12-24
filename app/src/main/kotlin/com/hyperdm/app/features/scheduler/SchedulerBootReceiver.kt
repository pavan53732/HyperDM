package com.hyperdm.app.features.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/**
 * Restores scheduled alarms after a reboot or an app update (2.19.2, 2.19.4). The system
 * drops AlarmManager registrations on reboot; the jobs themselves are persisted in DataStore,
 * so [SchedulerRunService] re-registers every alarm and runs anything already due.
 */
class SchedulerBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != Intent.ACTION_TIME_CHANGED
        ) {
            return
        }
        ContextCompat.startForegroundService(
            context,
            Intent(context, SchedulerRunService::class.java)
                .setAction(SchedulerRunService.ACTION_RESCHEDULE),
        )
    }
}
