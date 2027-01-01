package com.hyperdm.app.di

import com.hyperdm.app.downloads.PendingEditorRequest
import com.hyperdm.app.features.browseractions.LinkPreviewRequest
import com.hyperdm.app.features.downloadeditor.DownloadEditorOrigin
import com.hyperdm.app.features.linkgrabber.GrabberDownloadBatch
import com.hyperdm.app.features.linkgrabber.GrabberLaunchRequest
import com.hyperdm.app.features.pageresources.PageResourceRow
import com.hyperdm.app.features.savedpages.PendingSavedPageRequest
import com.hyperdm.downloads.cloud.CloudLink
import dagger.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Wave 1 / Worker 3: the global mutable `Pending*` / `*Handoff` singletons are retired into
 * Hilt-managed holders.
 *
 * Every holder is a `@Singleton` with an `@Inject` constructor, so Hilt provides it without a
 * `@Provides` method. Each holder owns a [MutableStateFlow] and clears it with a single atomic
 * `getAndUpdate`, which removes the read-then-clear race the old `value.also { value = null }`
 * implementations had.
 *
 * Privacy: holders only ever store the value handed to them. Nothing here logs, persists, or
 * copies a raw URL, cookie, or token.
 */

/** One-shot navigation destination requested by an external deep link. */
@Singleton
class PendingDestinationHolder @Inject constructor() {

    private val _route = MutableStateFlow<String?>(null)
    val route: StateFlow<String?> = _route.asStateFlow()

    fun set(value: String?) {
        _route.value = value
    }

    fun consume(): String? = _route.getAndUpdate { null }
}

/** One-shot shared/imported text arriving via `ACTION_SEND`. */
@Singleton
class PendingShareHolder @Inject constructor() {

    private val _text = MutableStateFlow<String?>(null)
    val text: StateFlow<String?> = _text.asStateFlow()

    fun accept(text: String?) {
        if (!text.isNullOrBlank()) _text.value = text.trim()
    }

    fun consume(): String? = _text.getAndUpdate { null }
}

/** One-shot browser/captured request to open the add-link editor. */
@Singleton
class PendingEditorRequestHolder @Inject constructor() {

    private val _request = MutableStateFlow<PendingEditorRequest.Request?>(null)
    val request: StateFlow<PendingEditorRequest.Request?> = _request.asStateFlow()

    fun accept(
        url: String,
        origin: DownloadEditorOrigin,
        tabId: String? = null,
        documentId: String? = null,
    ) {
        if (url.isBlank()) return
        _request.value = PendingEditorRequest.Request(url.trim(), origin, tabId, documentId)
    }

    fun consume(): PendingEditorRequest.Request? = _request.getAndUpdate { null }
}

/** One-shot link delivered by `ACTION_VIEW`. */
@Singleton
class PendingOpenUrlHolder @Inject constructor() {

    private val _url = MutableStateFlow<String?>(null)
    val url: StateFlow<String?> = _url.asStateFlow()

    fun set(value: String?) {
        _url.value = value
    }

    fun consume(): String? = _url.getAndUpdate { null }
}

/** Bounded batch of validated links handed to the browser. */
@Singleton
class PendingUrlBurstHolder @Inject constructor() {

    private val _urls = MutableStateFlow<List<String>>(emptyList())
    val urls: StateFlow<List<String>> = _urls.asStateFlow()

    fun set(values: List<String>) {
        _urls.value = values.distinct().take(MAX_BURST)
    }

    fun consume(): List<String> = _urls.getAndUpdate { emptyList() }

    companion object {
        const val MAX_BURST = 20
    }
}

/** Read-only snapshot of the selected tab's page resources. */
@Singleton
class PendingPageResourcesHolder @Inject constructor() {

    private val _rows = MutableStateFlow<List<PageResourceRow>>(emptyList())
    val rows: StateFlow<List<PageResourceRow>> = _rows.asStateFlow()

    fun set(values: List<PageResourceRow>) {
        _rows.value = values.take(MAX_ROWS)
    }

    fun consume(): List<PageResourceRow> = _rows.getAndUpdate { emptyList() }

    companion object {
        const val MAX_ROWS = 40
    }
}

/** One-shot URL the overlay video player should open. */
@Singleton
class PendingPlayerUrlHolder @Inject constructor() {

    private val _url = MutableStateFlow<String?>(null)
    val url: StateFlow<String?> = _url.asStateFlow()

    fun set(value: String?) {
        _url.value = value
    }

    fun consume(): String? = _url.getAndUpdate { null }
}

/** The classified cloud link that opened the Cloud Picker. */
@Singleton
class PendingCloudLinkHolder @Inject constructor() {

    private val _link = MutableStateFlow<CloudLink?>(null)
    val link: StateFlow<CloudLink?> = _link.asStateFlow()

    fun set(link: CloudLink?) {
        _link.value = link
    }

    fun clear() {
        _link.value = null
    }

    fun consume(): CloudLink? = _link.getAndUpdate { null }
}

/** One-shot request from the browser to archive the current page. */
@Singleton
class PendingSavedPageHolder @Inject constructor() {

    private val _request = MutableStateFlow<PendingSavedPageRequest?>(null)
    val request: StateFlow<PendingSavedPageRequest?> = _request.asStateFlow()

    fun set(request: PendingSavedPageRequest?) {
        _request.value = request
    }

    fun consume(): PendingSavedPageRequest? = _request.getAndUpdate { null }
}

/** Browser → Link Grabber launch payload. */
@Singleton
class PendingLinkGrabberLaunchHolder @Inject constructor() {

    private val _request = MutableStateFlow<GrabberLaunchRequest?>(null)
    val request: StateFlow<GrabberLaunchRequest?> = _request.asStateFlow()

    fun set(request: GrabberLaunchRequest?) {
        _request.value = request
    }

    fun consume(): GrabberLaunchRequest? = _request.getAndUpdate { null }
}

/** Grabber "Download selected" batch handed to the Downloads queue. */
@Singleton
class PendingGrabberDownloadBatchHolder @Inject constructor() {

    private val _batch = MutableStateFlow<GrabberDownloadBatch?>(null)
    val batch: StateFlow<GrabberDownloadBatch?> = _batch.asStateFlow()

    fun set(batch: GrabberDownloadBatch?) {
        _batch.value = batch
    }

    fun consume(): GrabberDownloadBatch? = _batch.getAndUpdate { null }
}

/** One-shot request to open the Link Preview route. */
@Singleton
class PendingLinkPreviewHolder @Inject constructor() {

    private val _request = MutableStateFlow<LinkPreviewRequest?>(null)
    val request: StateFlow<LinkPreviewRequest?> = _request.asStateFlow()

    fun set(request: LinkPreviewRequest?) {
        _request.value = request
    }

    fun clear() {
        _request.value = null
    }

    fun consume(): LinkPreviewRequest? = _request.getAndUpdate { null }
}

/**
 * Access point for Compose / non-injected call sites that cannot use constructor injection.
 * Every holder is a `@Singleton`, so repeated lookups return the same instance.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface HandoffEntryPoint {
    fun pendingDestinationHolder(): PendingDestinationHolder
    fun pendingShareHolder(): PendingShareHolder
    fun pendingEditorRequestHolder(): PendingEditorRequestHolder
    fun pendingOpenUrlHolder(): PendingOpenUrlHolder
    fun pendingUrlBurstHolder(): PendingUrlBurstHolder
    fun pendingPageResourcesHolder(): PendingPageResourcesHolder
    fun pendingPlayerUrlHolder(): PendingPlayerUrlHolder
    fun pendingCloudLinkHolder(): PendingCloudLinkHolder
    fun pendingSavedPageHolder(): PendingSavedPageHolder
    fun pendingLinkGrabberLaunchHolder(): PendingLinkGrabberLaunchHolder
    fun pendingGrabberDownloadBatchHolder(): PendingGrabberDownloadBatchHolder
    fun pendingLinkPreviewHolder(): PendingLinkPreviewHolder
}
