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

    val results: StateFlow<List<GrabbedLink>> = combine(_allLinks, _config, _existingNames) { all, cfg, existing ->
        LinkGrabberFilter.apply(all, cfg, existing).sortedWith(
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
    }

    private fun mergePages(pages: Collection<String>) {
        val next = (_pageLinks.value + pages).distinct()
        _pageLinks.value = next
    }

    fun clearResults() {
        cancelScan()
        _allLinks.value = emptyList()
        _pageLinks.value = emptyList()
        _selectedUrls.value = emptySet()
        _progress.value = LinkGrabberEngine.Progress()
    }

    fun toggleSelected(url: String) {
        _selectedUrls.value = if (url in _selectedUrls.value) _selectedUrls.value - url else _selectedUrls.value + url
    }

    fun setSelectAllSelected(selected: Boolean) {
        _selectedUrls.value = if (selected) results.value.mapTo(mutableSetOf()) { it.url } else emptySet()
    }

    fun selectedLinks(): List<GrabbedLink> {
        val selected = _selectedUrls.value
        return results.value.filter { it.url in selected }
    }

    fun exportLinksText(onlySelected: Boolean): String {
        val source = if (onlySelected && _selectedUrls.value.isNotEmpty()) selectedLinks() else results.value
        return LinkGrabberFilter.exportLinks(source)
    }

    fun exportPageLinksText(): String =
        LinkGrabberFilter.exportPageLinks(results.value, _pageLinks.value + inputText.value.let(::parseSeeds))

    /** Default save action when the lead does not supply a callback: hands batch to Downloads. */
    fun requestDownloadSelected(): Int {
        val chosen = selectedLinks().ifEmpty { results.value }
        if (chosen.isEmpty()) return 0
        val opts = _saveOptions.value
        val existingLower = _existingNames.value.map { it.lowercase() }.toSet()
        val filtered = if (opts.skipExistingFileNames) chosen.filter { it.fileName.lowercase() !in existingLower } else chosen
        if (filtered.isEmpty()) return 0
        val urls = filtered.map { it.url }
        PendingGrabberDownloadBatch.set(
            GrabberDownloadBatch(
                urls = urls,
                openEditor = opts.openEditor,
                fileNamePrefix = opts.fileNamePrefix,
                fileNameSuffix = opts.fileNameSuffix,
            ),
        )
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
