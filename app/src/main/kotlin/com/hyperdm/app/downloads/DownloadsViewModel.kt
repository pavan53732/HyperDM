package com.hyperdm.app.downloads

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.app.R
import com.hyperdm.app.features.downloadeditor.DownloadEditorOrigin
import com.hyperdm.core.network.UrlRedaction
import com.hyperdm.downloads.DownloadConflict
import com.hyperdm.downloads.DownloadHash
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadOptions
import com.hyperdm.downloads.DuplicateConflictAction
import com.hyperdm.downloads.DuplicateFileException
import com.hyperdm.downloads.OversizeFileException
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.TransferPreferencesEditor
import com.hyperdm.downloads.TransferPreferencesModel
import com.hyperdm.downloads.TransferPreferencesProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    private val application: Application,
    private val repo: DownloadJobRepository,
    private val queue: DownloadQueue,
    private val destinationStore: DownloadDestinationStore,
    private val preferences: TransferPreferencesProvider,
    private val preferencesEditor: TransferPreferencesEditor,
    private val automationStore: DownloadAutomationStore,
) : AndroidViewModel(application) {

    // Eagerly: the DB observation is cheap and the screen, the rates and the bulk actions all
    // read this value; WhileSubscribed would freeze the last snapshot for 5 s after a stop and
    // leave rows rendering a stale state until the flow restarted.
    val jobs = repo.observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Persisted SAF tree URI, or null for the default MediaStore destination. */
    val destination = destinationStore.treeUri

    /** Live transfer preferences shared with the add-link sheet and transfer settings. */
    val transferPreferences: StateFlow<TransferPreferencesModel> = preferences.changes
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), preferences.current())

    private val _duplicatePrompt = MutableStateFlow<DuplicatePrompt?>(null)
    val duplicatePrompt: StateFlow<DuplicatePrompt?> = _duplicatePrompt.asStateFlow()
    private val _addError = MutableStateFlow<String?>(null)
    val addError: StateFlow<String?> = _addError.asStateFlow()

    private val _fileHashes = MutableStateFlow<Map<String, FileHashState>>(emptyMap())
    val fileHashes: StateFlow<Map<String, FileHashState>> = _fileHashes.asStateFlow()

    // User-defined row order, persisted across restarts so "move up/down" survives.
    private val orderStore = application.getSharedPreferences(ORDER_PREFS, Application.MODE_PRIVATE)
    private val _order = MutableStateFlow(readOrder())
    val order: StateFlow<List<String>> = _order.asStateFlow()

    private fun readOrder(): List<String> =
        orderStore.getString(ORDER_KEY, "")?.split('\n')?.filter { it.isNotBlank() }.orEmpty()

    private fun writeOrder(ids: List<String>) {
        orderStore.edit().putString(ORDER_KEY, ids.joinToString("\n")).apply()
        _order.value = ids
    }

    /** Moves [job] one step up (-1) or down (+1) in the persisted order. */
    fun moveJob(job: DownloadJob, direction: Int) {
        val current = _order.value.toMutableList()
        val all = jobs.value
        if (current.isEmpty()) {
            current.addAll(all.sortedByDescending { it.createdAt }.map { it.id })
        }
        // Append jobs missing from the stored order so every visible row has an index.
        all.forEach { existing -> if (existing.id !in current) current.add(existing.id) }
        val from = current.indexOf(job.id)
        if (from < 0) return
        val to = (from + direction).coerceIn(0, current.lastIndex)
        if (to == from) return
        current.removeAt(from)
        current.add(to, job.id)
        writeOrder(current)
    }

    private val _destinationIssue = MutableStateFlow<DestinationIssue?>(null)

    /**
     * A fixable problem with the saved destination, shown persistently as a warning bar
     * until it is fixed or dismissed. Null when the destination is usable.
     */
    val destinationIssue: StateFlow<DestinationIssue?> = _destinationIssue.asStateFlow()

    /** Re-checks the saved destination: grant present, and the folder still resolves. */
    fun refreshDestinationIssue() {
        val saved = destinationStore.current()
        val grantHeld = saved != null && destinationStore.hasPersistedPermission(saved)
        _destinationIssue.value = when {
            saved == null -> null
            !grantHeld -> DestinationIssue.ACCESS_REVOKED
            else -> null
        }
        if (saved != null && grantHeld) {
            // Resolving a provider document can hit disk, so the reachability check runs
            // off the main thread and only reports for the destination it checked.
            viewModelScope.launch(Dispatchers.IO) {
                if (!destinationStore.isWritable(saved) && destinationStore.current() == saved) {
                    _destinationIssue.value = DestinationIssue.NOT_WRITABLE
                }
            }
        }
    }

    /** Hides the warning bar without changing the destination. */
    fun dismissDestinationIssue() {
        _destinationIssue.value = null
    }

    fun setDestination(treeUri: String?) {
        destinationStore.setTreeUri(treeUri)
        refreshDestinationIssue()
    }

    /** Persists add-link and transfer options, then wakes the queue so they apply at once. */
    fun saveTransferOptions(options: TransferPreferencesModel) {
        viewModelScope.launch {
            try {
                preferencesEditor.save(options)
                queue.reloadPreferences()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the previous persisted values if the write fails.
            }
        }
    }

    // Last progress sample per job, used to derive a display-only speed and ETA.
    private val rateSamples = HashMap<String, Pair<Long, Long>>() // id -> (bytes, at)

    // Exponentially weighted moving average of each job's speed, so the displayed rate and ETA
    // do not jitter with every queue emission.
    private val smoothedSpeeds = HashMap<String, Double>()

    private val _speedHistory = MutableStateFlow<List<Float>>(emptyList())

    /** Rolling 30-sample aggregate throughput history (bytes/sec) for the hero waveform. */
    val speedHistory: StateFlow<List<Float>> = _speedHistory.asStateFlow()

    /**
     * Bytes per second and remaining seconds per running job, from consecutive queue
     * emissions (the queue reports progress about four times a second). Display only: it
     * reads the job snapshots and never touches the transfer itself.
     */
    val transferRates: StateFlow<Map<String, TransferRate>> = jobs
        .map { current -> sampleRates(current) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private fun sampleRates(current: List<DownloadJob>): Map<String, TransferRate> {
        val rates = HashMap<String, TransferRate>()
        for (job in current) {
            val active = job.state == DownloadState.RUNNING || job.state == DownloadState.FINALIZING
            val previous = rateSamples[job.id]
            rateSamples[job.id] = job.downloadedBytes to job.updatedAt
            if (!active || previous == null) continue
            val elapsed = job.updatedAt - previous.second
            val delta = job.downloadedBytes - previous.first
            // A gap (paused, app in background) makes the average meaningless; wait a sample.
            if (elapsed <= 0 || elapsed > 10_000 || delta <= 0) continue
            val rawRate = delta * 1_000.0 / elapsed
            val prev = smoothedSpeeds[job.id]
            val smoothed = if (prev == null) rawRate else 0.35 * rawRate + 0.65 * prev
            smoothedSpeeds[job.id] = smoothed
            val bytesPerSecond = smoothed.toLong().coerceAtLeast(1L)
            val remaining = job.totalBytes - job.downloadedBytes
            val eta = if (job.totalBytes > 0 && remaining > 0 && bytesPerSecond > 0) {
                remaining / bytesPerSecond
            } else {
                null
            }
            rates[job.id] = TransferRate(bytesPerSecond, eta)
        }
        val live = current.mapTo(HashSet()) { it.id }
        rateSamples.keys.retainAll(live)
        smoothedSpeeds.keys.retainAll(live)
        val aggregate = rates.values.sumOf { it.bytesPerSecond }.toFloat()
        val hasRunning = current.any {
            it.state == DownloadState.RUNNING || it.state == DownloadState.FINALIZING
        }
        if (hasRunning || _speedHistory.value.isNotEmpty()) {
            _speedHistory.value = (_speedHistory.value + aggregate).takeLast(30)
        }
        return rates
    }

    /** True when [url] is an http(s) link with a host, i.e. something the queue can fetch. */
    fun isSupportedLink(url: String): Boolean {
        val uri = Uri.parse(url.trim())
        val scheme = uri.scheme?.lowercase()
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }

    /**
     * Probes a link with a lightweight HEAD request: returns the advertised size and a file
     * name suggested by Content-Disposition, or null when the server does not answer.
     * Only the host label is ever shown in errors; the raw URL is not logged.
     */
    suspend fun probeLink(url: String): LinkProbe? = withContext(Dispatchers.IO) {
        val link = url.trim()
        if (!isSupportedLink(link)) return@withContext null
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(link).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "*/*")
            }
            val code = connection.responseCode
            if (code !in 200..399) return@withContext null
            val length = connection.contentLengthLong.takeIf { it > 0 }
            val disposition = connection.getHeaderField("Content-Disposition")
            val suggested = disposition?.let(::fileNameFromDisposition)
            val mimeType = connection.getHeaderField("Content-Type")?.takeIf { it.isNotEmpty() }
            LinkProbe(contentLength = length, suggestedFileName = suggested, mimeType = mimeType)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Queues a manually entered link and starts the foreground service that keeps it running.
     *
     * Returns false when [url] is not an http(s) link or the queue rejects the job; the caller
     * keeps its dialog open in that case. The job snapshots the current destination so a later
     * destination change never moves it.
     */
    suspend fun addLink(
        url: String,
        fileName: String?,
        referrer: String? = null,
        conflictAction: DuplicateConflictAction = DuplicateConflictAction.ASK,
        optionsSnapshot: TransferPreferencesModel? = null,
        moveAfterCompletion: Boolean = false,
        origin: DownloadEditorOrigin = DownloadEditorOrigin.MANUAL,
        tabId: String? = null,
        documentId: String? = null,
    ): Boolean {
        _addError.value = null
        val link = url.trim()
        if (!isSupportedLink(link)) return false
        val now = System.currentTimeMillis()
        val currentOptions = optionsSnapshot ?: preferences.current()
        val hidden = currentOptions.hiddenFile
        val requestedName = fileName?.trim()?.takeIf { it.isNotEmpty() }
            ?: fileNameFromUrl(link, now)
        val finalName = when {
            !hidden || requestedName.startsWith(".") -> requestedName
            else -> ".$requestedName"
        }
        val cleanReferrer = referrer?.trim()?.takeIf { isSupportedLink(it) }
        val (jobTabId, jobDocumentId) = attributionFor(origin, tabId, documentId)
        val job = DownloadJob(
            id = UUID.randomUUID().toString(),
            url = link,
            hostLabel = UrlRedaction.hostLabel(link),
            fileName = finalName,
            state = DownloadState.QUEUED,
            totalBytes = 0L,
            downloadedBytes = 0L,
            tempPath = null,
            publishedUri = null,
            destination = destinationStore.current(),
            errorReason = null,
            createdAt = now,
            updatedAt = now,
            // Only non-manual origins may claim browser/document attribution.
            tabId = jobTabId,
            documentId = jobDocumentId,
            referrer = cleanReferrer,
            options = DownloadOptions(
                parts = currentOptions.segments,
                downloadLimitKbps = currentOptions.downloadLimitKbps,
                uploadLimitKbps = currentOptions.uploadLimitKbps,
                useProxy = currentOptions.useProxy,
                retryOnFailure = currentOptions.retryOnFailure,
                wifiOnly = currentOptions.wifiOnly,
                allowPartialMerge = currentOptions.allowPartialMerge,
                conflictAction = conflictAction,
            ),
        )
        val enqueued = try {
            queue.enqueue(job)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: DuplicateFileException) {
            _duplicatePrompt.value = DuplicatePrompt(link, finalName, cleanReferrer, e.conflict)
            false
        } catch (e: OversizeFileException) {
            _addError.value = e.message
            false
        } catch (_: Exception) {
            _addError.value = application.getString(R.string.downloads_add_failed)
            false
        }
        if (!enqueued) return false
        if (moveAfterCompletion) automationStore.markJobForMove(job.id)
        // The job is queued even if the foreground service cannot start (e.g. a background
        // restriction), so a failure here must not surface as "could not add".
        try {
            DownloadForegroundService.start(application)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The in-process queue continues; the notification is best effort.
        }
        return true
    }

    /**
     * Adds every link from a batch import (2.9.3); the file name applies only when there is a
     * single link. Returns how many links were queued.
     */
    suspend fun addLinks(
        urls: List<String>,
        fileName: String?,
        referrer: String?,
        moveAfterCompletion: Boolean,
        optionsSnapshot: TransferPreferencesModel? = null,
        origin: DownloadEditorOrigin = DownloadEditorOrigin.MANUAL,
        tabId: String? = null,
        documentId: String? = null,
    ): Int {
        var added = 0
        for (url in urls) {
            val name = if (urls.size == 1) fileName else null
            if (
                addLink(
                    url = url,
                    fileName = name,
                    referrer = referrer,
                    optionsSnapshot = optionsSnapshot,
                    moveAfterCompletion = moveAfterCompletion,
                    origin = origin,
                    tabId = tabId,
                    documentId = documentId,
                )
            ) {
                added++
            }
        }
        return added
    }

    /**
     * SHA-256 of the finished file behind [job.publishedUri], read through the resolver so it
     * works for both MediaStore and SAF publications. Null when the file is not readable.
     */
    suspend fun sha256(job: DownloadJob): String? = withContext(Dispatchers.IO) {
        val uri = job.publishedUri?.let(Uri::parse) ?: return@withContext null
        runCatching {
            application.contentResolver.openInputStream(uri)?.use { input ->
                DownloadHash.sha256(input)
            }
        }.getOrNull()
    }

    /** Re-downloads [job] from scratch with an optional new file name. */
    fun redownload(job: DownloadJob, fileName: String? = null) {
        viewModelScope.launch {
            val newName = fileName?.trim()?.takeIf { it.isNotEmpty() } ?: job.fileName
            queue.cancel(job.id)
            addLink(job.url, newName, job.referrer)
        }
    }

    /** Copies the job's raw link to the clipboard on explicit user action only. */
    fun copyLink(job: DownloadJob) {
        val clipboard = application.getSystemService(android.content.ClipboardManager::class.java)
        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("download link", job.url))
        Toast.makeText(application, R.string.downloads_selection_copied, Toast.LENGTH_SHORT).show()
    }

    /** Last path segment of [url], or a timestamped default when it has none. */
    private fun fileNameFromUrl(url: String, now: Long): String =
        runCatching { URI(url).path }
            .getOrNull()
            ?.substringAfterLast('/')
            ?.takeIf { it.isNotBlank() }
            ?: "download-$now"

    private fun fileNameFromDisposition(header: String): String? {
        val star = Regex("filename\\*\\s*=\\s*[^']*'[^']*'([^;]+)", RegexOption.IGNORE_CASE)
            .find(header)?.groupValues?.getOrNull(1)
        val plain = Regex("filename\\s*=\\s*\"?([^\";]+)\"?", RegexOption.IGNORE_CASE)
            .find(header)?.groupValues?.getOrNull(1)
        val raw = star ?: plain ?: return null
        return runCatching { URLDecoder.decode(raw.trim(), "UTF-8") }
            .getOrNull()
            ?.substringAfterLast('/')
            ?.takeIf { it.isNotBlank() }
    }

    init {
        // A saved SAF folder whose grant was revoked would make every download and retry
        // fail into a dead folder; fall back to the default destination and keep the reason
        // visible in the warning bar until the user fixes it.
        if (destinationStore.clearIfPermissionRevoked()) {
            _destinationIssue.value = DestinationIssue.ACCESS_REVOKED
        } else {
            refreshDestinationIssue()
        }
        viewModelScope.launch { queue.recover() }
    }

    fun dismissDuplicatePrompt() {
        _duplicatePrompt.value = null
    }

    fun startAll() {
        viewModelScope.launch {
            queue.startAll()
            DownloadForegroundService.start(application)
        }
    }

    fun pauseAll() {
        viewModelScope.launch { queue.pauseAll() }
    }

    fun stopAll() {
        viewModelScope.launch { queue.stopAll() }
    }

    fun loadSha256(job: DownloadJob) {
        val uri = job.publishedUri ?: return
        val current = _fileHashes.value[job.id]
        if (current?.loading == true || current?.hex != null) return
        _fileHashes.value += job.id to FileHashState(loading = true)
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    application.contentResolver.openInputStream(Uri.parse(uri))?.use(DownloadHash::sha256)
                        ?: throw java.io.FileNotFoundException("Published file is missing")
                }
            }
            _fileHashes.value += job.id to result.fold(
                onSuccess = { FileHashState(hex = it) },
                onFailure = { FileHashState(failed = true) },
            )
        }
    }

    fun pause(job: DownloadJob) {
        viewModelScope.launch { queue.pause(job.id) }
    }

    private val _pendingRemovalIds = MutableStateFlow<Set<String>>(emptySet())
    val pendingRemovalIds: StateFlow<Set<String>> = _pendingRemovalIds.asStateFlow()

    fun stageRemoval(jobId: String) {
        _pendingRemovalIds.value = _pendingRemovalIds.value + jobId
    }

    fun undoRemoval(jobId: String) {
        _pendingRemovalIds.value = _pendingRemovalIds.value - jobId
    }

    fun commitRemoval(job: DownloadJob) {
        val wasStaged = job.id in _pendingRemovalIds.value
        _pendingRemovalIds.value = _pendingRemovalIds.value - job.id
        if (wasStaged) cancel(job)
    }

    fun cancel(job: DownloadJob) {
        viewModelScope.launch { queue.delete(job.id, deleteFile = false) }
    }

    fun forceMerge(job: DownloadJob) {
        viewModelScope.launch {
            repo.upsert(job.copy(options = job.options.copy(forceMerge = true)))
            if (queue.retry(job.id)) DownloadForegroundService.start(application)
        }
    }

    fun retry(job: DownloadJob) {
        viewModelScope.launch {
            if (queue.retry(job.id)) DownloadForegroundService.start(application)
        }
    }

    /** Starts a job saved for later (HELD). */
    fun downloadNow(job: DownloadJob) {
        viewModelScope.launch {
            if (queue.promoteHeld(job.id)) DownloadForegroundService.start(application)
        }
    }

    fun open(job: DownloadJob) {
        val uri = job.publishedUri ?: return
        val parsed = Uri.parse(uri)
        // The saved file is not necessarily a video (audio, subtitles, documents); ask the
        // resolver, and fall back to a wildcard so an installed viewer can still handle it.
        val mime = application.contentResolver.getType(parsed) ?: "*/*"
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(parsed, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            application.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(application, R.string.downloads_no_player, Toast.LENGTH_SHORT).show()
        }
    }

    /** Shares a completed file through the system chooser, granting read access to its URI. */
    fun share(job: DownloadJob) {
        val uri = job.publishedUri ?: return
        val parsed = Uri.parse(uri)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = application.contentResolver.getType(parsed) ?: "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, parsed)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(
            send,
            application.getString(R.string.downloads_share_file_chooser),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            application.startActivity(chooser)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(application, R.string.downloads_no_share_app, Toast.LENGTH_SHORT).show()
        }
    }

    private companion object {
        const val ORDER_PREFS = "download_order"
        const val ORDER_KEY = "ids"
    }
}

/** Display-only transfer speed for one job; [etaSeconds] is null when the size is unknown. */
data class TransferRate(val bytesPerSecond: Long, val etaSeconds: Long?)

/** Only browser/captured origins may claim tab/document attribution; manual adds never do. */
internal fun attributionFor(
    origin: DownloadEditorOrigin,
    tabId: String?,
    documentId: String?,
): Pair<String?, String?> =
    if (origin == DownloadEditorOrigin.MANUAL) null to null else tabId to documentId

/** Result of a HEAD probe for the add-link editor; never contains the raw URL. */
data class LinkProbe(
    val contentLength: Long?,
    val suggestedFileName: String?,
    val mimeType: String? = null,
)


data class DuplicatePrompt(
    val url: String,
    val fileName: String,
    val referrer: String?,
    val conflict: DownloadConflict,
)

data class FileHashState(
    val loading: Boolean = false,
    val hex: String? = null,
    val failed: Boolean = false,
)
