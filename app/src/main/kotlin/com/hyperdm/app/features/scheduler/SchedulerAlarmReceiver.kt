package com.hyperdm.app.features.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint

/**
 * Receives exact alarms scheduled by [SchedulerStore] and hands off to [SchedulerRunService],
 * which runs the due scheduled jobs off the main thread. The receiver itself does no work.
 */
class SchedulerAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        context.startForegroundService(Intent(context, SchedulerRunService::class.java))
    }
}
