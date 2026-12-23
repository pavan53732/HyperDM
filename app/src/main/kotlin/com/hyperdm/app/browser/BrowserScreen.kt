package com.hyperdm.app.browser

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tab
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.downloads.DownloadSheetContent
import com.hyperdm.app.downloads.MediaPreview
import com.hyperdm.app.downloads.VideoReadyBanner
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.tabs.TabEvent
import com.hyperdm.browser.tabs.TabLoadState
import org.mozilla.geckoview.GeckoView

/**
 * The browsing surface: the adaptive toolbar and its chrome above the active GeckoView.
 *
 * Fullscreen is a user toggle in the toolbar overflow. While active it hides this screen's
 * chrome and the system bars, leaving the web
 * content plus a floating exit button. There is intentionally no scroll-to-hide: GeckoView's
 * scroll position is not exposed to this screen without changing [BrowserViewModel], so the
 * toggle is the only trigger. Back exits fullscreen first, and the system bars are restored
 * on exit and on dispose.
 *
 * [onFullscreenChange] reports the state to the host so it can hide its own chrome (the app's
 * bottom navigation lives in MainActivity's Scaffold). The default keeps existing call sites
 * unchanged.
 */
@Composable
fun BrowserScreen(
    viewModel: BrowserViewModel,
    onOpenTabs: () -> Unit,
    onFullscreenChange: (Boolean) -> Unit = {},
    onOpenDownloads: () -> Unit = {},
    onOpenBookmarks: () -> Unit = {},
    onOpenHistory: () -> Unit = {},
    onOpenScheduler: () -> Unit = {},
    onOpenClipboardLinks: () -> Unit = {},
    onOpenPageResources: () -> Unit = {},
    onOpenQr: () -> Unit = {},
    onOpenClearData: () -> Unit = {},
    onOpenPlayer: (String) -> Unit = {},
    onTranslatePage: (String) -> Unit = {},
) {
    val tabs by viewModel.tabs.collectAsStateWithLifecycle()
    val selected by viewModel.selectedTab.collectAsStateWithLifecycle()
    val engine by viewModel.selectedEngine.collectAsStateWithLifecycle()
    val page by viewModel.selectedPage.collectAsStateWithLifecycle()
    val sheetState by viewModel.sheetState.collectAsStateWithLifecycle()
    val videoReady by viewModel.videoReady.collectAsStateWithLifecycle()
    val revealed by viewModel.revealed.collectAsStateWithLifecycle()
    val sheetOpen by viewModel.sheetOpen.collectAsStateWithLifecycle()
    val pendingPrivateDownload by viewModel.pendingPrivateDownload.collectAsStateWithLifecycle()
    val batchSelected by viewModel.batchSelected.collectAsStateWithLifecycle()
    val contextTarget by viewModel.contextMenuTarget.collectAsStateWithLifecycle()
    val contextPreview by viewModel.contextPreview.collectAsStateWithLifecycle()
    val pendingHandoff by viewModel.pendingHandoff.collectAsStateWithLifecycle()
    val pendingExternalLaunch by viewModel.pendingExternalLaunch.collectAsStateWithLifecycle()
    val popupApproval by viewModel.popupApproval.collectAsStateWithLifecycle()
    val adNotice by viewModel.adNotice.collectAsStateWithLifecycle()
    val permissionPrompt by viewModel.permissionPrompt.collectAsStateWithLifecycle()
    val protection by viewModel.protectionState.collectAsStateWithLifecycle()
    val protectionOpen by viewModel.protectionPanelOpen.collectAsStateWithLifecycle()
    val aiRankingStatus by viewModel.aiRankingStatus.collectAsStateWithLifecycle()
    // The sheet renders one preview at a time, so it follows the group whose quality the user
    // last selected; the main group is the initial choice.
    var previewGroupId by remember { mutableStateOf<String?>(null) }
    val previewGroup = sheetState.videos.firstOrNull { it.id == previewGroupId }
        ?: sheetState.videos.firstOrNull()
    val previewQuality = previewGroup?.let { group ->
        group.qualities.firstOrNull { it.id == sheetState.selectedQualities[group.id] }
            ?: group.qualities.firstOrNull()
    }
    val previewSource = if (previewGroup != null && previewQuality != null) {
        viewModel.previewSourceFor(previewGroup.id, previewQuality.id)
    } else {
        null
    }
    val previewFactory = previewSource?.let { viewModel.previewDataSourceFactory(it) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(protection?.relaxation?.expiresAtEpochMs) {
        while (protection?.relaxation != null) {
            nowMs = System.currentTimeMillis()
            kotlinx.coroutines.delay(1_000)
        }
        // The controller restores the previous level only when asked after expiry.
        if (protection?.relaxation?.expiresAtEpochMs?.let { it in 1..nowMs } == true) {
            viewModel.refreshProtection()
        }
    }
    val protectionModel = protection?.let { panelModel(it, nowMs) }

    var address by remember { mutableStateOf("") }
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    fun submitAddress() {
        val input = address.ifBlank { selected?.url ?: "" }
        if (input.isNotBlank()) viewModel.openUrl(normalize(input))
        address = ""
    }

    /** Shares the current page through the system chooser; the raw URL is never logged. */
    fun sharePage() {
        val url = selected?.url?.takeIf { it.isNotBlank() } ?: return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
            selected?.title?.takeIf { it.isNotBlank() }?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
        }
        context.startActivity(
            Intent.createChooser(send, context.getString(R.string.browser_share_page_chooser)),
        )
    }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val view = LocalView.current
    val activityWindow = remember(context) { context.findActivity()?.window }
    val currentOnFullscreenChange by rememberUpdatedState(onFullscreenChange)

    // Let the host hide its own chrome (the bottom navigation) while fullscreen is active.
    LaunchedEffect(fullscreen) { currentOnFullscreenChange(fullscreen) }
    DisposableEffect(Unit) {
        onDispose { currentOnFullscreenChange(false) }
    }

    // Immersive system bars: hidden while fullscreen, restored on exit and on dispose.
    DisposableEffect(fullscreen, activityWindow, view) {
        val window = activityWindow
        if (window != null && fullscreen) {
            WindowCompat.getInsetsController(window, view).apply {
                systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (window != null) {
                WindowCompat.getInsetsController(window, view)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // Back navigates page history only when the toolbar's back button is enabled. Registered
    // before fullscreen and protection so those layers keep priority (last enabled wins).
    BackHandler(enabled = page?.canGoBack == true) { viewModel.goBack() }
    // Back leaves fullscreen before it navigates, restoring the toolbar and bottom navigation.
    BackHandler(enabled = fullscreen) { fullscreen = false }
    // Registered after the fullscreen handler: the last enabled handler wins, and the
    // protection panel is the topmost layer, so Back closes it before leaving fullscreen
    // or letting the page navigate underneath it.
    BackHandler(enabled = protectionOpen) { viewModel.closeProtectionPanel() }

    LaunchedEffect(Unit) {
        // Links delivered by ACTION_VIEW (also while running) open once, in a new tab.
        PendingOpenUrl.url.collect { url ->
            if (url != null) {
                viewModel.openUrl(url)
                PendingOpenUrl.set(null)
            }
        }
    }
    LaunchedEffect(Unit) {
        // A validated link batch from the clipboard feature opens as background tabs.
        PendingUrlBurst.urls.collect { urls ->
            if (urls.isNotEmpty()) {
                viewModel.openBurstFromUi(urls)
                PendingUrlBurst.set(emptyList())
            }
        }
    }
    LaunchedEffect(Unit) {
        if (com.hyperdm.app.BuildConfig.DEBUG) {
            // Give restoration a moment so a restarted app does not gain an extra fixture tab.
            kotlinx.coroutines.delay(500)
            val fixtureUrl = com.hyperdm.app.FixtureServer.start(context)
            val fixturePort = fixtureUrl?.let { url ->
                runCatching { android.net.Uri.parse(url).port }.getOrNull()
            }
            val restored = viewModel.tabs.value
            // The fixture server binds a fresh random port each process start, so a persisted
            // loopback tab always points at a dead port after a restart. Drop those tabs instead
            // of opening the app on a failed page with a red warning triangle.
            val stale = restored.filter { tab ->
                val uri = runCatching { android.net.Uri.parse(tab.url) }.getOrNull()
                val loopback = uri?.host == "127.0.0.1" || uri?.host == "localhost"
                loopback && (fixturePort == null || uri.port != fixturePort)
            }
            stale.forEach { tab -> viewModel.closeTab(tab.tabId) }
            val hasUsableTab = restored.any { tab -> tab !in stale && tab.url.isNotBlank() }
            if (!hasUsableTab) {
                fixtureUrl?.let { viewModel.openUrl(it) }
            }
        }
    }
    LaunchedEffect(selected?.tabId) {
        // Never carry a half-typed address into a different tab.
        address = ""
    }
    LaunchedEffect(Unit) {
        viewModel.tabEvents.collect { event ->
            when (event) {
                is TabEvent.LimitReached -> snackbarHostState.showSnackbar(
                    context.getString(R.string.browser_tab_limit_reached, event.limit),
                )
                is TabEvent.TabCrashed ->
                    snackbarHostState.showSnackbar(context.getString(R.string.browser_renderer_crashed))
            }
        }
    }

    Scaffold(
        // The host no longer adds system-bar padding. The toolbar paints under the
        // status bar and pads only its own content into the safe area.
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            // Kept as a stable slot so hiding it never re-creates the sibling web content
            // (and with it the keyed GeckoView attachment to the current session).
            ChromeSlot(visible = !fullscreen) {
                BrowserToolbar(
                    address = address,
                    currentUrl = selected?.url ?: "",
                    onAddressChange = { address = it },
                    onSubmit = {
                        submitAddress()
                        focusManager.clearFocus()
                    },
                    tabCount = tabs.size,
                    onBack = { viewModel.goBack() },
                    onForward = { viewModel.goForward() },
                    onReload = { viewModel.reload() },
                    backEnabled = page?.canGoBack == true,
                    forwardEnabled = page?.canGoForward == true,
                    reloadEnabled = !page?.url.isNullOrBlank(),
                    onDownload = { viewModel.openSheet() },
                    downloadCount = sheetState.confirmedVideoCount,
                    onOpenTabs = onOpenTabs,
                    onNewTab = { viewModel.newTab(privateTab = false) },
                    onNewIncognitoTab = { viewModel.newTab(privateTab = true) },
                    onOpenDownloads = onOpenDownloads,
                    onOpenBookmarks = onOpenBookmarks,
                    onOpenHistory = onOpenHistory,
                    onOpenScheduler = onOpenScheduler,
                    onOpenClipboardLinks = onOpenClipboardLinks,
                    onOpenPageResources = {
                        val pageUrl = selected?.url ?: ""
                        val host = pageUrl.takeIf { it.isNotBlank() }
                            ?.let { com.hyperdm.core.network.UrlRedaction.hostLabel(it) }
                        val rows = buildList {
                            host?.let {
                                add(
                                    com.hyperdm.app.features.pageresources.PageResourceRow(
                                        label = "Page", value = it,
                                        kind = com.hyperdm.app.features.pageresources.PageResourceRow.Kind.INFO,
                                    ),
                                )
                            }
                            add(
                                com.hyperdm.app.features.pageresources.PageResourceRow(
                                    label = "Security",
                                    value = if (pageUrl.startsWith("https://", ignoreCase = true)) {
                                        "HTTPS"
                                    } else {
                                        "Not secure"
                                    },
                                    kind = com.hyperdm.app.features.pageresources.PageResourceRow.Kind.INFO,
                                ),
                            )
                            protection?.recentBlocks?.take(20)?.forEach { event ->
                                add(
                                    com.hyperdm.app.features.pageresources.PageResourceRow(
                                        label = event.reason.name,
                                        value = event.destinationHost,
                                        kind = com.hyperdm.app.features.pageresources.PageResourceRow.Kind.BLOCKED,
                                    ),
                                )
                            }
                        }
                        PendingPageResources.set(rows)
                        onOpenPageResources()
                    },
                    onOpenQr = onOpenQr,
                    onOpenClearData = onOpenClearData,
                    onOpenPlayer = onOpenPlayer,
                    onTranslatePage = onTranslatePage,
                    onCloneTab = { viewModel.cloneSelectedTab() },
                    onSharePage = { sharePage() },
                    onProtection = { viewModel.openProtectionPanel() },
                    onToggleFullscreen = {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        fullscreen = true
                    },
                )
                protectionModel?.let { model ->
                    ProtectionRelaxedBar(model = model, onUndo = { viewModel.undoRelaxation() })
                }
                selected?.takeIf { it.state == TabLoadState.LOADING }?.let { loading ->
                    val percent = loading.progress
                    val loadingDescription =
                        stringResource(R.string.browser_loading_page, percent)
                    LinearProgressIndicator(
                        progress = { percent / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { stateDescription = loadingDescription },
                    )
                }
                ProtectionBannerColumn(
                    banners = bannersFor(
                        popupApproval = popupApproval,
                        adNotice = adNotice,
                        handoffHost = pendingHandoff?.destinationHost,
                        externalHost = pendingExternalLaunch?.destinationHost,
                    ),
                    onPrimary = { banner ->
                        when (banner.kind) {
                            Kind.POPUP_APPROVAL -> viewModel.approvePopup()
                            Kind.AD_NOTICE -> viewModel.proceedAdNotice()
                            Kind.HANDOFF -> viewModel.approveHandoff()
                            Kind.EXTERNAL_LAUNCH -> viewModel.confirmExternalLaunch()
                        }
                    },
                    onDismiss = { banner ->
                        when (banner.kind) {
                            Kind.POPUP_APPROVAL -> viewModel.dismissPopup()
                            Kind.AD_NOTICE -> viewModel.dismissAdNotice()
                            Kind.HANDOFF -> viewModel.dismissHandoff()
                            Kind.EXTERNAL_LAUNCH -> viewModel.dismissExternalLaunch()
                        }
                    },
                )
                PermissionPromptBanner(
                    prompt = permissionPrompt,
                    onAllow = { id -> viewModel.allowPermission(id) },
                    onDeny = { id -> viewModel.denyPermission(id) },
                )
                if (videoReady) {
                    VideoReadyBanner(
                        onOpenSheet = {
                            viewModel.openSheet()
                            viewModel.dismissVideoReady()
                        },
                        onDismiss = { viewModel.dismissVideoReady() },
                    )
                }
                selected?.takeIf { it.state == TabLoadState.FAILED }?.let { failed ->
                    Surface(color = MaterialTheme.colorScheme.errorContainer) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = failed.lastError ?: stringResource(R.string.browser_tab_failed),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { viewModel.retryTab(failed.tabId) }) {
                                Text(stringResource(R.string.browser_retry))
                            }
                        }
                    }
                }
            }
            Box(Modifier.fillMaxSize()) {
                val current = engine
                if (current == null && tabs.isEmpty()) {
                    StartPage(
                        onOpenUrl = { viewModel.openUrl(it) },
                        onOpenDownloads = onOpenDownloads,
                    )
                } else if (current == null) {
                    Text(
                        text = stringResource(R.string.browser_preparing_tab),
                        modifier = Modifier.align(Alignment.Center),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    // A different engine must get a fresh GeckoView, never a re-set session.
                    key(current.session) {
                        AndroidView(
                            factory = { ctx ->
                                GeckoView(ctx).also { current.session.attachTo(it) }
                            },
                            modifier = Modifier.fillMaxSize(),
                            onRelease = { current.session.detachFrom(it) },
                        )
                    }
                }
                if (protectionOpen && protectionModel != null) {
                    ProtectionPanel(
                        model = protectionModel,
                        onUndo = { viewModel.undoRelaxation() },
                        onRelax = { viewModel.relaxProtection() },
                        onClose = { viewModel.closeProtectionPanel() },
                        pendingPopupOrigin = popupApproval?.destination,
                        onAllowPopup = { viewModel.rememberPopup() },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
                aiRankingStatus?.let { status ->
                    // Overlaid, not inserted above the page: showing or clearing it never
                    // resizes the web content. The end padding keeps it clear of the
                    // fullscreen exit button.
                    AiRankingStatusLine(
                        status = status,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(start = 12.dp, end = 64.dp, top = 8.dp),
                    )
                }
                if (fullscreen) {
                    FullscreenExitButton(
                        onClick = { fullscreen = false },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(12.dp),
                    )
                }
            }
        }
    }

    if (sheetOpen) {
        DownloadSheetContent(
            state = sheetState,
            saveForLaterSupported = true,
            revealed = revealed,
            onDismiss = {
                previewGroupId = null
                viewModel.closeSheet()
            },
            onSelectQuality = { videoId, qualityId ->
                previewGroupId = videoId
                viewModel.selectQuality(videoId, qualityId)
            },
            onDownloadNow = { videoId -> viewModel.downloadNow(videoId) },
            onSaveForLater = { videoId -> viewModel.saveForLater(videoId) },
            onReveal = { videoId, qualityId -> viewModel.revealUrl(videoId, qualityId) },
            onCopy = { videoId, qualityId -> viewModel.copyUrl(videoId, qualityId) },
            onHideReveal = { viewModel.clearReveal() },
            previewSource = previewSource,
            previewDataSourceFactory = previewFactory,
            batchSelectedIds = batchSelected,
            onToggleBatch = { viewModel.toggleBatchLink(it) },
            onConfirmBatch = { viewModel.confirmBatchLinks() },
            onClearBatch = { viewModel.clearBatchLinks() },
        )
    }

    // A durable download from a private tab needs an explicit confirmation; nothing is
    // enqueued until the user accepts.
    pendingPrivateDownload?.let {
        AlertDialog(
            onDismissRequest = { viewModel.cancelPrivateDownload() },
            title = { Text(stringResource(R.string.private_download_title)) },
            text = { Text(stringResource(R.string.private_download_message)) },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmPrivateDownload() }) {
                    Text(stringResource(R.string.downloads_download))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelPrivateDownload() }) {
                    Text(stringResource(R.string.downloads_cancel))
                }
            },
        )
    }

    // The long-press menu is modal: tap-outside and Back dismiss it through the tab that
    // reported the target, and every row dismisses it by dispatching its action.
    contextTarget?.let { target ->
        ContextMenuSheet(
            target = target,
            requireDownloadConfirmation = selected?.privacyMode == PrivacyMode.PRIVATE,
            onDismiss = { viewModel.dismissContextMenu() },
            onAction = { action -> viewModel.performContextMenuAction(action) },
        )
    }

    // Preview reuses the native media preview; it exists only while this state is set.
    contextPreview?.let { source ->
        Dialog(onDismissRequest = { viewModel.closeContextPreview() }) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp,
            ) {
                MediaPreview(
                    source = source,
                    dataSourceFactory = viewModel.previewDataSourceFactory(source),
                    onClose = { viewModel.closeContextPreview() },
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                )
            }
        }
    }
}

/**
 * One compact 1DM toolbar: navigation icons, the address pill (TLS status, URL field and
 * reload), the tab-count chip, the media download entry and the overflow. There is no second
 * URL row - submitting happens from the pill. Every icon button is a 48 dp target.
 */
@Composable
private fun BrowserToolbar(
    address: String,
    currentUrl: String,
    onAddressChange: (String) -> Unit,
    onSubmit: () -> Unit,
    tabCount: Int,
    downloadCount: Int,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReload: () -> Unit,
    backEnabled: Boolean,
    forwardEnabled: Boolean,
    reloadEnabled: Boolean,
    onDownload: () -> Unit,
    onOpenTabs: () -> Unit,
    onNewTab: () -> Unit,
    onNewIncognitoTab: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenScheduler: () -> Unit,
    onOpenClipboardLinks: () -> Unit,
    onOpenPageResources: () -> Unit,
    onOpenQr: () -> Unit,
    onOpenClearData: () -> Unit,
    onOpenPlayer: (String) -> Unit,
    onTranslatePage: (String) -> Unit,
    onCloneTab: () -> Unit,
    onSharePage: () -> Unit,
    onProtection: () -> Unit,
    onToggleFullscreen: () -> Unit,
) {
    Surface(
        modifier = Modifier.semantics { testTag = "browser_toolbar" },
        color = HyperDMSemanticColors.toolbar,
        contentColor = HyperDMSemanticColors.onToolbar,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Below this width the chip would squeeze the address field to a few characters,
            // so its action moves into the overflow instead of disappearing.
            val showTabChip = maxWidth >= TAB_CHIP_MIN_WIDTH
            Row(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToolbarIconButton(
                    onClick = onBack,
                    enabled = backEnabled,
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.browser_back),
                )
                ToolbarIconButton(
                    onClick = onForward,
                    enabled = forwardEnabled,
                    icon = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = stringResource(R.string.browser_forward),
                )
                AddressPill(
                    address = address,
                    currentUrl = currentUrl,
                    onAddressChange = onAddressChange,
                    onSubmit = onSubmit,
                    onReload = onReload,
                    reloadEnabled = reloadEnabled,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                )
                if (showTabChip) TabCountChip(count = tabCount, onClick = onOpenTabs)
                ToolbarIconButton(
                    onClick = onDownload,
                    icon = Icons.Filled.Download,
                    contentDescription = stringResource(
                        R.string.browser_download_media,
                        downloadCount,
                    ),
                )
                BrowserOverflowMenu(
                    reloadEnabled = reloadEnabled,
                    shareEnabled = currentUrl.isNotBlank(),
                    tabCount = tabCount,
                    showTabsItem = !showTabChip,
                    currentUrl = currentUrl,
                    onNewTab = onNewTab,
                    onNewIncognitoTab = onNewIncognitoTab,
                    onOpenDownloads = onOpenDownloads,
                    onOpenBookmarks = onOpenBookmarks,
                    onOpenHistory = onOpenHistory,
                    onOpenScheduler = onOpenScheduler,
                    onOpenClipboardLinks = onOpenClipboardLinks,
                    onOpenPageResources = onOpenPageResources,
                    onOpenQr = onOpenQr,
                    onOpenClearData = onOpenClearData,
                    onOpenPlayer = onOpenPlayer,
                    onTranslatePage = onTranslatePage,
                    onCloneTab = onCloneTab,
                    onReload = onReload,
                    onSharePage = onSharePage,
                    onProtection = onProtection,
                    onOpenTabs = onOpenTabs,
                    onToggleFullscreen = onToggleFullscreen,
                )
            }
        }
    }
}

/** 48 dp icon action with white content on the brand toolbar. */
@Composable
private fun ToolbarIconButton(
    onClick: () -> Unit,
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp),
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = HyperDMSemanticColors.onToolbar,
            disabledContentColor = HyperDMSemanticColors.onToolbar.copy(alpha = 0.38f),
        ),
    ) {
        Icon(icon, contentDescription = contentDescription)
    }
}

/** The open-tab count as a compact chip on the toolbar. */
@Composable
private fun TabCountChip(count: Int, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(percent = 50),
        color = HyperDMSemanticColors.onToolbar.copy(alpha = 0.18f),
        contentColor = HyperDMSemanticColors.onToolbar,
        modifier = Modifier
            .padding(end = 4.dp)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Row(
            Modifier.heightIn(min = 32.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.Tab,
                contentDescription = stringResource(R.string.browser_tabs_count, count),
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = stringResource(R.string.browser_tab_count_label, count),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

/**
 * The 1DM address pill: TLS status, the editable URL field and reload, inside one rounded
 * surface. While editing, the field holds only what the user typed; the current URL
 * reappears when the field loses focus instead of being edited in place.
 */
@Composable
private fun AddressPill(
    address: String,
    currentUrl: String,
    onAddressChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onReload: () -> Unit,
    reloadEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val addressLabel = stringResource(R.string.browser_address_label)
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(percent = 50),
        color = HyperDMSemanticColors.addressField,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            Modifier.heightIn(min = 44.dp).padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SslStatusIcon(url = currentUrl)
            Spacer(Modifier.width(8.dp))
            BasicTextField(
                value = address.ifEmpty { if (focused) "" else currentUrl },
                onValueChange = onAddressChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .weight(1f)
                    // An empty BasicTextField measures to zero width inside a wrap-content
                    // Row, which leaves the pill with no visible, tappable field on a fresh
                    // launch. The old OutlinedTextField carried an intrinsic minimum; this
                    // one does not, so the floor is set here.
                    .defaultMinSize(minWidth = 120.dp)
                    .onFocusChanged { focused = it.isFocused }
                    .semantics { contentDescription = addressLabel },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onSubmit() }),
                decorationBox = { innerTextField ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        val shown = address.ifEmpty { if (focused) "" else currentUrl }
                        if (shown.isEmpty()) {
                            Text(
                                text = stringResource(R.string.browser_address_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        innerTextField()
                    }
                },
            )
            IconButton(
                onClick = onReload,
                enabled = reloadEnabled,
                modifier = Modifier.size(40.dp),
                colors = IconButtonDefaults.iconButtonColors(
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    disabledContentColor =
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                ),
            ) {
                Icon(
                    Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.browser_reload),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** TLS status of the shown document: lock for HTTPS, warning otherwise. */
@Composable
private fun SslStatusIcon(url: String) {
    val secure = url.startsWith("https://")
    val hasPage = url.isNotBlank()
    Icon(
        imageVector = when {
            secure -> Icons.Filled.Lock
            hasPage -> Icons.Filled.Warning
            else -> Icons.Filled.Info
        },
        contentDescription = when {
            secure -> "Secure connection"
            hasPage -> "Not secure"
            else -> "No page loaded"
        },
        tint = when {
            secure -> HyperDMSemanticColors.tlsValid
            hasPage -> HyperDMSemanticColors.tlsNone
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = Modifier.size(18.dp),
    )
}

/**
 * The overflow: one long, single-column list of text items (never a grid), holding the
 * secondary page actions while Download and the tab chip stay on the toolbar.
 */
@Composable
private fun BrowserOverflowMenu(
    reloadEnabled: Boolean,
    shareEnabled: Boolean,
    tabCount: Int,
    showTabsItem: Boolean,
    currentUrl: String,
    onNewTab: () -> Unit,
    onNewIncognitoTab: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenScheduler: () -> Unit,
    onOpenClipboardLinks: () -> Unit,
    onOpenPageResources: () -> Unit,
    onOpenQr: () -> Unit,
    onOpenClearData: () -> Unit,
    onOpenPlayer: (String) -> Unit,
    onTranslatePage: (String) -> Unit,
    onCloneTab: () -> Unit,
    onReload: () -> Unit,
    onSharePage: () -> Unit,
    onProtection: () -> Unit,
    onOpenTabs: () -> Unit,
    onToggleFullscreen: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        ToolbarIconButton(
            onClick = { expanded = true },
            icon = Icons.Filled.MoreVert,
            contentDescription = stringResource(R.string.browser_more_options),
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            OverflowItem(stringResource(R.string.browser_new_tab)) {
                expanded = false
                onNewTab()
            }
            OverflowItem(stringResource(R.string.browser_new_incognito_tab)) {
                expanded = false
                onNewIncognitoTab()
            }
            OverflowItem(stringResource(R.string.browser_open_downloads)) {
                expanded = false
                onOpenDownloads()
            }
            OverflowItem(stringResource(R.string.browser_bookmarks)) {
                expanded = false
                onOpenBookmarks()
            }
            OverflowItem(stringResource(R.string.browser_history)) {
                expanded = false
                onOpenHistory()
            }
            OverflowItem(stringResource(R.string.browser_scheduler)) {
                expanded = false
                onOpenScheduler()
            }
            OverflowItem(stringResource(R.string.browser_clipboard_links)) {
                expanded = false
                onOpenClipboardLinks()
            }
            OverflowItem(stringResource(R.string.browser_page_resources)) {
                expanded = false
                onOpenPageResources()
            }
            OverflowItem(stringResource(R.string.browser_scan_qr)) {
                expanded = false
                onOpenQr()
            }
            OverflowItem(stringResource(R.string.browser_clone_tab)) {
                expanded = false
                onCloneTab()
            }
            OverflowItem("Clear browsing data") {
                expanded = false
                onOpenClearData()
            }
            OverflowItem("Translate page", enabled = currentUrl.isNotBlank()) {
                expanded = false
                onTranslatePage(currentUrl)
            }
            OverflowItem("Video overlay", enabled = currentUrl.isNotBlank()) {
                expanded = false
                onOpenPlayer(currentUrl)
            }
            OverflowItem(stringResource(R.string.browser_reload), enabled = reloadEnabled) {
                expanded = false
                onReload()
            }
            OverflowItem(stringResource(R.string.browser_share_page), enabled = shareEnabled) {
                expanded = false
                onSharePage()
            }
            OverflowItem(stringResource(R.string.browser_site_protection)) {
                expanded = false
                onProtection()
            }
            if (showTabsItem) {
                OverflowItem(stringResource(R.string.browser_tabs_count, tabCount)) {
                    expanded = false
                    onOpenTabs()
                }
            }
            OverflowItem(stringResource(R.string.browser_fullscreen)) {
                expanded = false
                onToggleFullscreen()
            }
        }
    }
}

@Composable
private fun OverflowItem(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, style = MaterialTheme.typography.bodyMedium) },
        onClick = onClick,
        enabled = enabled,
    )
}

/**
 * Holds the browser chrome in the layout tree even while fullscreen hides it. The slot at
 * the call site stays stable, so the sibling web-content Box - and the keyed GeckoView
 * attached to the current session - is never disposed and re-created by a fullscreen toggle.
 */
@Composable
private fun ChromeSlot(visible: Boolean, content: @Composable () -> Unit) {
    if (visible) content()
}

/**
 * The only control left on screen in fullscreen. A 48 dp target with an explicit content
 * description; Back on the keyboard or gesture also leaves fullscreen.
 */
@Composable
private fun FullscreenExitButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.size(48.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
        tonalElevation = 3.dp,
        shadowElevation = 3.dp,
    ) {
        IconButton(onClick = onClick, modifier = Modifier.fillMaxSize()) {
            Icon(
                Icons.Filled.FullscreenExit,
                contentDescription = stringResource(R.string.browser_exit_fullscreen),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/**
 * A quiet one-line report of the last optional AI ranking attempt.
 *
 * The view model already reduces it to a short, redacted message, but anything URL-shaped is
 * refused here as well so a future producer cannot leak an address into the browser chrome.
 * The line is plain text: it has nothing to activate, so it never takes focus, and it is
 * capped to one line with ellipsis so long messages cannot break a 360 dp layout.
 */
@Composable
private fun AiRankingStatusLine(status: String, modifier: Modifier = Modifier) {
    if (status.contains("://")) return
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f),
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 1.dp,
    ) {
        Text(
            text = status,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

/**
 * Unwraps the activity from a Compose [Context]; the window is needed for the system-bar
 * controller. Returns null outside an activity (for example in a preview).
 */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Below this toolbar width the tab-count chip moves into the overflow: five 48 dp actions plus
 * the chip would leave the address pill only a few characters on a 360 dp phone.
 */
private val TAB_CHIP_MIN_WIDTH = 420.dp

private fun normalize(input: String): String = when {
    input.startsWith("http://") || input.startsWith("https://") -> input
    input.contains(' ') -> "https://www.google.com/search?q=${input.replace(' ', '+')}"
    input.contains('.') -> "https://$input"
    else -> "https://www.google.com/search?q=$input"
}
