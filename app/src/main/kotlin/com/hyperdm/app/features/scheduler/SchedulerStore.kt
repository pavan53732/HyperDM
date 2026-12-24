package com.hyperdm.app.features.scheduler

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject

/** Backwards-compatible alias: schedule actions use the shared [ScheduledAction] enum. */
typealias ScheduleAction = ScheduledAction

data class ScheduledJob(
    val id: String,
    val url: String,
    val fileName: String?,
    val runAtEpochMs: Long,
    val createdAt: Long,
    val enabled: Boolean = true,
    val action: ScheduledAction = ScheduledAction.DOWNLOAD,
    val retryOnFailure: Boolean = true,
    /** Per-schedule download limit; null keeps the saved concurrency (2.19.3). */
    val maxConcurrent: Int? = null,
    val completion: CompletionAutomationOptions = CompletionAutomationOptions(),
)

private val Context.schedulerDataStore by preferencesDataStore(name = "hyperdm_scheduler_prefs")

/**
 * Persists scheduled jobs in a dedicated DataStore file and registers their system alarms
 * through [SchedulerAlarmScheduler]. URLs are normalized to strip userinfo and fragments and
 * are never logged.
 */
class SchedulerStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val jobsKey = stringSetPreferencesKey("scheduled_jobs")
    private val alarms by lazy { SchedulerAlarmScheduler(context) }

    /** Scheduled jobs in ascending run-at order. */
    val jobs: Flow<List<ScheduledJob>> = context.schedulerDataStore.data.map { prefs ->
        prefs[jobsKey].orEmpty().mapNotNull { raw -> decode(raw) }.sortedBy { it.runAtEpochMs }
    }

    suspend fun snapshot(): List<ScheduledJob> = jobs.first()

    suspend fun add(
        url: String,
        fileName: String?,
        runAtEpochMs: Long,
        action: ScheduledAction = ScheduledAction.DOWNLOAD,
        retryOnFailure: Boolean = true,
        maxConcurrent: Int? = null,
    ): Boolean = addWithCompletion(
        url, fileName, runAtEpochMs, action, retryOnFailure, CompletionAutomationOptions(), maxConcurrent,
    )

    suspend fun addWithCompletion(
        url: String,
        fileName: String?,
        runAtEpochMs: Long,
        action: ScheduledAction = ScheduledAction.DOWNLOAD,
        retryOnFailure: Boolean = true,
        completion: CompletionAutomationOptions = CompletionAutomationOptions(),
        maxConcurrent: Int? = null,
    ): Boolean {
        val cleanUrl = normalizeUrl(url) ?: return false
        if (fileName?.contains(SEP) == true) return false
        if (maxConcurrent != null && maxConcurrent !in 0..MAX_LIMIT) return false
        val normalizedCompletion = completion.copy(
            renameTo = completion.renameTo?.trim()?.takeIf { it.isNotEmpty() },
            moveToTreeUri = completion.moveToTreeUri?.trim()?.takeIf { it.isNotEmpty() },
        )
        if (normalizedCompletion.renameTo?.contains(SEP) == true ||
            normalizedCompletion.moveToTreeUri?.contains(SEP) == true
        ) {
            return false
        }
        val job = ScheduledJob(
            id = UUID.randomUUID().toString(),
            url = cleanUrl,
            fileName = fileName?.trim()?.takeIf { it.isNotEmpty() },
            runAtEpochMs = runAtEpochMs,
            createdAt = System.currentTimeMillis(),
            enabled = true,
            action = action,
            retryOnFailure = retryOnFailure,
            maxConcurrent = maxConcurrent?.takeIf { it > 0 },
            completion = normalizedCompletion,
        )
        context.schedulerDataStore.edit { prefs ->
            prefs[jobsKey] = prefs[jobsKey].orEmpty() + encode(job)
        }
        alarms.schedule(job)
        return true
    }

    suspend fun remove(id: String): Boolean {
        val found = snapshot().firstOrNull { it.id == id }
        context.schedulerDataStore.edit { prefs ->
            prefs[jobsKey] = prefs[jobsKey].orEmpty().filterNot { raw -> decode(raw)?.id == id }.toSet()
        }
        found?.let(alarms::cancel)
        return found != null
    }

    suspend fun clear() {
        snapshot().forEach(alarms::cancel)
        context.schedulerDataStore.edit { it.remove(jobsKey) }
    }

    suspend fun restoreAlarms() {
        alarms.reschedule(snapshot().filter { it.enabled })
    }

    /** Re-registers alarms after boot or app update; kept for existing callers (2.19.2). */
    suspend fun rescheduleAll() = restoreAlarms()

    suspend fun updateRunAt(id: String, at: Long) {
        if (at <= 0) return
        snapshot().firstOrNull { it.id == id }?.let { old ->
            val updated = old.copy(runAtEpochMs = at)
            context.schedulerDataStore.edit { prefs ->
                prefs[jobsKey] = prefs[jobsKey].orEmpty()
                    .map { raw -> if (decode(raw)?.id == id) encode(updated) else raw }
                    .toSet()
            }
            alarms.schedule(updated)
        }
    }

    fun cleanUrl(url: String): String? = normalizeUrl(url)

    companion object {
        const val SEP = '|'
        const val MAX_LIMIT = 10

        fun encode(job: ScheduledJob): String = listOf(
            job.id,
            job.url,
            job.fileName.orEmpty(),
            job.runAtEpochMs.toString(),
            job.createdAt.toString(),
            job.enabled.toString(),
            job.action.name,
            job.retryOnFailure.toString(),
            job.completion.renameTo.orEmpty(),
            job.completion.moveToTreeUri.orEmpty(),
            job.completion.removeLink.toString(),
            job.maxConcurrent?.toString().orEmpty(),
        ).joinToString(SEP.toString())

        /** Decodes legacy 5-field, 8-field (both layouts) and 11/12-field rows. */
        fun decode(raw: String): ScheduledJob? {
            val parts = raw.split(SEP)
            if (parts.size != 5 && parts.size != 8 && parts.size != 11 && parts.size != 12) return null
            val runAt = parts[3].toLongOrNull() ?: return null
            val createdAt = parts[4].toLongOrNull() ?: return null
            val modern = parts.size >= 11 || (parts.size == 8 && parts[5].toBooleanStrictOrNull() != null)
            val baseAction = when {
                parts.size == 5 -> ScheduledAction.DOWNLOAD
                modern -> parts[6].toActionOrNull() ?: return null
                else -> parts[5].toActionOrNull() ?: return null
            }
            val retry = when {
                parts.size == 5 -> true
                modern -> parts[7].toBooleanStrictOrNull() ?: return null
                else -> parts[6].toBooleanStrictOrNull() ?: true
            }
            val enabled = if (modern) parts[5].toBooleanStrictOrNull() ?: return null else true
            val completion = if (parts.size >= 11) {
                CompletionAutomationOptions(
                    renameTo = parts[8].takeIf { it.isNotEmpty() },
                    moveToTreeUri = parts[9].takeIf { it.isNotEmpty() },
                    removeLink = parts[10].toBooleanStrictOrNull() ?: return null,
                )
            } else {
                CompletionAutomationOptions()
            }
            val maxConcurrent = when (parts.size) {
                8 -> if (modern) null else parts[7].toIntOrNull()?.takeIf { it > 0 }
                12 -> parts[11].toIntOrNull()?.takeIf { it > 0 }
                else -> null
            }
            return ScheduledJob(
                id = parts[0],
                url = parts[1],
                fileName = parts[2].takeIf { it.isNotEmpty() },
                runAtEpochMs = runAt,
                createdAt = createdAt,
                enabled = enabled,
                action = baseAction,
                retryOnFailure = retry,
                maxConcurrent = maxConcurrent,
                completion = completion,
            )
        }

        private fun String.toActionOrNull(): ScheduledAction? =
            runCatching { ScheduledAction.valueOf(this) }.getOrNull()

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
