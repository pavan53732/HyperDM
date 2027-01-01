package com.hyperdm.app.settings.site

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.hyperdm.media.filter.FilterPreferenceStorage
import com.hyperdm.media.filter.FilterSettings
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * File-backed cache storage for filter/hosts subscriptions so multi-MB lists never bloat
 * SharedPreferences XML in memory.
 */
class FileFilterCacheStorage(private val dir: File) : FilterPreferenceStorage {
    private fun fileFor(key: String): File {
        val safe = key.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(dir, "$safe.txt")
    }

    override fun read(key: String): String? = runCatching {
        val target = fileFor(key)
        if (target.isFile) target.readText(Charsets.UTF_8) else null
    }.getOrNull()

    override fun write(key: String, value: String) {
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            fileFor(key).writeText(value, Charsets.UTF_8)
        }
    }

    override fun remove(key: String) {
        runCatching { fileFor(key).delete() }
    }
}

/** Background WorkManager worker that refreshes filter subscriptions when auto-update is due. */
class FilterUpdateWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = runCatching {
        val controller = FILTER_MANAGEMENT.get(applicationContext)
        controller.checkAutoUpdateIfDue()
        Result.success()
    }.getOrElse { Result.retry() }
}

/** Schedules or cancels periodic background filter auto-updates. */
object FilterUpdateScheduler {
    private const val UNIQUE_WORK_NAME = "hyperdm_filter_auto_update"

    fun sync(context: Context, settings: FilterSettings) {
        runCatching {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (!settings.autoUpdateEnabled) {
                wm.cancelUniqueWork(UNIQUE_WORK_NAME)
                return
            }
            val intervalDays = settings.autoUpdateIntervalDays.coerceIn(1, 365).toLong()
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<FilterUpdateWorker>(intervalDays, TimeUnit.DAYS)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }
    }
}
