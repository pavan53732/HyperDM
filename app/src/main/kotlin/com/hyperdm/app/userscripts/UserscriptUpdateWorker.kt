package com.hyperdm.app.userscripts

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.hyperdm.storage.userscript.UserscriptUpdateRunner
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Daily userscript update check (catalog 2.14.4, W14-04 wiring).
 *
 * Runs [UserscriptUpdateRunner.run] with `force = false`: only scripts that are enabled, have an
 * update source and have no pending wider-access update are considered, at most 25 per run.
 * Wider-access candidates are stored as pending for approval by the user; they are never
 * auto-applied. Manual "Check now" (W14-05) calls the runner directly with `force = true`.
 */
class UserscriptUpdateWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val graph = EntryPointAccessors.fromApplication(
            applicationContext,
            UserscriptUpdateEntryPoint::class.java,
        )
        return try {
            graph.updateRunner().run(force = false)
            Result.success()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_NAME = "userscript_daily_update"

        /** Idempotent (`KEEP`): schedules the daily pass once; repeated calls keep the existing work. */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<UserscriptUpdateWorker>(1, TimeUnit.DAYS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 6, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}

/** Hilt entry point used by [UserscriptUpdateWorker] (no `@HiltWorker` dependency needed). */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface UserscriptUpdateEntryPoint {
    fun updateRunner(): UserscriptUpdateRunner
}
