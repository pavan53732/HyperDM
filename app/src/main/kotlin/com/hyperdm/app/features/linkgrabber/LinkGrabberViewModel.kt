package com.hyperdm.app.features.linkgrabber

import android.content.Context
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.app.R
import com.hyperdm.core.network.HttpClient
import com.hyperdm.downloads.DownloadJobRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class LinkGrabberViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val httpClient: HttpClient,
    private val downloadJobRepository: DownloadJobRepository,
    private val cloudGrabberHook: CloudGrabberHook,
) : ViewModel() {

    private val store = LinkGrabberStore(context)
    private val engine = LinkGrabberEngine(HttpClientGrabberFetcher(httpClient))

    val inputText = MutableStateFlow("")
    private val _config = MutableStateFlow(store.loadConfig())
    val config: StateFlow<LinkGrabberConfig> = _config.asStateFlow()

    private val _saveOptions = MutableStateFlow(store.loadSaveOptions())
    val saveOptions: StateFlow<GrabberSaveOptions> = _saveOptions.asStateFlow()

    private val _allLinks = MutableStateFlow<List<GrabbedLink>>(emptyList())
    private val _pageLinks = MutableStateFlow<List<String>>(emptyList())
    private val _existingNames = MutableStateFlow<List<String>>(emptyList())

    // Cloud links (Google Drive / Dropbox / MEGA, 2.6.16) are expanded through the W12-08 hook
    // before they are published: the raw cloud row is replaced by its non-secret `cloud://` items.
    // `null` means no cloud row has been seen yet, so the raw scan rows are published unchanged.
    private val _cloudExpanded = MutableStateFlow<List<GrabbedLink>?>(null)
    private val _cloudItems = MutableStateFlow<List<CloudGrabberItem>>(emptyList())
    val cloudItems: StateFlow<List<CloudGrabberItem>> = _cloudItems.asStateFlow()
    private var expandJob: Job? = null

    val results: StateFlow<List<GrabbedLink>> = combine(
        _allLinks,
        _cloudExpanded,
        _config,
        _existingNames,
    ) { all, expanded, cfg, existing ->
        LinkGrabberFilter.apply(expanded ?: all, cfg, existing).sortedWith(
            compareByDescending<GrabbedLink> { it.kind != LinkKind.WEB_PAGE }.thenBy { it.fileName.lowercase() },
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val pageLinks: StateFlow<List<String>> = _pageLinks.asStateFlow()

    private val _selectedUrls = MutableStateFlow<Set<String>>(emptySet())
    val selectedUrls: StateFlow<Set<String>> = _selectedUrls.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _progress = MutableStateFlow(LinkGrabberEngine.Progress())
    val progress: StateFlow<LinkGrabberEngine.Progress> = _progress.asStateFlow()

    val showFullFileName = MutableStateFlow(store.showFullFileName())

    @StringRes
    private val _notice = MutableStateFlow<Int?>(null)
    val notice: StateFlow<Int?> = _notice.asStateFlow()

    private var scanJob: Job? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _existingNames.value = runCatching {
                downloadJobRepository.getAll().map { it.fileName }
            }.getOrDefault(emptyList())
        }
        // Consume any browser handoff already queued before this screen opened.
        consumeLaunchHandoff()
    }

    fun setInputText(value: String) { inputText.value = value }

    fun setShowFullFileName(value: Boolean) {
        showFullFileName.value = value
        store.setShowFullFileName(value)
    }

    fun updateConfig(transform: (LinkGrabberConfig) -> LinkGrabberConfig) {
        val next = transform(_config.value)
        _config.value = next
        store.saveConfig(next)
    }

    fun updateSaveOptions(transform: (GrabberSaveOptions) -> GrabberSaveOptions) {
        val next = transform(_saveOptions.value)
        _saveOptions.value = next
        store.saveOptions(next)
    }

    /** Applies a browser handoff once (captured links appear immediately; URLs seed the input). */
    fun consumeLaunchHandoff(): Boolean {
        val request = PendingLinkGrabberLaunch.consume() ?: return false
        applyLaunch(request)
        return true
    }

    private fun applyLaunch(request: GrabberLaunchRequest) {
        if (request.tabUrls.isNotEmpty()) {
            val existing = inputText.value.trim()
            inputText.value = if (existing.isEmpty()) request.tabUrls.joinToString("\n")
            else (existing + "\n" + request.tabUrls.joinToString("\n"))
        }
        if (request.capturedLinks.isNotEmpty()) {
            mergeLinks(request.capturedLinks)
            _selectedUrls.value = _selectedUrls.value + request.capturedLinks.map { it.url }
            _notice.value = R.string.wave9_grabber_handoff_loaded
        }
        if (request.autoStartScan) startScan()
    }

    fun consumePendingBatch(): GrabberDownloadBatch? = PendingGrabberDownloadBatch.consume()

    fun startScan() {
        if (_isScanning.value) return
        val seeds = parseSeeds(inputText.value)
        if (seeds.isEmpty()) {
            _notice.value = R.string.wave9_grabber_no_urls
            return
        }
        val cfg = _config.value
        if (!LinkGrabberFilter.isFilterValid(cfg)) {
            _notice.value = R.string.wave9_grabber_invalid_filter
            return
        }
        val existingSnapshot = _existingNames.value
        _isScanning.value = true
        _progress.value = LinkGrabberEngine.Progress()
        scanJob = viewModelScope.launch {
            try {
                engine.scan(
                    seedUrls = seeds,
                    config = cfg,
                    existingFileNames = existingSnapshot,
                    onBatch = { batch, pages ->
                        if (batch.isNotEmpty()) mergeLinks(batch)
                        if (pages.isNotEmpty()) mergePages(pages)
                    },
                    onProgress = { p -> _progress.value = p },
                )
                _notice.value = R.string.wave9_grabber_scan_finished
            } catch (ce: CancellationException) {
                _notice.value = R.string.wave9_grabber_scan_cancelled
                throw ce
            } finally {
                _isScanning.value = false
            }
        }
    }

    fun cancelScan() {
        scanJob?.cancel()
        scanJob = null
        _isScanning.value = false
    }

    @Synchronized
    private fun mergeLinks(batch: List<GrabbedLink>) {
        val merged = LinkedHashMap<String, GrabbedLink>()
        _allLinks.value.forEach { merged[it.url] = it }
        batch.forEach { incoming ->
            val prior = merged[incoming.url]
            merged[incoming.url] = if (prior != null) {
                // Prefer richer metadata from later probes; keep best known filename.
                incoming.copy(
                    fileName = if (incoming.fileName.isNotBlank()) incoming.fileName else prior.fileName,
                    sizeBytes = incoming.sizeBytes ?: prior.sizeBytes,
                    durationSeconds = incoming.durationSeconds ?: prior.durationSeconds,
                    mimeType = incoming.mimeType ?: prior.mimeType,
                    pageTitle = incoming.pageTitle ?: prior.pageTitle,
                    anchorText = incoming.anchorText ?: prior.anchorText,
                )
            } else incoming
        }
        _allLinks.value = merged.values.toList()
        scheduleCloudExpansion()
    }

    /**
     * Expands cloud-host rows into their `cloud://` items off the main thread. The W12-08 hook
     * resolves Drive/Dropbox/MEGA links through the same resolvers as the Cloud Picker; resolver
     * failures become honest non-READY items, so a failed expansion never drops the row silently.
     */
    private fun scheduleCloudExpansion() {
        expandJob?.cancel()
        val rows = _allLinks.value
        if (rows.none { cloudGrabberHook.isCloudHost(it.url) }) {
            _cloudExpanded.value = null
            _cloudItems.value = emptyList()
            return
        }
        expandJob = viewModelScope.launch {
            val expansions = withContext(Dispatchers.IO) { cloudGrabberHook.expandAll(rows) }
            val items = LinkedHashMap<String, CloudGrabberItem>()
            for (expansion in expansions) {
                for (item in expansion.items) items.putIfAbsent(item.id, item)
            }
            val bySource = expansions.groupBy { it.sourceUrl }
            val emitted = HashSet<String>()
            val expanded = ArrayList<GrabbedLink>(rows.size)
            for (row in rows) {
                val matched = bySource[row.url]
                if (matched == null) {
                    if (emitted.add(row.url)) expanded += row
                    continue
                }
                for (expansion in matched) {
                    for (item in expansion.items) {
                        if (emitted.add(item.id)) expanded += item.grabbed
                    }
                }
            }
            _cloudItems.value = items.values.toList()
            _cloudExpanded.value = expanded
            // Keep the selection in step with the published rows: live ids stay selected, and a
            // selected raw cloud link maps to its selectable expanded items.
            val live = expanded.mapTo(HashSet()) { it.url }
            val next = LinkedHashSet<String>()
            for (url in _selectedUrls.value) {
                if (url in live) {
                    next += url
                } else {
                    bySource[url]?.forEach { expansion ->
                        expansion.items.filter { it.selectable }.forEach { next += it.id }
                    }
                }
            }
            if (next != _selectedUrls.value) _selectedUrls.value = next
        }
    }

    /** The cloud item behind a published row, or null for a plain (non-cloud) row. */
    fun cloudItemFor(url: String): CloudGrabberItem? = _cloudItems.value.firstOrNull { it.id == url }

    private fun mergePages(pages: Collection<String>) {
        val next = (_pageLinks.value + pages).distinct()
        _pageLinks.value = next
    }

    fun clearResults() {
        cancelScan()
        expandJob?.cancel()
        expandJob = null
        _allLinks.value = emptyList()
        _pageLinks.value = emptyList()
        _cloudExpanded.value = null
        _cloudItems.value = emptyList()
        _selectedUrls.value = emptySet()
        _progress.value = LinkGrabberEngine.Progress()
    }

    fun toggleSelected(url: String) {
        if (cloudItemFor(url)?.selectable == false) return
        _selectedUrls.value = if (url in _selectedUrls.value) _selectedUrls.value - url else _selectedUrls.value + url
    }

    /** Only rows that can actually be queued are selected: non-READY cloud items stay unticked. */
    fun setSelectAllSelected(selected: Boolean) {
        _selectedUrls.value = if (selected) {
            selectableResults().mapTo(mutableSetOf()) { it.url }
        } else {
            emptySet()
        }
    }

    /** Rows that may be ticked: plain links plus READY cloud items. */
    fun selectableResults(): List<GrabbedLink> =
        results.value.filter { cloudItemFor(it.url)?.selectable ?: true }

    fun selectedLinks(): List<GrabbedLink> {
        val selected = _selectedUrls.value
        return results.value.filter { it.url in selected }
    }

    fun exportLinksText(onlySelected: Boolean): String {
        val source = if (onlySelected && _selectedUrls.value.isNotEmpty()) selectedLinks() else results.value
        // Cloud rows export as the share link the user pasted, never the internal cloud:// identity.
        val exportable = source.map { link ->
            cloudItemFor(link.url)?.shareUrl?.let { link.copy(url = it) } ?: link
        }
        return LinkGrabberFilter.exportLinks(exportable)
    }

    fun exportPageLinksText(): String =
        LinkGrabberFilter.exportPageLinks(results.value, _pageLinks.value + inputText.value.let(::parseSeeds))

    /** Default save action when the lead does not supply a callback: hands batch to Downloads. */
    fun requestDownloadSelected(): Int {
        val chosen = selectedLinks().ifEmpty { selectableResults() }
        if (chosen.isEmpty()) return 0
        val opts = _saveOptions.value
        val cloudById = _cloudItems.value.associateBy { it.id }
        val chosenCloud = chosen.mapNotNull { cloudById[it.url] }.distinctBy { it.id }
        val chosenPlain = chosen.filter { it.url !in cloudById }
        val existingLower = _existingNames.value.map { it.lowercase() }.toSet()
        val filtered = if (opts.skipExistingFileNames) chosenPlain.filter { it.fileName.lowercase() !in existingLower } else chosenPlain
        // READY cloud items queue through the W12-08 handoff; bearer-auth and restricted items are
        // reported as blocked instead of being enqueued as broken URLs.
        val cloudResult = if (chosenCloud.isNotEmpty()) {
            CloudGrabberHandoff.toBatch(chosenCloud, opts, _existingNames.value)
        } else {
            null
        }
        val urls = filtered.map { it.url } + cloudResult?.batch?.urls.orEmpty()
        if (urls.isEmpty()) {
            if (cloudResult?.hasBlocked == true) _notice.value = R.string.wave12_grabber_cloud_blocked_selected
            return 0
        }
        PendingGrabberDownloadBatch.set(
            GrabberDownloadBatch(
                urls = urls,
                openEditor = opts.openEditor,
                fileNamePrefix = opts.fileNamePrefix,
                fileNameSuffix = opts.fileNameSuffix,
            ),
        )
        if (cloudResult?.hasBlocked == true) _notice.value = R.string.wave12_grabber_cloud_blocked_selected
        return urls.size
    }

    fun consumeNotice() {
        _notice.value = null
    }

    override fun onCleared() {
        cancelScan()
        super.onCleared()
    }

    companion object {
        fun applyAffixes(fileName: String, prefix: String, suffix: String): String? {
            val dot = fileName.lastIndexOf('.')
            return if (dot > 0) {
                fileName.substring(0, dot) + prefix + suffix + fileName.substring(dot)
            } else {
                fileName + prefix + suffix
            }.takeIf { it.isNotBlank() }
        }

        /** Multi-URL seed parser: full http(s) URLs anywhere in text plus bare `domain.tld` lines. */
        fun parseSeeds(text: String): List<String> {
            val found = LinkedHashSet<String>(LinkUrlParser.extractLinks(text))
            text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.contains(' ') }.forEach { line ->
                if (!line.startsWith("http://", true) && !line.startsWith("https://", true) &&
                    '.' in line && ':' !in line.substringBefore('/')
                ) {
                    LinkUrlParser.normalize("https://$line")?.let(found::add)
                }
            }
            return found.toList()
        }
    }
}
