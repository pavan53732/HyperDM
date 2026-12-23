package com.hyperdm.app.features.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject

/**
 * A download the user wants to start at a later time.
 *
 * [url] is stored without userinfo or fragment, so it never carries credentials and is stable
 * regardless of how the link was typed. [fileName] is null when the user did not supply one.
 */
data class ScheduledJob(
    val id: String,
    val url: String,
    val fileName: String?,
    val runAtEpochMs: Long,
    val createdAt: Long,
    /** What happens when the alarm fires: start a download or open the link (2.19.4). */
    val action: ScheduleAction = ScheduleAction.DOWNLOAD,
    /** Per-schedule retry choice; null keeps the saved transfer preference (2.19.3). */
    val retryOnFailure: Boolean? = null,
    /** Per-schedule download limit; null keeps the saved concurrency (2.19.3). */
    val maxConcurrent: Int? = null,
)

/** What the scheduler does when a job is due (2.19.4). */
enum class ScheduleAction { DOWNLOAD, OPEN_URL }

/**
 * Dedicated DataStore for scheduled jobs. It is a separate file from the shared `hyperdm_prefs`
 * because DataStore refuses two active instances over the same file, and scheduler writes must
 * not contend with transfer/AI preference writes.
 */
private val Context.schedulerDataStore by preferencesDataStore(name = "hyperdm_scheduler_prefs")

/**
 * Persists scheduled downloads as a pipe-delimited string set.
 *
 * Nothing is logged: URLs can carry signed query parameters, so the raw input is never written
 * to logcat. Each stored record is `id|url|fileName|runAt|createdAt`; an empty fileName denotes
 * null, and a pipe anywhere in the input is rejected because it is the field separator.
 */
class SchedulerStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val jobsKey = stringSetPreferencesKey("scheduled_jobs")

    /** Scheduled jobs in ascending run-at order. */
    val jobs: Flow<List<ScheduledJob>> = context.schedulerDataStore.data.map { prefs ->
        (prefs[jobsKey] ?: emptySet())
            .mapNotNull(::decode)
            .sortedBy { it.runAtEpochMs }
    }

    /**
     * Validates and stores a job. Returns false for a blank input, a non-http(s) scheme, a link
     * without a host, a pipe in the URL or file name, or a write failure. Userinfo and the URL
     * fragment are stripped before anything reaches disk.
     */
    suspend fun add(
        url: String,
        fileName: String?,
        runAtEpochMs: Long,
        action: ScheduleAction = ScheduleAction.DOWNLOAD,
        retryOnFailure: Boolean? = null,
        maxConcurrent: Int? = null,
    ): Boolean {
        val cleanUrl = normalizeUrl(url) ?: return false
        if (fileName?.contains(SEP) == true) return false
        if (maxConcurrent != null && maxConcurrent !in 0..MAX_LIMIT) return false
        val name = fileName?.trim()?.takeIf { it.isNotEmpty() }
        val job = ScheduledJob(
            id = UUID.randomUUID().toString(),
            url = cleanUrl,
            fileName = name,
            runAtEpochMs = runAtEpochMs,
            createdAt = System.currentTimeMillis(),
            action = action,
            retryOnFailure = retryOnFailure,
            maxConcurrent = maxConcurrent?.takeIf { it > 0 },
        )
        context.schedulerDataStore.edit { prefs ->
            prefs[jobsKey] = prefs[jobsKey].orEmpty() + encode(job)
        }
        scheduleAlarm(context, job)
        return true
    }

    /** Removes the job with [id]. Returns false when no record matched. */
    suspend fun remove(id: String): Boolean {
        var removed = false
        context.schedulerDataStore.edit { prefs ->
            val current = prefs[jobsKey].orEmpty()
            val kept = current.filterNot { raw -> decode(raw)?.id == id }.toSet()
            if (kept.size != current.size) {
                prefs[jobsKey] = kept
                removed = true
            }
        }
        return removed
    }

    /** Drops every scheduled job. */
    suspend fun clear() {
        context.schedulerDataStore.edit { prefs ->
            prefs.remove(jobsKey)
        }
    }

    /**
     * Re-registers the system alarm for every stored job. Called after boot or an app update
     * (2.19.2, 2.19.4): AlarmManager forgets alarms on reboot, but DataStore keeps the jobs.
     * A job whose time already passed is scheduled for the next moment so it still runs.
     */
    suspend fun rescheduleAll() {
        val now = System.currentTimeMillis()
        jobs.first().forEach { job ->
            scheduleAlarm(context, job.copy(runAtEpochMs = maxOf(job.runAtEpochMs, now + 1_000L)))
        }
    }

    /**
     * Validates [url] as an http(s) link with a host and returns a clean, DownloadJob-ready URL:
     * normalized scheme/host, no userinfo (credentials), no fragment, pipes rejected. Returns null
     * for blank, non-http(s), hostless, or pipe-containing input. The raw input is never logged.
     *
     * Intended for callers (e.g. MainActivity's `onRunNow`) that want to validate a scheduled
     * job's URL before enqueuing a direct download. This store only validates and normalizes; it
     * does not enqueue into DownloadQueue or trigger WorkManager. Browser navigation remains the
     * caller's responsibility: `onRunNow` in MainActivity still does `PendingOpenUrl.set(url);
     * go(ROUTE_BROWSER)`. Passing the URL through `cleanUrl` first keeps that browser-bound URL
     * free of credentials and fragments.
     */
    fun cleanUrl(url: String): String? = normalizeUrl(url)

    internal companion object {
        const val SEP = '|'
        const val MAX_LIMIT = 10

        /** Identifier of the alarm broadcast; the job id travels as the data URI. */
        const val ALARM_ACTION = "com.hyperdm.app.scheduler.RUN"

        fun scheduleAlarm(context: Context, job: ScheduledJob) {
            val alarm = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, SchedulerAlarmReceiver::class.java)
                .setAction(ALARM_ACTION)
                .setData(Uri.parse("hyperdm-schedule://job/${job.id}"))
                .putExtra(SchedulerAlarmReceiver.EXTRA_JOB_ID, job.id)
            val pi = PendingIntent.getBroadcast(
                context, job.id.hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            // Exact alarms need a user grant on Android 12+; fall back to an inexact alarm
            // instead of losing the schedule when that grant is missing.
            val exact = runCatching {
                alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, job.runAtEpochMs, pi)
                true
            }.getOrDefault(false)
            if (!exact) {
                runCatching {
                    alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, job.runAtEpochMs, pi)
                }
            }
        }

        fun encode(job: ScheduledJob): String = buildString {
            append(job.id).append(SEP)
            append(job.url).append(SEP)
            append(job.fileName.orEmpty()).append(SEP)
            append(job.runAtEpochMs).append(SEP)
            append(job.createdAt).append(SEP)
            append(job.action.name).append(SEP)
            append(job.retryOnFailure?.toString().orEmpty()).append(SEP)
            append(job.maxConcurrent?.toString().orEmpty())
        }

        /** Reads both the 5-field legacy rows and the 8-field rows with the new options. */
        fun decode(raw: String): ScheduledJob? {
            val parts = raw.split(SEP)
            if (parts.size != 5 && parts.size != 8) return null
            val runAt = parts[3].toLongOrNull() ?: return null
            val createdAt = parts[4].toLongOrNull() ?: return null
            val action = parts.getOrNull(5)
                ?.let { name -> ScheduleAction.entries.firstOrNull { it.name == name } }
                ?: ScheduleAction.DOWNLOAD
            return ScheduledJob(
                id = parts[0],
                url = parts[1],
                fileName = parts[2].takeIf { it.isNotEmpty() },
                runAtEpochMs = runAt,
                createdAt = createdAt,
                action = action,
                retryOnFailure = parts.getOrNull(6)?.toBooleanStrictOrNull(),
                maxConcurrent = parts.getOrNull(7)?.toIntOrNull()?.takeIf { it > 0 },
            )
        }

        /**
         * Validates [input] as an http(s) link with a host, then rebuilds it from its parsed
         * parts so userinfo (credentials) and the fragment are dropped. A pipe is rejected
         * because it is the storage field separator. The raw input is never logged.
         */
        fun normalizeUrl(input: String): String? {
            val trimmed = input.trim()
            if (trimmed.isEmpty() || trimmed.contains(SEP)) return null
            val parsed = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
            val scheme = parsed.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            val host = parsed.host
            if (host.isNullOrBlank()) return null
            val portSuffix = parsed.port.takeIf { it > 0 }?.let { ":$it" }.orEmpty()
            val encodedPath = parsed.encodedPath.orEmpty()
            val query = parsed.encodedQuery?.let { "?$it" }.orEmpty()
            return "$scheme://$host$portSuffix$encodedPath$query"
        }
    }
}
