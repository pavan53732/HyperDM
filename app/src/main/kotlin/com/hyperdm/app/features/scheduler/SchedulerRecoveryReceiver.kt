package com.hyperdm.app.features.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Re-schedules every enabled item after reboot, clock, timezone, or package-data changes. */
class SchedulerRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in supportedActions) return
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeout(RESTORE_TIMEOUT_MS) {
                    appContext.schedulerDependencies().store().restoreAlarms()
                }
            } catch (_: TimeoutCancellationException) {
                // Room or AlarmManager stalled; keep persisted items and let the next event retry.
            } catch (_: Exception) {
                // Keep persisted items; the next package/boot event or app launch can retry.
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        /** Stays well inside the 10s broadcast ANR window so [pending.finish] always runs. */
        const val RESTORE_TIMEOUT_MS = 8_000L

        val supportedActions = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.TIME_SET",
            "android.intent.action.TIMEZONE_CHANGED",
        )
    }
}
