package com.hyperdm.app.features.browseractions

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.hyperdm.app.PendingDestination
import com.hyperdm.app.R
import com.hyperdm.app.downloads.PendingEditorRequest
import com.hyperdm.app.features.downloadeditor.DownloadEditorOrigin
import com.hyperdm.app.features.linkgrabber.LinkFileNameResolver
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Locale
import javax.inject.Inject

data class LinkPreviewMetadata(
    val contentType: String? = null,
    val fileName: String? = null,
    val sizeBytes: Long? = null,
)

@HiltViewModel
class LinkPreviewViewModel @Inject constructor(
    private val httpClient: HttpClient,
) : androidx.lifecycle.ViewModel() {

    private val iconCache = android.util.LruCache<String, Bitmap>(12)

    suspend fun loadImage(url: String, userAgent: String?): Bitmap? = withContext(Dispatchers.IO) {
        val key = "${userAgent.orEmpty()}|$url"
        iconCache.get(key)?.let { return@withContext it }
        val bitmap = try {
            httpClient.withTransferResponse(
                ctx = RequestContext(url = url, headers = userAgent?.let { mapOf("User-Agent" to it) } ?: emptyMap()),
                offset = 0,
            ) { response ->
                val stream = response.body?.byteStream() ?: return@withTransferResponse null
                val bytes = readLimited(stream, MAX_IMAGE_BYTES)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            null
        }
        if (bitmap != null) iconCache.put(key, bitmap)
        bitmap
    }

    suspend fun probeMetadata(url: String, userAgent: String?): LinkPreviewMetadata = withContext(Dispatchers.IO) {
        try {
            httpClient.withTransferResponse(
                ctx = RequestContext(url = url, headers = userAgent?.let { mapOf("User-Agent" to it) } ?: emptyMap()),
                offset = 0,
                rangeLength = 1L,
            ) { response ->
                val headers = response.headers.toMap()
                val cd = response.header("Content-Disposition")
                val name = LinkFileNameResolver.fromContentDisposition(cd)
                    ?: LinkFileNameResolver.fromUrl(response.request.url.toString())
                LinkPreviewMetadata(
                    contentType = response.header("Content-Type"),
                    fileName = name,
                    sizeBytes = response.body?.let { body ->
                        val cr = response.header("Content-Range")
                        cr?.substringAfter('/', "")?.toLongOrNull() ?: body.contentLength().takeIf { it > 1 }
                    } ?: response.header("Content-Length")?.toLongOrNull(),
                )
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            LinkPreviewMetadata(fileName = LinkFileNameResolver.fromUrl(url))
        }
    }

    private fun readLimited(input: java.io.InputStream, max: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (total < max) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), max - total).toInt())
            if (read < 0) break
            out.write(buffer, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private companion object {
        const val MAX_IMAGE_BYTES: Long = 32L * 1024L * 1024L
    }
}

/**
 * Link Previews screen (2.6.19–2.6.23):
 * - Back/Forward history, pull-to-refresh pages, dark mode with optional off state, find-in-page.
 * - Zoomable images and audio/video preview with custom User-Agent.
 * - Open original URL / open current URL, download with server filename/title detection.
 * - Magnet links handled from webpage preview or direct magnet URLs.
 * - `bypassBlockers` mode skips userscripts/custom styling and disables cache (2.6.19).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkPreviewScreen(
    request: LinkPreviewRequest,
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit = { url ->
        com.hyperdm.app.browser.PendingOpenUrl.set(url)
        PendingDestination.set("browser")
    },
    onDownload: (String) -> Unit = { url ->
        PendingEditorRequest.accept(url, DownloadEditorOrigin.BROWSER)
        PendingDestination.set("downloads")
    },
    modifier: Modifier = Modifier,
    viewModel: LinkPreviewViewModel = hiltViewModel(),
) {
    val context = LocalContext.current

    var currentUrl by remember(request) { mutableStateOf(request.url) }
    var bypassActive by remember(request) { mutableStateOf(request.bypassBlockers) }
    var darkMode by remember { mutableStateOf(false) }
    var customUserAgent by remember(request) { mutableStateOf(request.userAgent.orEmpty()) }
    var showUaDialog by remember { mutableStateOf(false) }
    var overflowOpen by remember { mutableStateOf(false) }
    var findOpen by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var magnetLink by remember { mutableStateOf<String?>(null) }

    val webViewRef = remember { mutableStateOf<PullToRefreshWebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var pageProgress by remember { mutableIntStateOf(0) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var pageReloadKey by remember { mutableIntStateOf(0) }

    // Classify the current URL with best-known MIME type from probing.
    val metadata by produceState(initialValue = LinkPreviewMetadata(), key1 = currentUrl, key2 = customUserAgent) {
        val directKind = LinkPreviewClassifier.classify(currentUrl)
        value = if (directKind != LinkPreviewKind.WEB_PAGE && directKind != LinkPreviewKind.MAGNET) {
            viewModel.probeMetadata(currentUrl, customUserAgent.ifBlank { null })
        } else {
            LinkPreviewMetadata(fileName = LinkFileNameResolver.fromUrl(currentUrl))
        }
    }
    val previewKind = remember(currentUrl, metadata.contentType) {
        val directKind = LinkPreviewClassifier.classify(currentUrl)
        if (directKind != LinkPreviewKind.WEB_PAGE) directKind
        else LinkPreviewClassifier.classify(currentUrl, metadata.contentType)
    }

    BackHandler {
        val wv = webViewRef.value
        if (previewKind == LinkPreviewKind.WEB_PAGE && wv != null && wv.canGoBack()) wv.goBack()
        else onBack()
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    // The raw URL is never rendered passively: preview targets are routinely
                    // signed, so the query string can carry credentials. Only the path is shown
                    // beneath the host; the deliberate "copy full URL" action reveals the rest.
                    val displayPath = LinkPreviewClassifier.redactedPathSegment(currentUrl)
                    Column {
                        Text(
                            text = LinkPreviewClassifier.hostLabel(currentUrl),
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (displayPath.isNotEmpty()) {
                            Text(
                                text = displayPath,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.wave9_back))
                    }
                },
                actions = {
                    IconButton(
                        onClick = { webViewRef.value?.let { if (it.canGoBack()) it.goBack() } },
                        enabled = previewKind == LinkPreviewKind.WEB_PAGE && canGoBack,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.wave9_preview_back))
                    }
                    IconButton(
                        onClick = { webViewRef.value?.let { if (it.canGoForward()) it.goForward() } },
                        enabled = previewKind == LinkPreviewKind.WEB_PAGE && canGoForward,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = stringResource(R.string.wave9_preview_forward))
                    }
                    if (previewKind == LinkPreviewKind.WEB_PAGE) {
                        IconButton(onClick = { findOpen = !findOpen }) {
                            Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.wave9_preview_find))
                        }
                    }
                    Box {
                        IconButton(onClick = { overflowOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.wave9_more_options))
                        }
                        DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_preview_open_original)) },
                                onClick = { overflowOpen = false; onOpenUrl(request.initialUrl) },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_preview_open_current)) },
                                onClick = {
                                    overflowOpen = false
                                    val target = webViewRef.value?.url ?: currentUrl
                                    onOpenUrl(target)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_preview_refresh)) },
                                onClick = {
                                    overflowOpen = false
                                    refreshTick++
                                    webViewRef.value?.reload()
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (darkMode) R.string.wave9_preview_disable_dark_mode
                                            else R.string.wave9_preview_enable_dark_mode,
                                        ),
                                    )
                                },
                                onClick = {
                                    overflowOpen = false
                                    darkMode = !darkMode
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (bypassActive) R.string.wave9_preview_blockers_bypassed
                                            else R.string.wave9_preview_bypass_hint,
                                        ),
                                    )
                                },
                                onClick = {
                                    overflowOpen = false
                                    bypassActive = !bypassActive
                                    pageReloadKey++
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_preview_user_agent)) },
                                onClick = { overflowOpen = false; showUaDialog = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_preview_copy_url)) },
                                onClick = {
                                    overflowOpen = false
                                    val target = webViewRef.value?.url ?: currentUrl
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("url", target))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_preview_download)) },
                                onClick = {
                                    overflowOpen = false
                                    val target = webViewRef.value?.url ?: currentUrl
                                    onDownload(target)
                                },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                    actionIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (pageProgress in 1..99 && previewKind == LinkPreviewKind.WEB_PAGE) {
                LinearProgressIndicator(
                    progress = { pageProgress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (findOpen && previewKind == LinkPreviewKind.WEB_PAGE) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    OutlinedTextField(
                        value = findQuery,
                        onValueChange = { q ->
                            findQuery = q
                            webViewRef.value?.findAllAsync(q)
                        },
                        singleLine = true,
                        label = { Text(stringResource(R.string.wave9_preview_find)) },
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { webViewRef.value?.findNext(false) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                    IconButton(onClick = { webViewRef.value?.findNext(true) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                    }
                    TextButton(onClick = {
                        findOpen = false
                        webViewRef.value?.clearMatches()
                    }) { Text(stringResource(R.string.wave9_grabber_close)) }
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (previewKind) {
                    LinkPreviewKind.WEB_PAGE -> {
                        key(previewKind, bypassActive, customUserAgent, pageReloadKey) {
                            WebPagePreview(
                                url = currentUrl,
                                darkMode = darkMode,
                                bypassBlockers = bypassActive,
                                userAgent = customUserAgent.ifBlank { null },
                                onWebViewCreated = { wv -> webViewRef.value = wv },
                                onPageStarted = { url ->
                                    if (url != null && url.isNotBlank()) currentUrl = url
                                    magnetLink = null
                                },
                                onNavigationStateChanged = { back, fwd ->
                                    canGoBack = back
                                    canGoForward = fwd
                                },
                                onProgressChanged = { pageProgress = it },
                                onMagnetIntercepted = { magnetLink = it },
                            )
                        }
                        // Keep pull-to-refresh & dark mode reactive without recreating WebView.
                        LaunchedEffect(refreshTick) {
                            if (refreshTick > 0) webViewRef.value?.reload()
                        }
                    }
                    LinkPreviewKind.IMAGE -> {
                        ZoomableImagePreview(
                            url = currentUrl,
                            userAgent = customUserAgent.ifBlank { null },
                            viewModel = viewModel,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    LinkPreviewKind.VIDEO, LinkPreviewKind.AUDIO -> {
                        MediaStreamPreview(
                            url = currentUrl,
                            isAudio = previewKind == LinkPreviewKind.AUDIO,
                            userAgent = customUserAgent.ifBlank { null },
                            title = metadata.fileName ?: LinkFileNameResolver.fromUrl(currentUrl),
                            sizeBytes = metadata.sizeBytes,
                            onDownload = { onDownload(currentUrl) },
                        )
                    }
                    LinkPreviewKind.MAGNET -> {
                        MagnetPreviewCard(
                            magnetUrl = currentUrl,
                            onOpenMagnet = { openMagnetExternally(context, it) },
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }

                magnetLink?.let { magnet ->
                    Surface(
                        tonalElevation = 4.dp,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.wave9_preview_magnet_found), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    LinkPreviewClassifier.magnetDisplayName(magnet),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            TextButton(onClick = {
                                openMagnetExternally(context, magnet)
                                onDownload(magnet)
                            }) { Text(stringResource(R.string.wave9_preview_open_magnet)) }
                            TextButton(onClick = { magnetLink = null }) {
                                Text(stringResource(R.string.wave9_grabber_close))
                            }
                        }
                    }
                }
            }
        }
    }

    if (showUaDialog) {
        var uaText by remember { mutableStateOf(customUserAgent) }
        AlertDialog(
            onDismissRequest = { showUaDialog = false },
            title = { Text(stringResource(R.string.wave9_preview_user_agent)) },
            text = {
                OutlinedTextField(
                    value = uaText,
                    onValueChange = { uaText = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.wave9_preview_ua_placeholder)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    customUserAgent = uaText.trim()
                    showUaDialog = false
                    pageReloadKey++
                }) { Text(stringResource(R.string.wave9_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showUaDialog = false }) { Text(stringResource(R.string.wave9_cancel)) }
            },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
private fun WebPagePreview(
    url: String,
    darkMode: Boolean,
    bypassBlockers: Boolean,
    userAgent: String?,
    onWebViewCreated: (PullToRefreshWebView) -> Unit,
    onPageStarted: (String?) -> Unit,
    onNavigationStateChanged: (Boolean, Boolean) -> Unit,
    onProgressChanged: (Int) -> Unit,
    onMagnetIntercepted: (String) -> Unit,
) {
    val context = LocalContext.current
    val latestOnPageStarted by rememberUpdatedState(onPageStarted)
    val latestOnNavChanged by rememberUpdatedState(onNavigationStateChanged)
    val latestOnProgress by rememberUpdatedState(onProgressChanged)
    val latestOnMagnet by rememberUpdatedState(onMagnetIntercepted)
    val latestBypass by rememberUpdatedState(bypassBlockers)

    DisposableEffect(Unit) {
        onDispose {
            // Release the native WebView resources when leaving page preview.
            // The AndroidView onRelease handles detachment and destroy; this hook keeps references clear.
        }
    }

    AndroidView(
        factory = { ctx ->
            PullToRefreshWebView(ctx) { view -> view.reload() }.apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                if (userAgent != null) settings.userAgentString = userAgent
                if (bypassBlockers) settings.cacheMode = WebSettings.LOAD_NO_CACHE
                applyWebViewDarkMode(this, darkMode)

                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val target = request.url?.toString() ?: return false
                        return handlePreviewUri(view.context, target, latestOnMagnet)
                    }

                    override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        latestOnPageStarted(url)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        latestOnPageStarted(url ?: view?.url)
                        latestOnNavChanged(view?.canGoBack() == true, view?.canGoForward() == true)
                        view?.let { wv ->
                            // Inject a dark theme CSS fallback only when blockers bypass is not active.
                            if (darkMode && !latestBypass) {
                                val css = "javascript:(function(){var s=document.getElementById('hyperdm-dark');" +
                                    "if(!s){s=document.createElement('style');s.id='hyperdm-dark';document.head.appendChild(s);}" +
                                    "s.innerHTML='html,body{background:#141414 !important;color:#e6e6e6 !important;}a{color:#8ab4f8 !important;}';})()"
                                wv.loadUrl(css)
                            } else {
                                wv.loadUrl("javascript:(function(){var s=document.getElementById('hyperdm-dark');if(s)s.remove();})()")
                            }
                        }
                    }

                    override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                        super.doUpdateVisitedHistory(view, url, isReload)
                        latestOnNavChanged(view?.canGoBack() == true, view?.canGoForward() == true)
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                        latestOnProgress(newProgress)
                        latestOnNavChanged(view?.canGoBack() == true, view?.canGoForward() == true)
                    }
                }
                loadUrl(url)
                onWebViewCreated(this)
            }
        },
        update = { wv ->
            applyWebViewDarkMode(wv, darkMode)
            wv.settings.cacheMode = if (bypassBlockers) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
        },
        onRelease = { wv ->
            wv.stopLoading()
            wv.clearMatches()
            wv.destroy()
        },
        modifier = Modifier.fillMaxSize(),
    )
}

/** Custom WebView that detects pull-down gestures at scroll top for pull-to-refresh (2.6.20). */
private class PullToRefreshWebView(
    context: Context,
    private val onPullRefresh: (PullToRefreshWebView) -> Unit,
) : WebView(context) {
    private var downY = 0f
    private var triggered = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.y
                triggered = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!triggered && event.pointerCount == 1 && scrollY <= 0 &&
                    event.y - downY > PULL_REFRESH_THRESHOLD_PX
                ) {
                    triggered = true
                    onPullRefresh(this)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> triggered = false
        }
        return super.onTouchEvent(event)
    }

    companion object {
        private const val PULL_REFRESH_THRESHOLD_PX = 220f
    }
}

@Suppress("DEPRECATION")
private fun applyWebViewDarkMode(webView: WebView, enabled: Boolean) {
    webView.setBackgroundColor(if (enabled) 0xFF141414.toInt() else AndroidColor.WHITE)
    runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            webView.settings.isAlgorithmicDarkeningAllowed = enabled
        } else {
            webView.settings.forceDark = if (enabled) WebSettings.FORCE_DARK_ON else WebSettings.FORCE_DARK_OFF
        }
    }.onFailure {
        runCatching {
            webView.settings.forceDark = if (enabled) WebSettings.FORCE_DARK_ON else WebSettings.FORCE_DARK_OFF
        }
    }
}

private fun handlePreviewUri(
    context: Context,
    url: String,
    onMagnetIntercepted: (String) -> Unit,
): Boolean {
    return when {
        url.startsWith("magnet:", ignoreCase = true) -> {
            onMagnetIntercepted(url)
            true
        }
        url.startsWith("http://", true) || url.startsWith("https://", true) -> false
        else -> {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.wave9_no_browser_available, Toast.LENGTH_SHORT).show()
            }
            true
        }
    }
}

@Composable
private fun ZoomableImagePreview(
    url: String,
    userAgent: String?,
    viewModel: LinkPreviewViewModel,
    modifier: Modifier = Modifier,
) {
    val bitmapState by produceState<Bitmap?>(initialValue = null, key1 = url, key2 = userAgent) {
        value = viewModel.loadImage(url, userAgent)
    }
    var scale by remember(url) { mutableFloatStateOf(1f) }
    var offset by remember(url) { mutableStateOf(Offset.Zero) }
    val maxScale = 6f

    Box(
        modifier = modifier
            .background(Color.Black)
            .clipToBounds(),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmapState
        if (bmp == null) {
            CircularProgressIndicator(color = Color.White)
        } else {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = LinkFileNameResolver.fromUrl(url),
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
                    .pointerInputDoubleTapAndZoom(
                        onDoubleTap = { tap ->
                            if (scale > 1.05f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.5f
                                offset = Offset(
                                    ((bmp.width / 2f) - tap.x).coerceIn(-500f, 500f) * 0.4f,
                                    ((bmp.height / 2f) - tap.y).coerceIn(-500f, 500f) * 0.4f,
                                )
                            }
                        },
                        onTransform = { pan, zoom ->
                            val nextScale = (scale * zoom).coerceIn(1f, maxScale)
                            scale = nextScale
                            offset = if (nextScale <= 1.01f) Offset.Zero else offset + pan
                        },
                    ),
            )
        }
    }
}

private fun Modifier.pointerInputDoubleTapAndZoom(
    onDoubleTap: (Offset) -> Unit,
    onTransform: (Offset, Float) -> Unit,
): Modifier = this
    .pointerInput(Unit) {
        detectTapGestures(onDoubleTap = { tap -> onDoubleTap(tap) })
    }
    .pointerInput(Unit) {
        detectTransformGestures { _, pan, zoom, _ ->
            onTransform(pan, zoom)
        }
    }

@Composable
private fun MediaStreamPreview(
    url: String,
    isAudio: Boolean,
    userAgent: String?,
    title: String,
    sizeBytes: Long?,
    onDownload: () -> Unit,
) {
    val context = LocalContext.current
    val player = remember(url, userAgent) {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent?.takeIf { it.isNotBlank() } ?: DEFAULT_MEDIA_UA)
            .setAllowCrossProtocolRedirects(true)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .build()
            .apply {
                setMediaItem(MediaItem.fromUri(url))
                prepare()
                playWhenReady = true
            }
    }
    var errorMessage by remember(player, url) { mutableStateOf<String?>(null) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                errorMessage = error.errorCodeName
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.stop()
            player.release()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(Color.Black).padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (sizeBytes != null && sizeBytes > 0) {
            Text(
                text = "%.2f MB".format(Locale.US, sizeBytes / 1048576.0),
                color = Color.LightGray,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(12.dp))
        errorMessage?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
        }
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = true
                    setBackgroundColor(AndroidColor.BLACK)
                }
            },
            onRelease = { view -> view.player = null },
            modifier = Modifier.fillMaxWidth().height(if (isAudio) 160.dp else 300.dp),
        )
        Spacer(Modifier.height(12.dp))
        androidx.compose.material3.Button(onClick = onDownload) {
            Icon(Icons.Filled.Download, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.wave9_preview_download))
        }
    }
}

private const val DEFAULT_MEDIA_UA =
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0 Mobile Safari/537.36"

@Composable
private fun MagnetPreviewCard(
    magnetUrl: String,
    onOpenMagnet: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.wave9_preview_magnet_title), style = MaterialTheme.typography.titleMedium)
        Text(
            LinkPreviewClassifier.magnetDisplayName(magnetUrl),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
        TextButton(onClick = { onOpenMagnet(magnetUrl) }) {
            Text(stringResource(R.string.wave9_preview_open_magnet))
        }
    }
}

private fun openMagnetExternally(context: Context, magnetUrl: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(magnetUrl)))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.wave9_no_torrent_app, Toast.LENGTH_SHORT).show()
    }
}

/**
 * Reusable Preview button with long-press bypass of ad blocking / userscripts (2.6.19).
 * Short tap previews normally; long-press previews with `bypassBlockers = true`.
 */
@Composable
fun PreviewLinkButton(
    onPreview: (LinkPreviewRequest) -> Unit,
    url: String,
    modifier: Modifier = Modifier,
    label: String = stringResource(R.string.wave9_grabber_preview),
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        tonalElevation = 1.dp,
        modifier = modifier.combinedClickable(
            onClick = { onPreview(LinkPreviewRequest(url = url, bypassBlockers = false)) },
            onLongClick = { onPreview(LinkPreviewRequest(url = url, bypassBlockers = true)) },
        ),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

/**
 * Preview prompt for link click / popup / new-tab confirmation dialogs (2.6.21). Also offers
 * long-press on "Preview" or a dedicated button to preview without ad blocking / userscripts.
 */
@Composable
fun LinkPreviewPromptDialog(
    url: String,
    onDismiss: () -> Unit,
    onOpenPreview: (LinkPreviewRequest) -> Unit,
    onOpenInBrowser: (String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.wave9_preview_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(url, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                Text(
                    stringResource(R.string.wave9_preview_long_press_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Row {
                PreviewLinkButton(
                    url = url,
                    onPreview = { req -> onDismiss(); onOpenPreview(req) },
                )
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.wave9_cancel)) }
                TextButton(onClick = {
                    onDismiss()
                    onOpenInBrowser(url)
                }) { Text(stringResource(R.string.wave9_grabber_open)) }
            }
        },
    )
}

/**
 * Extra long-press rows to drop inside `ContextMenuSheet`'s column (Preview for links with
 * long-press bypass, Open image in Google Lens, Search by image across 7 engines).
 */
@Composable
fun LinkPreviewContextMenuExtras(
    target: com.hyperdm.browser.context.ContextMenuTarget,
    onPreviewLink: (LinkPreviewRequest) -> Unit,
    onOpenUrl: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val link = target.linkUri?.takeIf { it.isNotBlank() }
    val image = if (target.kind == com.hyperdm.browser.context.ContextMenuTargetKind.IMAGE) {
        target.mediaUri?.takeIf { it.isNotBlank() } ?: link
    } else null
    var imageSearchExpanded by remember(target) { mutableStateOf(false) }

    if (link != null && target.kind == com.hyperdm.browser.context.ContextMenuTargetKind.LINK) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
                .combinedClickable(
                    onClick = {
                        onDismiss()
                        onPreviewLink(LinkPreviewRequest(url = link))
                    },
                    onLongClick = {
                        onDismiss()
                        onPreviewLink(LinkPreviewRequest(url = link, bypassBlockers = true))
                    },
                )
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Text(stringResource(R.string.wave9_grabber_preview), modifier = Modifier.weight(1f))
            Text(
                stringResource(R.string.wave9_preview_long_press_short),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (image != null && ReverseImageSearch.isValidImageUrl(image)) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .clickable {
                        onDismiss()
                        onOpenUrl(ReverseImageSearch.googleLensUrl(image) ?: return@clickable)
                    }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) { Text(stringResource(R.string.wave9_open_in_google_lens)) }
            Row(
                modifier = Modifier.fillMaxWidth()
                    .clickable { imageSearchExpanded = !imageSearchExpanded }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) { Text(stringResource(R.string.wave9_search_by_image)) }
            if (imageSearchExpanded) {
                ReverseImageSearch.engines.forEach { engine ->
                    Text(
                        text = engine.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.fillMaxWidth()
                            .clickable {
                                val searchUrl = ReverseImageSearch.searchUrl(engine.id, image) ?: return@clickable
                                onDismiss()
                                onOpenUrl(searchUrl)
                            }
                            .padding(start = 36.dp, end = 20.dp, top = 10.dp, bottom = 10.dp),
                    )
                }
            }
        }
    }
}
