package com.hyperdm.app.downloads

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Environment
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.transport.SystemDownloadRequest
import com.hyperdm.downloads.transport.SystemDownloadStatus
import com.hyperdm.downloads.transport.SystemDownloadTransport
import com.hyperdm.downloads.transport.SystemDownloaderPreferences
import com.hyperdm.downloads.transport.SystemTransportResult
import com.hyperdm.downloads.transport.SystemSourceKind
import com.hyperdm.downloads.transport.SystemDownloadPolicy
import com.hyperdm.downloads.transport.SystemTransferState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicReference

/** Platform-facing status only. Raw DownloadManager.LocalUri never crosses the app contract. */
internal data class AndroidDownloadSnapshot(
    val status: Int,
    val bytesSoFar: Long,
    val totalBytes: Long,
    val reason: Int,
)

internal interface SystemDownloadGateway {
    fun enqueue(request: SystemDownloadRequest): Long
    fun query(platformId: Long): AndroidDownloadSnapshot?
    fun remove(platformId: Long): Boolean
    fun showSavedDownloads(): Boolean
}

/** Android adapter is isolated to make coordinator and receiver behavior JVM-testable. */
internal class AndroidSystemDownloadGateway(context: Context) : SystemDownloadGateway {
    private val appContext = context.applicationContext
    private fun manager(): DownloadManager = appContext.getSystemService(DownloadManager::class.java)
        ?: throw SecurityException("System download service unavailable")

    override fun enqueue(request: SystemDownloadRequest): Long {
        val destination = "HyperDM/${request.fileName}"
        val dmRequest = DownloadManager.Request(android.net.Uri.parse(request.url))
            .setTitle(request.fileName)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, destination)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedNetworkTypes(
                if (request.wifiOnly) DownloadManager.Request.NETWORK_WIFI else
                    DownloadManager.Request.NETWORK_WIFI or DownloadManager.Request.NETWORK_MOBILE,
            )
        request.mimeType?.let(dmRequest::setMimeType)
        // This one-time handoff contains the user's authorized headers; these values are never logged.
        request.headers.forEach { (name, value) -> dmRequest.addRequestHeader(name, value) }
        request.referrer?.let { dmRequest.addRequestHeader("Referer", it) }
        return manager().enqueue(dmRequest)
    }

    override fun query(platformId: Long): AndroidDownloadSnapshot? {
        manager().query(DownloadManager.Query().setFilterById(platformId)).use { cursor ->
            if (!cursor.moveToFirst()) return null
            fun longValue(column: String): Long {
                val index = cursor.getColumnIndex(column)
                return if (index >= 0 && !cursor.isNull(index)) cursor.getLong(index) else -1
            }
            return AndroidDownloadSnapshot(
                status = longValue(DownloadManager.COLUMN_STATUS).toInt(),
                bytesSoFar = longValue(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR),
                totalBytes = longValue(DownloadManager.COLUMN_TOTAL_SIZE_BYTES),
                reason = longValue(DownloadManager.COLUMN_REASON).toInt(),
            )
        }
    }

    override fun remove(platformId: Long): Boolean = manager().remove(platformId) > 0

    override fun showSavedDownloads(): Boolean = try {
        appContext.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

/**
 * Routes only policy-eligible files to Android. Repo updates are supplied by the app queue, so
 * DownloadJob needs no platform-id, engine, or system-status fields. No in-app fallback is faked
 * after DevicePolicy/service failure: the caller receives an explicit Failure instead.
 */
class SystemDownloadCoordinator internal constructor(
    context: Context,
    internal val applicationScope: CoroutineScope,
    private val gateway: SystemDownloadGateway,
    private val onStatusChanged: suspend (SystemDownloadStatus) -> Unit,
) : SystemDownloadTransport, SystemDownloaderPreferences {
    constructor(
        context: Context,
        applicationScope: CoroutineScope,
        onStatusChanged: suspend (SystemDownloadStatus) -> Unit,
    ) : this(context, applicationScope, AndroidSystemDownloadGateway(context), onStatusChanged)

    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    private val enabledState = MutableStateFlow(preferences.getBoolean(USE_SYSTEM, false))
    private val dispatchLock = Mutex()

    override val enabled: Flow<Boolean> = enabledState

    init {
        SystemDownloadCompletionHub.active.set(this)
        applicationScope.launch { restorePendingCompletions() }
    }

    override suspend fun setEnabled(enabled: Boolean): Boolean {
        val saved = preferences.edit().putBoolean(USE_SYSTEM, enabled).commit()
        if (saved) enabledState.value = enabled
        return saved
    }

    /** Existing job snapshot adapter: no modification to DownloadJob or its persistence schema. */
    suspend fun submit(
        job: DownloadJob,
        sourceKind: SystemSourceKind = SystemSourceKind.DIRECT_FILE,
        mimeType: String?,
        wifiOnly: Boolean = false,
    ): SystemTransportResult = when (val decision = SystemDownloadPolicy.adapt(job, sourceKind, mimeType, wifiOnly)) {
        is com.hyperdm.downloads.transport.SystemTransportDecision.Eligible -> submit(decision.request)
        is com.hyperdm.downloads.transport.SystemTransportDecision.Ineligible ->
            SystemTransportResult.Ineligible(decision.reason)
    }

    override suspend fun submit(request: SystemDownloadRequest): SystemTransportResult = dispatchLock.withLock {
        findPlatformId(request.jobId)?.let { return@withLock SystemTransportResult.Submitted(it) }
        val platformId = try {
            gateway.enqueue(request)
        } catch (_: SecurityException) {
            return@withLock SystemTransportResult.DevicePolicyFailure
        } catch (_: IllegalArgumentException) {
            return@withLock SystemTransportResult.DevicePolicyFailure
        }
        val saved = preferences.edit().putString(mappingKey(platformId), request.jobId).commit()
        if (!saved) {
            // Attempt to cancel an OS handoff whose mapping cannot be recovered.
            runCatching { gateway.remove(platformId) }
            return@withLock SystemTransportResult.QueueWriteFailure
        }
        SystemTransportResult.Submitted(platformId)
    }

    override suspend fun status(jobId: String): SystemDownloadStatus {
        val entry = preferences.all.entries.firstOrNull {
            it.key.startsWith(JOB_PREFIX) && it.value == jobId
        } ?: return missingStatus(jobId)
        return queryStatus(entry.key.removePrefix(JOB_PREFIX).toLongOrNull(), jobId)
    }

    override suspend fun cancel(jobId: String): Boolean {
        val platformId = findPlatformId(jobId) ?: return false
        val removed = try {
            gateway.remove(platformId)
        } catch (_: SecurityException) {
            false
        }
        if (removed) forget(platformId)
        return removed
    }

    override suspend fun openSavedDownload(jobId: String): Boolean =
        findPlatformId(jobId) != null && try { gateway.showSavedDownloads() } catch (_: SecurityException) { false }

    private fun missingStatus(jobId: String) = SystemDownloadStatus(jobId, 0, -1, SystemTransferState.MISSING)

    /** Called by the receiver and by app startup recovery; all fields contain sanitized data. */
    suspend fun onDownloadComplete(platformId: Long) {
        val jobKey = preferences.getString(mappingKey(platformId), null) ?: return
        dispatchLock.withLock {
            val status = queryStatus(platformId, jobKey)
            onStatusChanged(status)
            if (status.state != SystemTransferState.MISSING) markPending(appContext, platformId, pending = false)
        }
    }

    suspend fun restorePendingCompletions() {
        pendingIds().forEach { id ->
            runCatching { onDownloadComplete(id) }
            // Do not acknowledge a failed query/update. Its durable pending ID survives a retry.
        }
    }

    private suspend fun queryStatus(platformId: Long?, jobId: String): SystemDownloadStatus {
        val raw = try {
            platformId?.let(gateway::query)
        } catch (_: SecurityException) {
            null
        }
        return SystemDownloadStatus(
            jobId = jobId,
            downloadedBytes = raw?.bytesSoFar?.coerceAtLeast(0) ?: 0,
            totalBytes = raw?.totalBytes?.coerceAtLeast(-1) ?: -1,
            state = when (raw?.status) {
                DownloadManager.STATUS_PENDING -> SystemTransferState.PENDING
                DownloadManager.STATUS_RUNNING -> SystemTransferState.RUNNING
                DownloadManager.STATUS_PAUSED -> SystemTransferState.PAUSED
                DownloadManager.STATUS_SUCCESSFUL -> SystemTransferState.COMPLETED
                DownloadManager.STATUS_FAILED -> SystemTransferState.FAILED
                else -> SystemTransferState.MISSING
            },
            platformReason = raw?.status?.takeIf { it == DownloadManager.STATUS_FAILED || it == DownloadManager.STATUS_PAUSED }
                ?.let { raw.reason },
        )
    }

    private fun findPlatformId(jobId: String): Long? {
        val numeric = jobId
        return preferences.all.entries.firstOrNull {
            it.key.startsWith(JOB_PREFIX) && it.value == numeric
        }?.key?.removePrefix(JOB_PREFIX)?.toLongOrNull()
    }

    private fun forget(platformId: Long) {
        preferences.edit().remove(mappingKey(platformId)).remove("$PENDING_PREFIX$platformId").commit()
    }

    companion object {
        private const val STORE = "wave5_system_downloads"
        private const val USE_SYSTEM = "use_system_downloader"
        private const val JOB_PREFIX = "download_job_"
        private const val PENDING_PREFIX = "pending_download_"

        internal fun markPending(context: Context, platformId: Long, pending: Boolean): Boolean {
            val prefs = context.applicationContext.getSharedPreferences(STORE, Context.MODE_PRIVATE)
            return prefs.edit().putBoolean("$PENDING_PREFIX$platformId", pending).commit()
        }
    }

    private fun mappingKey(platformId: Long) = "$JOB_PREFIX$platformId"
    private fun pendingIds(): List<Long> = preferences.all.mapNotNull { (key, value) ->
        if (key.startsWith(PENDING_PREFIX) && value == true) key.removePrefix(PENDING_PREFIX).toLongOrNull() else null
    }
}

/** Process lifetime is the app's; a fresh process uses the pending-ID journal before accepting work. */
internal object SystemDownloadCompletionHub {
    val active = AtomicReference<SystemDownloadCoordinator?>()
}

/** Manifest receiver persists before returning, so completion is not lost during a cold process. */
class SystemDownloadCompleteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val downloadId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (downloadId < 0) return
        val durable = SystemDownloadCoordinator.markPending(context, downloadId, true)
        val coordinator = SystemDownloadCompletionHub.active.get() ?: return
        val async = goAsync()
        coordinator.applicationScope.launch {
            try {
                if (durable) coordinator.onDownloadComplete(downloadId)
            } finally {
                async.finish()
            }
        }
    }
}
