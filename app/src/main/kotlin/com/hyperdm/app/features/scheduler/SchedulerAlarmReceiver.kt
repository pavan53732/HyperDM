package com.hyperdm.app.features.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class SchedulerAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID)
            ?: intent.getStringExtra(EXTRA_JOB_ID)
            ?: intent.data?.lastPathSegment?.takeIf { it.isNotBlank() }
        val supported = intent.action == ACTION_RUN ||
            intent.action == ACTION_RUN_DUE ||
            intent.action == LEGACY_ALARM_ACTION ||
            (intent.action == null && !id.isNullOrBlank())
        if (!supported || id.isNullOrBlank()) return
        context.getSharedPreferences(SCHEDULE_MARKERS, Context.MODE_PRIVATE)
            .edit().putLong(id, System.currentTimeMillis()).apply()
        val launch = Intent(context, SchedulerRunService::class.java)
            .setAction(SchedulerRunService.ACTION_RUN_DUE)
            .putExtra(EXTRA_ID, id)
        startRunService(context, launch)
    }

    /**
     * Starts [SchedulerRunService] as a foreground service, guarding against
     * `ForegroundServiceStartNotAllowedException` (API 31+, subclass of [IllegalStateException])
     * and background-start [IllegalStateException] when fired from an inexact fallback alarm.
     * [SCHEDULE_MARKERS] is already stamped above so the schedule remains marked as fired.
     */
    private fun startRunService(context: Context, launch: Intent) {
        try {
            ContextCompat.startForegroundService(context, launch)
        } catch (_: IllegalStateException) {
            try {
                context.startService(launch)
            } catch (_: IllegalStateException) {
                // Background start not permitted; marker is already recorded.
            }
        }
    }

    companion object {
        const val ACTION_RUN = "com.hyperdm.app.action.SCHEDULER_RUN"
        const val EXTRA_ID = "id"
        const val SCHEDULE_MARKERS = "scheduler_dispatch_markers"
        const val EXTRA_JOB_ID = "hyperdm.scheduler.job_id"
        private const val ACTION_RUN_DUE = "com.hyperdm.app.scheduler.RUN_DUE"
        private const val LEGACY_ALARM_ACTION = "com.hyperdm.app.scheduler.RUN"
    }
}
