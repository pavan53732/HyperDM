package com.hyperdm.app.downloads

import com.hyperdm.app.features.downloadeditor.DownloadEditorOrigin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One-way holder for a browser/captured request to open the add-link editor.
 *
 * The browser/capture surface accepts a URL together with its [DownloadEditorOrigin] and
 * optional tab/document attribution; [DownloadsScreen] consumes it once. In-memory only —
 * no raw URL is persisted or logged here.
 */
object PendingEditorRequest {

    data class Request(
        val url: String,
        val origin: DownloadEditorOrigin,
        val tabId: String? = null,
        val documentId: String? = null,
    )

    private val _request = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = _request.asStateFlow()

    fun accept(url: String, origin: DownloadEditorOrigin, tabId: String? = null, documentId: String? = null) {
        if (url.isBlank()) return
        _request.value = Request(url.trim(), origin, tabId, documentId)
    }

    fun consume(): Request? {
        val current = _request.value
        _request.value = null
        return current
    }
}
