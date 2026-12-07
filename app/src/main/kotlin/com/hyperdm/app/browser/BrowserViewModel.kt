package com.hyperdm.app.browser

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.app.downloads.DownloadForegroundService
import com.hyperdm.app.downloads.VideoReadyGate
import com.hyperdm.app.downloads.toSheetCandidate
import com.hyperdm.browser.BrowserTabState
import com.hyperdm.browser.GeckoBrowserSession
import com.hyperdm.browser.HyperDMBrowser
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.sheet.DownloadSheetModel
import com.hyperdm.downloads.sheet.DownloadSheetState
import com.hyperdm.downloads.sheet.QualityOption
import com.hyperdm.downloads.sheet.VideoGroup
import com.hyperdm.media.MediaCatalog
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class BrowserViewModel @Inject constructor(
    application: Application,
    private val browser: HyperDMBrowser,
    private val catalog: MediaCatalog,
    private val queue: DownloadQueue,
) : AndroidViewModel(application) {

    private val session: GeckoBrowserSession = browser.createSession("tab-1")

    val state: StateFlow<BrowserTabState> = session.state

    private val sheetModel = DownloadSheetModel()
    private val videoReadyGate = VideoReadyGate()

    private val _sheetState = MutableStateFlow(DownloadSheetState.EMPTY)
    val sheetState: StateFlow<DownloadSheetState> = _sheetState.asStateFlow()

    private val _videoReady = MutableStateFlow(false)
    val videoReady: StateFlow<Boolean> = _videoReady.asStateFlow()

    private val _revealed = MutableStateFlow<Pair<String, String>?>(null)
    val revealed: StateFlow<Pair<String, String>?> = _revealed.asStateFlow()

    private val _sheetOpen = MutableStateFlow(false)
    val sheetOpen: StateFlow<Boolean> = _sheetOpen.asStateFlow()

    init {
        viewModelScope.launch {
            browser.observations.collect { observation ->
                catalog.observe(observation)
            }
        }
        viewModelScope.launch {
            catalog.candidates
                .map { list -> sheetModel.build(list.map { it.toSheetCandidate() }) }
                .collect { built ->
                    // Keep selections for videos that still exist; drop stale ones.
                    val kept = _sheetState.value.selectedQualities.filterKeys { id ->
                        built.videos.any { it.id == id }
                    }
                    _sheetState.value = built.copy(selectedQualities = kept)

                    val documentId = built.videos.firstOrNull()?.documentId
                    if (videoReadyGate.evaluate(documentId, built.confirmedVideoCount)) {
                        _videoReady.value = true
                    }
                }
        }
    }

    fun attach(view: org.mozilla.geckoview.GeckoView) {
        session.attachTo(view)
    }

    fun detach(view: org.mozilla.geckoview.GeckoView) {
        session.detachFrom(view)
    }

    fun openUrl(url: String) {
        viewModelScope.launch {
            browser.awaitObserver()
            catalog.reset()
            session.loadUrl(url)
        }
    }

    override fun onCleared() {
        session.close()
        super.onCleared()
    }

    fun goBack() = session.goBack()
    fun goForward() = session.goForward()
    fun reload() = session.reload()

    fun openSheet() { _sheetOpen.value = true }
    fun closeSheet() { _sheetOpen.value = false }
    fun dismissVideoReady() { _videoReady.value = false }

    fun selectQuality(videoId: String, qualityId: String) {
        _sheetState.value = sheetModel.withSelectedQuality(_sheetState.value, videoId, qualityId)
    }

    /** Download the selected quality of a video now (next eligible transfer slot). */
    fun downloadNow(videoId: String) {
        val group = _sheetState.value.videos.firstOrNull { it.id == videoId } ?: return
        val quality = sheetModel.selectedQuality(_sheetState.value, group)
        enqueueQuality(group, quality)
    }

    /**
     * Save the selected quality for later. The transfer contracts currently start jobs only as
     * QUEUED — the HELD state has no public entry point yet — so this intent is not wired until
     * held-job creation exists in [DownloadQueue]. The sheet hides the action accordingly.
     */
    fun saveForLater(videoId: String) {
        // Held-job creation is not yet exposed by the transfer contracts.
    }

    /** Explicit user action: reveal the full media URL for the selected quality. */
    fun revealUrl(videoId: String, qualityId: String) {
        resolveQuality(videoId, qualityId) ?: return
        _revealed.value = if (_revealed.value == (videoId to qualityId)) null else (videoId to qualityId)
    }

    fun clearReveal() { _revealed.value = null }

    /** Explicit user action: copy the full media URL to the clipboard. */
    fun copyUrl(videoId: String, qualityId: String) {
        val quality = resolveQuality(videoId, qualityId) ?: return
        val clipboard = getApplication<Application>().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("media url", quality.url))
        Toast.makeText(getApplication(), "Media link copied", Toast.LENGTH_SHORT).show()
    }

    private fun resolveQuality(videoId: String, qualityId: String): QualityOption? {
        val group = _sheetState.value.videos.firstOrNull { it.id == videoId } ?: return null
        return group.qualities.firstOrNull { it.id == qualityId }
    }

    private fun enqueueQuality(group: VideoGroup, quality: QualityOption) {
        val now = System.currentTimeMillis()
        val fileName = ensureExtension(group.displayName, quality.contentType)
        val job = DownloadJob(
            id = UUID.randomUUID().toString(),
            url = quality.url,
            hostLabel = group.hostLabel,
            fileName = fileName,
            state = DownloadState.QUEUED,
            totalBytes = group.contentLength ?: 0L,
            downloadedBytes = 0L,
            tempPath = null,
            publishedUri = null,
            destination = null,
            errorReason = null,
            createdAt = now,
            updatedAt = now,
            tabId = group.tabId,
            documentId = group.documentId,
        )
        _sheetOpen.value = false
        viewModelScope.launch {
            queue.enqueue(job)
            DownloadForegroundService.start(getApplication())
        }
    }

    private fun ensureExtension(displayName: String?, contentType: String?): String {
        val base = displayName?.takeIf { it.isNotBlank() } ?: "video-${now()}"
        val ext = when {
            contentType?.contains("webm") == true -> "webm"
            contentType?.contains("ogg") == true -> "ogg"
            contentType?.contains("quicktime") == true -> "mov"
            else -> "mp4"
        }
        return if (base.contains('.')) base else "$base.$ext"
    }

    private fun now(): Long = System.currentTimeMillis()
}