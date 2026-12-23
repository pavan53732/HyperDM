package com.hyperdm.app.features.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/**
 * Receives exact alarms scheduled by [SchedulerStore] and hands off to [SchedulerRunService],
 * which runs the due scheduled jobs off the main thread. The receiver itself does no work.
 */
class SchedulerAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ContextCompat.startForegroundService(
            context,
            Intent(context, SchedulerRunService::class.java)
                .setAction(SchedulerRunService.ACTION_RUN_DUE),
        )
    }

    companion object {
        const val EXTRA_JOB_ID = "hyperdm.scheduler.job_id"
    }
}
