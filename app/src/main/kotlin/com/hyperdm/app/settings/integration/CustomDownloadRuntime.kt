package com.hyperdm.app.settings.integration

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.hyperdm.app.downloads.DownloadDestinationStore
import com.hyperdm.app.downloads.DownloadForegroundService
import com.hyperdm.core.network.UrlRedaction
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadOptions
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.TransferPreferencesProvider
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import java.net.URI
import java.util.UUID

@EntryPoint
@InstallIn(SingletonComponent::class)
interface CustomDownloadDependencies {
    fun queue(): DownloadQueue
    fun destinationStore(): DownloadDestinationStore
    fun transferPreferences(): TransferPreferencesProvider
}

internal fun Context.customDownloadDependencies(): CustomDownloadDependencies =
    EntryPointAccessors.fromApplication(applicationContext, CustomDownloadDependencies::class.java)

/**
 * Converts [Intent] extras into a plain map safe for [CustomDownloadIntentParser].
 * Malformed parcelables (`BadParcelableException` etc.) are skipped instead of crashing.
 */
@Suppress("DEPRECATION")
fun readIntentExtrasSafely(intent: Intent): Map<String, Any?> {
    val bundle = intent.extras ?: return emptyMap()
    val result = LinkedHashMap<String, Any?>()
    for (key in bundle.keySet()) {
        val value = runCatching { bundle.get(key) }.getOrNull() ?: continue
        result[key] = unwrapExtraValue(value, 0)
    }
    return result
}

@Suppress("DEPRECATION")
private fun unwrapExtraValue(value: Any?, depth: Int): Any? {
    if (value == null || depth > 4) return null
    return when (value) {
        is Bundle -> {
            val map = LinkedHashMap<String, Any?>()
            for (key in value.keySet()) {
                val inner = runCatching { value.get(key) }.getOrNull() ?: continue
                map[key] = unwrapExtraValue(inner, depth + 1)
            }
            map
        }
        is String, is Boolean, is Int, is Long, is Double, is Float -> value
        is Array<*> -> value.mapNotNull { item -> unwrapExtraValue(item, depth + 1) as? String }
        is List<*> -> value.mapNotNull { item -> unwrapExtraValue(item, depth + 1) }
        else -> null
    }
}

/**
 * Enqueues parsed custom-intent links with sanitized headers and per-file names, then starts
 * the foreground service best-effort. Cookies remain subject to the engine's in-memory-only
 * credential policy. Returns (enqueuedCount, failedCount).
 */
suspend fun enqueueCustomDownloads(context: Context, request: CustomDownloadRequest): Pair<Int, Int> {
    val deps = context.customDownloadDependencies()
    val prefs = runCatching { deps.transferPreferences().current() }.getOrNull()
    val options = DownloadOptions(
        parts = prefs?.segments,
        downloadLimitKbps = prefs?.downloadLimitKbps,
        uploadLimitKbps = prefs?.uploadLimitKbps,
        useProxy = prefs?.useProxy,
        retryOnFailure = prefs?.retryOnFailure,
        wifiOnly = prefs?.wifiOnly,
        allowPartialMerge = prefs?.allowPartialMerge,
    )
    val destination = runCatching { deps.destinationStore().current() }.getOrNull()
    var enqueued = 0
    var failed = 0

    for (item in request.items) {
        val now = System.currentTimeMillis()
        val fileName = item.fileName?.takeIf { it.isNotBlank() } ?: defaultFileNameFor(item.url)
        val job = DownloadJob(
            id = UUID.randomUUID().toString(),
            url = item.url,
            hostLabel = UrlRedaction.hostLabel(item.url),
            fileName = fileName,
            state = DownloadState.QUEUED,
            totalBytes = 0L,
            downloadedBytes = 0L,
            tempPath = null,
            publishedUri = null,
            destination = destination,
            errorReason = null,
            createdAt = now,
            updatedAt = now,
            headers = request.headers,
            referrer = request.referrer,
            options = options,
        )
        try {
            deps.queue().enqueue(job)
            enqueued++
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            failed++
        }
    }

    if (enqueued > 0) {
        runCatching { DownloadForegroundService.start(context) }
    }
    return enqueued to failed
}

internal fun defaultFileNameFor(url: String): String {
    val raw = runCatching { URI(url).path ?: "" }.getOrDefault("")
    val segment = raw.substringAfterLast('/').trim()
    val clean = segment.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_").take(180)
    return clean.ifBlank { "download" }
}
