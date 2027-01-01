package com.hyperdm.app.downloads

import com.hyperdm.app.di.PendingEditorRequestHolder
import com.hyperdm.app.features.downloadeditor.DownloadEditorOrigin
import kotlinx.coroutines.flow.StateFlow

/**
 * One-way holder for a browser/captured request to open the add-link editor.
 *
 * The browser/capture surface accepts a URL together with its [DownloadEditorOrigin] and
 * optional tab/document attribution; [DownloadsScreen] consumes it once. In-memory only —
 * no raw URL is persisted or logged here.
 *
 * State now lives in [PendingEditorRequestHolder]; this object is a source-compatible facade
 * kept for existing call sites.
 */
object PendingEditorRequest {

    data class Request(
        val url: String,
        val origin: DownloadEditorOrigin,
        val tabId: String? = null,
        val documentId: String? = null,
    )

    @Volatile
    internal var holder: PendingEditorRequestHolder = PendingEditorRequestHolder()

    val request: StateFlow<Request?> get() = holder.request

    fun accept(url: String, origin: DownloadEditorOrigin, tabId: String? = null, documentId: String? = null) =
        holder.accept(url, origin, tabId, documentId)

    fun consume(): Request? = holder.consume()

    internal fun resetForTest() {
        holder = PendingEditorRequestHolder()
    }
}
