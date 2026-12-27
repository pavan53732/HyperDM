package com.hyperdm.app.userscripts.runtime

import com.hyperdm.storage.userscript.UserscriptUpdateScheduler

/**
 * Registration constants for the periodic WorkManager check that runs W14-04's
 * [com.hyperdm.storage.userscript.UserscriptUpdateRunner] once a day.
 *
 * WorkManager is not a dependency of `:app` in this lane's baseline (`:app/build.gradle.kts` is
 * Captain-owned and `libs.work.runtime.ktx` is declared in the catalog but not consumed by
 * `:app`), so the `CoroutineWorker` itself ships as the exact snippet in the handoff report.
 * These constants are shared by that snippet and the JVM wiring tests so the unique work name and
 * cadence cannot drift from [UserscriptUpdateScheduler.DAILY_INTERVAL_MS].
 */
object UserscriptUpdateSchedule {

    /** Unique periodic work name (`UserscriptUpdateWorker` snippet); KEEP keeps one registration. */
    const val UNIQUE_WORK_NAME: String = "userscript_daily_update"

    /** Repeat interval: exactly the W14-04 daily cadence. */
    const val INTERVAL_HOURS: Long = 24L

    /** Flex window inside the repeat interval (WorkManager requires flex < interval). */
    const val FLEX_HOURS: Long = 6L

    /** True when the constants satisfy WorkManager's periodic request preconditions. */
    fun isConsistent(): Boolean =
        UNIQUE_WORK_NAME.isNotBlank() &&
            INTERVAL_HOURS > 0L &&
            FLEX_HOURS > 0L &&
            FLEX_HOURS < INTERVAL_HOURS &&
            INTERVAL_HOURS * 60L * 60L * 1000L == UserscriptUpdateScheduler.DAILY_INTERVAL_MS
}
