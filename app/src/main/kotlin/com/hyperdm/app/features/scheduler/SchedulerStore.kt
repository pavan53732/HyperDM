package com.hyperdm.app.features.scheduler

import android.content.Context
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
)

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
    suspend fun add(url: String, fileName: String?, runAtEpochMs: Long): Boolean {
        val cleanUrl = normalizeUrl(url) ?: return false
        if (fileName?.contains(SEP) == true) return false
        val name = fileName?.trim()?.takeIf { it.isNotEmpty() }
        val job = ScheduledJob(
            id = UUID.randomUUID().toString(),
            url = cleanUrl,
            fileName = name,
            runAtEpochMs = runAtEpochMs,
            createdAt = System.currentTimeMillis(),
        )
        context.schedulerDataStore.edit { prefs ->
            prefs[jobsKey] = prefs[jobsKey].orEmpty() + encode(job)
        }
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

    private companion object {
        const val SEP = '|'

        fun encode(job: ScheduledJob): String = buildString {
            append(job.id).append(SEP)
            append(job.url).append(SEP)
            append(job.fileName.orEmpty()).append(SEP)
            append(job.runAtEpochMs).append(SEP)
            append(job.createdAt)
        }

        fun decode(raw: String): ScheduledJob? {
            val parts = raw.split(SEP)
            if (parts.size != 5) return null
            val runAt = parts[3].toLongOrNull() ?: return null
            val createdAt = parts[4].toLongOrNull() ?: return null
            return ScheduledJob(
                id = parts[0],
                url = parts[1],
                fileName = parts[2].takeIf { it.isNotEmpty() },
                runAtEpochMs = runAt,
                createdAt = createdAt,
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
