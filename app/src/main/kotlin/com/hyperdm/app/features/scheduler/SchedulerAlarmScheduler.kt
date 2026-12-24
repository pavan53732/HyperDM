package com.hyperdm.app.features.scheduler

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.app.AlarmManager
import android.net.Uri
import com.hyperdm.app.R

/** Stable PendingIntent identities let edits and removals cancel the exact old alarm. */
class SchedulerAlarmScheduler(private val context: Context) {
    private val alarms = context.getSystemService(AlarmManager::class.java)

    private fun pendingIntent(id: String): PendingIntent = PendingIntent.getBroadcast(
        context, id.hashCode(),
        Intent(context, SchedulerAlarmReceiver::class.java).apply {
            action = SchedulerAlarmReceiver.ACTION_RUN
            putExtra(SchedulerAlarmReceiver.EXTRA_ID, id)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun schedule(item: ScheduledJob): Boolean {
        if (!item.enabled || item.runAtEpochMs <= 0) return false
        return try {
            if (android.os.Build.VERSION.SDK_INT >= 31 && !alarms.canScheduleExactAlarms()) {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.runAtEpochMs, pendingIntent(item.id))
            } else {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.runAtEpochMs, pendingIntent(item.id))
            }
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun cancel(item: ScheduledJob) = alarms.cancel(pendingIntent(item.id))

    fun reschedule(items: List<ScheduledJob>) = items.forEach { item ->
        cancel(item)
        schedule(item)
    }

    fun unavailableNotice() = Unit
}
