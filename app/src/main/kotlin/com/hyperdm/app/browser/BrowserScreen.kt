package com.hyperdm.app.browser

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tab
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hyperdm.app.features.mediaplayer.PlayerPip
import com.hyperdm.app.features.vault.AutofillCompatHelper
import com.hyperdm.app.features.vault.AutofillPromptSheet
import com.hyperdm.app.features.vault.AutofillSurface
import dagger.hilt.android.EntryPointAccessors
import com.hyperdm.app.di.TranslateBarEntryPoint
import com.hyperdm.app.features.translate.TranslateBarHost
import com.hyperdm.app.features.translate.TranslateBarPhase
import com.hyperdm.app.features.translate.TranslateViewModel
import com.hyperdm.app.R
import com.hyperdm.app.downloads.DownloadSheetContent
import com.hyperdm.app.downloads.MediaPreview
import com.hyperdm.app.downloads.VideoReadyBanner
import com.hyperdm.app.features.downloadeditor.DownloadEditorOrigin
import com.hyperdm.app.ui.ScreenPrivacyController
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.browser.chrome.BrowserMenuState
import com.hyperdm.browser.chrome.EdgeGestureContext
import com.hyperdm.browser.chrome.EdgeGestureEffect
import com.hyperdm.browser.chrome.EdgeGestureInput
import com.hyperdm.browser.chrome.EdgeGestureRouting
import com.hyperdm.browser.chrome.MenuStripController
import com.hyperdm.browser.chrome.MenuStripState
import com.hyperdm.browser.chrome.TabSwipeDirection
import com.hyperdm.browser.chrome.ToolbarLayout
import com.hyperdm.browser.chrome.ToolbarSlot
import com.hyperdm.browser.chrome.UrlStackEntry
import com.hyperdm.browser.chrome.UrlStack
import com.hyperdm.browser.chrome.resolveDesktopMode
import com.hyperdm.browser.chrome.tabSwipeDirection
import com.hyperdm.browser.chrome.toolbarLayout
import com.hyperdm.browser.search.UrlDisplayFormatter
import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.tabs.ClosedTab
import com.hyperdm.browser.tabs.TabEvent
import com.hyperdm.browser.tabs.TabLoadState
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withTimeoutOrNull
import org.mozilla.geckoview.GeckoView

/**
 * The browsing surface: the adaptive toolbar and its chrome around the active GeckoView.
 *
 * The address bar can sit at the top or bottom (with one-hand alignment and reversed bottom-bar
 * ordering). Swiping the address pill switches tabs, tapping the shown URL enters edit mode
 * without selecting the URL text, and long-pressing Back opens the tab's URL stack history.
 *
 * Fullscreen is a user toggle in the toolbar overflow. While active it hides this screen's
 * chrome and the system bars, leaving the web content plus a menu strip that hides on scroll and
 * is revealed by scrolling up, pulling down from the top edge, or swiping in from the right edge.
 * Back exits fullscreen first, and the system bars are restored on exit and on dispose.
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
    onOpenLinkGrabber: () -> Unit = {},
    onOpenSavedPages: () -> Unit = {},
    onOpenQr: () -> Unit = {},
    onOpenClearData: () -> Unit = {},
    onOpenPlayer: (String) -> Unit = {},
    onTranslatePage: (String) -> Unit = {},
    onOpenReader: (String) -> Unit = {},
    onOpenPrivacy: () -> Unit = {},
    onManageFilters: () -> Unit = {},
    onOpenVault: () -> Unit = {},
    onOpenSiteControls: () -> Unit = {},
    onOpenUserscripts: () -> Unit = {},
    onOpenBrowserSettings: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenAbout: () -> Unit = {},
    onOpenLinkEditor: (
        url: String,
        origin: DownloadEditorOrigin,
        tabId: String?,
        documentId: String?,
    ) -> Unit = { _, _, _, _ -> },
    onAutofillPromptVisibilityChanged: (Boolean) -> Unit = {},
) {
    val tabs by viewModel.tabs.collectAsStateWithLifecycle()
    val selected by viewModel.selectedTab.collectAsStateWithLifecycle()
    val engine by viewModel.selectedEngine.collectAsStateWithLifecycle()
    val page by viewModel.selectedPage.collectAsStateWithLifecycle()
    val sheetState by viewModel.sheetState.collectAsStateWithLifecycle()
    val captureSettings by viewModel.captureSettings.collectAsStateWithLifecycle()
    val blockAdsEnabled by viewModel.blockAdsEnabled.collectAsStateWithLifecycle()
    val activeFilterSourceCount by viewModel.activeFilterSourceCount.collectAsStateWithLifecycle()
    val captureSearch by viewModel.captureSearch.collectAsStateWithLifecycle()
    val videoReady by viewModel.videoReady.collectAsStateWithLifecycle()
    val revealed by viewModel.revealed.collectAsStateWithLifecycle()
    val sheetOpen by viewModel.sheetOpen.collectAsStateWithLifecycle()
    val pendingPrivateDownload by viewModel.pendingPrivateDownload.collectAsStateWithLifecycle()
    val autofillPromptState by viewModel.autofillPromptState.collectAsStateWithLifecycle()
    // W13-10 P1: the host shields the window with FLAG_SECURE while the save/update prompt sheet
    // (which shows the captured username and page origin) is on screen.
    val autofillPromptVisible = ScreenPrivacyController.isPromptVisible(autofillPromptState)
    val currentOnAutofillPromptVisibilityChanged by rememberUpdatedState(onAutofillPromptVisibilityChanged)
    LaunchedEffect(autofillPromptVisible) {
        currentOnAutofillPromptVisibilityChanged(autofillPromptVisible)
    }
    DisposableEffect(Unit) {
        onDispose { currentOnAutofillPromptVisibilityChanged(false) }
    }
    LaunchedEffect(Unit) {
        viewModel.editorRequests.collect { request ->
            onOpenLinkEditor(request.url, request.origin, request.tabId, request.documentId)
        }
    }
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
    val translateEntryPoint = EntryPointAccessors.fromApplication(
        LocalContext.current.applicationContext,
        TranslateBarEntryPoint::class.java,
    )
    val translateViewModel: TranslateViewModel = viewModel(
        factory = TranslateViewModel.factory(
            engine = translateEntryPoint.translateEnginePort(),
            preferences = translateEntryPoint.siteTranslationPreferences(),
        ),
    )
    LaunchedEffect(selected?.tabId, selected?.url, selected?.state) {
        val tab = selected ?: return@LaunchedEffect
        if (tab.url.isBlank()) return@LaunchedEffect
        if (tab.state == TabLoadState.LOADED) {
            translateViewModel.onPageLoaded(tab.tabId, tab.url, pageLanguage = null)
        } else {
            translateViewModel.bindTab(tab.tabId, tab.url, pageLanguage = null)
        }
    }
    val knownOpenTabIds = remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(tabs) {
        val open = tabs.map { it.tabId }.toSet()
        knownOpenTabIds.value.filterNot { it in open }.forEach(translateViewModel::onTabClosed)
        knownOpenTabIds.value = open
    }
    val aiRankingStatus by viewModel.aiRankingStatus.collectAsStateWithLifecycle()
    val addressSuggestions by viewModel.addressSuggestions.collectAsStateWithLifecycle()
    val searchPreferences by viewModel.searchPreferences.collectAsStateWithLifecycle()
    val searchProfile by viewModel.activeSearchProfile.collectAsStateWithLifecycle()
    val shellPreferences by viewModel.shellPreferences.collectAsStateWithLifecycle()
    val recentlyClosed by viewModel.recentlyClosed.collectAsStateWithLifecycle()
    val cloudflareFix by viewModel.cloudflareFix.collectAsStateWithLifecycle()
    val cloudflareDetected = com.hyperdm.browser.chrome.CloudflareHelper.isCloudflareChallenge(
        com.hyperdm.browser.chrome.CloudflarePageInput(
            selected?.title.orEmpty(),
            selected?.url.orEmpty(),
        ),
    )
    val activeSearchSettings = searchPreferences.forProfile(searchProfile)
    val layout = remember(shellPreferences.addressBarPosition, shellPreferences.oneHandMode) {
        toolbarLayout(shellPreferences.addressBarPosition, shellPreferences.oneHandMode)
    }
    val urlStackFlow = remember(engine) { engine?.session?.urlStack ?: flowOf(UrlStack()) }
    val urlStack by urlStackFlow.collectAsStateWithLifecycle(UrlStack())
    val scrollYFlow = remember(engine) { engine?.session?.scrollY ?: flowOf(0) }
    val scrollY by scrollYFlow.collectAsStateWithLifecycle(0)
    // Real page/video fullscreen reported by GeckoView's ContentDelegate.onFullScreen; it feeds
    // EdgeGestureContext.pageOwnsFullscreen so edge gestures stay suppressed while the page owns
    // the screen (2.2.5 / 2.2.18).
    val pageFullscreenFlow = remember(engine) { engine?.session?.pageFullscreen ?: flowOf(false) }
    val pageOwnsFullscreen by pageFullscreenFlow.collectAsStateWithLifecycle(false)
    val desktopSite = remember(selected?.url, selected?.desktopMode, shellPreferences) {
        val url = selected?.url.orEmpty()
        url.isNotBlank() && resolveDesktopMode(url, shellPreferences, selected?.desktopMode)
    }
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
    var menuStripState by remember { mutableStateOf(MenuStripState()) }
    // The overflow menu's expanded state is hoisted so the right-edge gesture opens that same menu.
    val browserMenuExpanded = remember { mutableStateOf(false) }
    val tabsDrawerOpen = remember { mutableStateOf(false) }
    val findResults by viewModel.findResults.collectAsStateWithLifecycle()
    var findOpen by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var pageSourceHtml by remember { mutableStateOf<String?>(null) }
    var showAddToHomescreenDialog by remember { mutableStateOf(false) }
    var showLoginExternalDialog by remember { mutableStateOf(false) }
    var showExitConfirmDialog by remember { mutableStateOf(false) }
    var showImportCookiesDialog by remember { mutableStateOf(false) }
    var showQrConfirmDialog by remember { mutableStateOf(false) }
    var showUserscriptsDisclaimer by remember { mutableStateOf(false) }
    var showAddBookmarkDialog by remember { mutableStateOf(false) }
    var showBookmarkAllTabsDialog by remember { mutableStateOf(false) }
    var showCustomDnsDialog by remember { mutableStateOf(false) }
    val uiPrefs = remember(context) {
        context.getSharedPreferences("hyperdm_browser_ui", android.content.Context.MODE_PRIVATE)
    }
    var dontShowExitConfirm by remember {
        mutableStateOf(uiPrefs.getBoolean("dont_show_exit_confirm", false))
    }
    var userscriptsAccepted by remember {
        mutableStateOf(uiPrefs.getBoolean("userscripts_disclaimer_accepted", false))
    }
    var disconnectDnsOnExit by remember {
        mutableStateOf(uiPrefs.getBoolean("disconnect_dns_on_exit", false))
    }
    var showCloneDialog by remember { mutableStateOf(false) }
    var showRecentlyClosedDialog by remember { mutableStateOf(false) }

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
    var addressFocused by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    var connectionDetailsOpen by remember { mutableStateOf(false) }
    if (connectionDetailsOpen) {
        ConnectionSecurityDialog(
            page = page,
            blockCount = protectionModel?.blockedCount ?: 0,
            onDismiss = { connectionDetailsOpen = false },
            onSiteSettings = { connectionDetailsOpen = false; onOpenPrivacy() },
            onManageFilters = { connectionDetailsOpen = false; onManageFilters() },
        )
    }

    fun submitAddress() {
        val input = address.ifBlank { selected?.url ?: "" }
        if (input.isNotBlank()) viewModel.submitAddress(input)
        address = ""
        addressFocused = false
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
            // Bind the fixture server first: the staleness check below compares a persisted
            // loopback tab against the port this process actually bound, so the port must exist
            // before any restored tab is judged.
            val fixtureUrl = com.hyperdm.app.FixtureServer.start(context)
            val fixturePort = fixtureUrl?.let { url ->
                runCatching { android.net.Uri.parse(url).port }.getOrNull()
            }
            // Wait for restoration to publish rather than sleeping a fixed moment. `tabs` is the
            // very StateFlow `restoreSaved()` fills, so an otherwise unsignalled restore becomes
            // observable here without widening TabManager's public surface. Bounded, because a
            // profile with no saved tabs would never satisfy the predicate.
            val restored = withTimeoutOrNull(2_000L) {
                viewModel.tabs.first { it.isNotEmpty() }
            }.orEmpty()
            // A persisted loopback tab records the port that was bound when it was saved. Drop the
            // ones this process cannot serve instead of opening the app on a failed page with a
            // red warning triangle.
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
    LaunchedEffect(fullscreen) {
        menuStripState = MenuStripState(visible = true, lastScrollY = scrollY)
    }
    LaunchedEffect(scrollY, fullscreen, shellPreferences.hideMenuStripOnScroll) {
        if (fullscreen) {
            menuStripState = MenuStripController.onScroll(
                state = menuStripState,
                scrollY = scrollY,
                hideOnScroll = shellPreferences.hideMenuStripOnScroll,
            )
        }
    }
    LaunchedEffect(Unit) {
        viewModel.tabEvents.collect { event ->
            when (event) {
                is TabEvent.LimitReached -> snackbarHostState.showSnackbar(
                    context.getString(R.string.browser_tab_limit_reached, event.limit),
                )
                is TabEvent.TabCrashed ->
                    snackbarHostState.showSnackbar(context.getString(R.string.browser_renderer_crashed))
                is TabEvent.TabClosed -> {
                    if (event.closed.isNotEmpty()) {
                        val message = context.resources.getQuantityString(
                            R.plurals.tabs_closed_snackbar,
                            event.closed.size,
                            event.closed.size,
                        )
                        val result = snackbarHostState.showSnackbar(
                            message = message,
                            actionLabel = context.getString(R.string.tabs_undo),
                            duration = SnackbarDuration.Short,
                        )
                        if (result == SnackbarResult.ActionPerformed) viewModel.undoCloseTabs()
                    }
                }
            }
        }
    }

    val toolbarContent: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth()) {
            if (layout.isBottom && addressFocused) {
                AddressSuggestionsPanel(
                    suggestions = addressSuggestions,
                    engineId = activeSearchSettings.engineId,
                    onSuggestionClick = { suggestion ->
                        address = ""
                        addressFocused = false
                        focusManager.clearFocus()
                        viewModel.applySuggestion(suggestion)
                    },
                    onEngineSelected = { engineId -> viewModel.selectSearchEngine(engineId) },
                )
            }
            BrowserToolbar(
                layout = layout,
                address = address,
                currentUrl = selected?.url ?: "",
                focused = addressFocused,
                onAddressChange = {
                    address = it
                    viewModel.onAddressQueryChanged(it)
                },
                onFocusChanged = { focused ->
                    if (focused != addressFocused) {
                        addressFocused = focused
                        if (focused) {
                            viewModel.onAddressQueryChanged(address)
                            viewModel.refreshLocalSuggestions()
                        } else {
                            address = ""
                            viewModel.clearAddressSuggestions()
                        }
                    }
                },
                onSubmit = {
                    submitAddress()
                    focusManager.clearFocus()
                },
                onSwipeTab = { direction -> viewModel.swipeTab(direction) },
                tabCount = tabs.size,
                onBack = { viewModel.goBack() },
                onForward = { viewModel.goForward() },
                onHome = { viewModel.goHome() },
                onReload = { viewModel.reload() },
                onSecurityDetails = { connectionDetailsOpen = true },
                backEnabled = page?.canGoBack == true,
                forwardEnabled = page?.canGoForward == true,
                reloadEnabled = !page?.url.isNullOrBlank(),
                history = urlStack.entries,
                historyCurrentUrl = urlStack.current?.url ?: (selected?.url ?: ""),
                onGoToHistory = { url -> viewModel.goToHistoryUrl(url) },
                onDownload = { viewModel.openSheet() },
                downloadCount = sheetState.videos.sumOf { it.qualities.size } +
                    sheetState.possibleLinks.size,
                selectedMuted = selected?.muted == true,
                cloudflareDetected = cloudflareDetected,
                cloudflareFix = cloudflareFix,
                onFixCloudflare = {
                    viewModel.fixCloudflare(selected?.title.orEmpty(), selected?.url.orEmpty())
                },
                desktopSite = desktopSite,
                hasTabLinks = tabs.any { it.url.isNotBlank() },
                hasRecentlyClosed = recentlyClosed.isNotEmpty(),
                onOpenTabs = { tabsDrawerOpen.value = true },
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
                onOpenLinkGrabber = onOpenLinkGrabber,
                onOpenSavedPages = onOpenSavedPages,
                onOpenQr = onOpenQr,
                onOpenClearData = onOpenClearData,
                onOpenPlayer = onOpenPlayer,
                onTranslatePage = {
                    if (translateViewModel.ui.value.phase == TranslateBarPhase.TRANSLATED) {
                        translateViewModel.showOriginal()
                    } else {
                        translateViewModel.translate()
                    }
                },
                onOpenReader = { selected?.tabId?.takeIf { it.isNotBlank() }?.let(onOpenReader) },
                onCloneTab = { showCloneDialog = true },
                onSharePage = { sharePage() },
                onProtection = { viewModel.openProtectionPanel() },
                onToggleMute = { viewModel.toggleSelectedTabMuted() },
                onToggleDesktopSite = { viewModel.toggleSiteDesktopMode() },
                onCopyAllTabLinks = { viewModel.copyAllTabLinks() },
                onOpenRecentlyClosed = { showRecentlyClosedDialog = true },
                onToggleFullscreen = {
                    focusManager.clearFocus()
                    keyboard?.hide()
                    fullscreen = true
                },
                currentTitle = selected?.title.orEmpty(),
                capturedLinks = sheetState.videos.flatMap { g -> g.qualities.map { it.url } },
                captureAudioVideo = captureSettings.captureEnabled &&
                    !viewModel.isSiteCapturePaused(selected?.url.orEmpty()),
                onToggleCaptureAudioVideo = {
                    val enabled = viewModel.toggleCaptureAudioVideo()
                    android.widget.Toast.makeText(
                        context,
                        if (enabled) R.string.browser_capture_enabled_toast else R.string.browser_capture_paused_toast,
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                },
                blockAdsEnabled = blockAdsEnabled,
                activeFilterSourceCount = activeFilterSourceCount,
                adblockerDisabledOnSite = viewModel.isAdblockerDisabledOnSite(selected?.url.orEmpty()) ||
                    protection?.relaxed == true,
                onToggleBlockAds = { viewModel.toggleBlockAds() },
                onToggleDisableAdblockerOnSite = { viewModel.toggleDisableAdblockerOnSite() },
                onHideElement = { viewModel.startHideElementPicker() },
                expandedState = browserMenuExpanded,
            )
            if (!layout.isBottom && addressFocused) {
                AddressSuggestionsPanel(
                    suggestions = addressSuggestions,
                    engineId = activeSearchSettings.engineId,
                    onSuggestionClick = { suggestion ->
                        address = ""
                        addressFocused = false
                        focusManager.clearFocus()
                        viewModel.applySuggestion(suggestion)
                    },
                    onEngineSelected = { engineId -> viewModel.selectSearchEngine(engineId) },
                )
            }
        }
    }

    Scaffold(
        // The host no longer adds system-bar padding. The toolbar paints under the
        // status bar and pads only its own content into the safe area.
        contentWindowInsets = WindowInsets(0),
        snackbarHost = {
            SnackbarHost(
                snackbarHostState,
                modifier = Modifier.padding(
                    bottom = if (layout.isBottom && !fullscreen) 64.dp else 0.dp,
                ),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (!layout.isBottom) {
                // Kept as a stable slot so hiding it never re-creates the sibling web content
                // (and with it the keyed GeckoView attachment to the current session).
                ChromeSlot(visible = !fullscreen) { toolbarContent() }
            }
            ChromeSlot(visible = !fullscreen) {
                Column(Modifier.fillMaxWidth()) {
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
                    TranslateBarHost(
                        viewModel = translateViewModel,
                        onOpenExternalUrl = { url -> viewModel.openUrl(url) },
                    )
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
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                val current = engine
                val showStartPage = selected == null || selected?.url.isNullOrBlank()
                if (showStartPage) {
                    StartPage(
                        onOpenUrl = { viewModel.openUrl(it) },
                        onOpenDownloads = onOpenDownloads,
                        searchEngineId = activeSearchSettings.engineId,
                        suggestions = addressSuggestions,
                        onQueryChanged = { query -> viewModel.onAddressQueryChanged(query) },
                        onSearchFocused = {
                            viewModel.refreshLocalSuggestions()
                        },
                        onSubmitInput = { input -> viewModel.submitAddress(input) },
                        onSuggestionSelected = { suggestion ->
                            viewModel.applySuggestion(suggestion)
                        },
                        onEngineSelected = { engineId -> viewModel.selectSearchEngine(engineId) },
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
                                GeckoView(ctx).also { view ->
                                    current.session.attachTo(view)
                                    // W13-09: let third-party autofill providers surface
                                    // suggestions through the browser's virtual structure.
                                    view.importantForAutofill =
                                        AutofillCompatHelper.importantForAutofillFor(
                                            AutofillSurface.BROWSER_CONTENT,
                                        )
                                    view.setAutofillEnabled(true)
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                            onRelease = { current.session.detachFrom(it) },
                        )
                    }
                }
                if (findOpen) {
                    FindInPageBar(
                        query = findQuery,
                        state = findResults,
                        onQueryChange = { q ->
                            findQuery = q
                            viewModel.findInPage(q)
                        },
                        onPrevious = { viewModel.findPrevious() },
                        onNext = { viewModel.findNext() },
                        onClose = {
                            findOpen = false
                            findQuery = ""
                            viewModel.clearFind()
                        },
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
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
                val edgeDensity = LocalDensity.current.density
                val edgeScreenWidth =
                    LocalConfiguration.current.screenWidthDp.toFloat() * edgeDensity
                val edgeScreenHeight =
                    LocalConfiguration.current.screenHeightDp.toFloat() * edgeDensity
                val edgeContext = EdgeGestureContext(
                    fullscreenActive = fullscreen,
                    gesturesEnabled = true,
                    overlayOpen = protectionOpen,
                    pageOwnsFullscreen = pageOwnsFullscreen,
                    menuStripVisible = menuStripState.visible,
                )
                fun handleEdgeGesture(startX: Float, startY: Float, dx: Float, dy: Float) {
                    val effect = EdgeGestureRouting.route(
                        EdgeGestureInput(startX, startY, dx, dy, edgeScreenWidth, edgeScreenHeight),
                        edgeContext,
                        edgeDensity,
                        BrowserMenuState(open = browserMenuExpanded.value),
                    )
                    when (effect) {
                        EdgeGestureEffect.RevealMenuStrip ->
                            menuStripState = MenuStripController.reveal(menuStripState)
                        EdgeGestureEffect.OpenTabs -> tabsDrawerOpen.value = true
                        is EdgeGestureEffect.OpenBrowserMenu -> {
                            focusManager.clearFocus()
                            browserMenuExpanded.value = effect.menu.open
                        }
                        EdgeGestureEffect.None -> Unit
                    }
                }
                // Fullscreen: pull down at the top edge to reveal the hidden menu strip.
                if (fullscreen) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(28.dp)
                            .pointerInput(edgeContext) {
                                var total = 0f
                                var startX = 0f
                                var startY = 0f
                                detectVerticalDragGestures(
                                    onDragStart = { pos ->
                                        total = 0f
                                        startX = pos.x
                                        startY = pos.y
                                    },
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        total += dragAmount
                                    },
                                    onDragEnd = { handleEdgeGesture(startX, startY, 0f, total) },
                                    onDragCancel = { total = 0f },
                                )
                            },
                    )
                }
                // Swipe in from the left edge to open the tab list (fullscreen and windowed).
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxHeight()
                        .width(20.dp)
                        .pointerInput(edgeContext) {
                            var total = 0f
                            var startX = 0f
                            var startY = 0f
                            detectHorizontalDragGestures(
                                onDragStart = { pos ->
                                    total = 0f
                                    startX = pos.x
                                    startY = pos.y
                                },
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    total += dragAmount
                                },
                                onDragEnd = { handleEdgeGesture(startX, startY, total, 0f) },
                                onDragCancel = { total = 0f },
                            )
                        },
                )
                // Swipe in from the right edge: reveal the menu strip in fullscreen; outside
                // fullscreen this opens the browser overflow menu (2.2.5).
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .width(20.dp)
                        .pointerInput(edgeContext) {
                            var total = 0f
                            var startX = 0f
                            var startY = 0f
                            detectHorizontalDragGestures(
                                onDragStart = { pos ->
                                    total = 0f
                                    startX = pos.x
                                    startY = pos.y
                                },
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    total += dragAmount
                                },
                                onDragEnd = {
                                    handleEdgeGesture(
                                        edgeScreenWidth - 20f * edgeDensity + startX,
                                        startY,
                                        total,
                                        0f,
                                    )
                                },
                                onDragCancel = { total = 0f },
                            )
                        },
                )
                if (fullscreen) {
                    if (menuStripState.visible) {
                        FullscreenMenuStrip(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .windowInsetsPadding(
                                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top),
                                ),
                            tabCount = tabs.size,
                            backEnabled = page?.canGoBack == true,
                            forwardEnabled = page?.canGoForward == true,
                            reloadEnabled = !page?.url.isNullOrBlank(),
                            onBack = { viewModel.goBack() },
                            onForward = { viewModel.goForward() },
                            onHome = { viewModel.goHome() },
                            onReload = { viewModel.reload() },
                            onOpenTabs = { tabsDrawerOpen.value = true },
                            onExit = { fullscreen = false },
                        )
                    } else {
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
            if (layout.isBottom) {
                ChromeSlot(visible = !fullscreen) { toolbarContent() }
            }
        }
    }

    if (showCloneDialog) {
        CloneTabDialog(
            onDismiss = { showCloneDialog = false },
            onClone = { desktop ->
                showCloneDialog = false
                viewModel.cloneSelectedTab(desktopMode = desktop)
            },
        )
    }

    if (showRecentlyClosedDialog) {
        RecentlyClosedTabsDialog(
            closed = recentlyClosed,
            onDismiss = { showRecentlyClosedDialog = false },
            onOpen = { tabId ->
                viewModel.restoreClosedTab(tabId)
                showRecentlyClosedDialog = false
            },
            onClear = {
                viewModel.clearRecentlyClosed()
                showRecentlyClosedDialog = false
            },
        )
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
            onOpenInEditor = { videoId, qualityId ->
                val group = sheetState.videos.firstOrNull { it.id == videoId }
                    ?: return@DownloadSheetContent
                val url = group.qualities.firstOrNull { it.id == qualityId }?.url
                    ?: return@DownloadSheetContent
                onOpenLinkEditor(url, DownloadEditorOrigin.CAPTURED, group.tabId, group.documentId)
            },
            onReveal = { videoId, qualityId -> viewModel.revealUrl(videoId, qualityId) },
            onCopy = { videoId, qualityId -> viewModel.copyUrl(videoId, qualityId) },
            onHideReveal = { viewModel.clearReveal() },
            previewSource = previewSource,
            previewDataSourceFactory = previewFactory,
            showPageTitle = captureSettings.showPageTitle,
            captureControls = {
                CaptureFilterControls(captureSettings, captureSearch, viewModel::searchCaptures, viewModel::setCaptureSettings)
            },
            captureEnabled = captureSettings.captureEnabled &&
                !viewModel.isSiteCapturePaused(selected?.url.orEmpty()),
            onEnableCapture = {
                val url = selected?.url.orEmpty()
                if (!captureSettings.captureEnabled) {
                    viewModel.toggleCaptureAudioVideo()
                } else if (viewModel.isSiteCapturePaused(url)) {
                    viewModel.toggleSiteCapturePaused()
                }
                android.widget.Toast.makeText(
                    context,
                    R.string.browser_capture_enabled_toast,
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            },
            batchSelectedIds = batchSelected,
            onToggleBatch = { viewModel.toggleBatchLink(it) },
            onConfirmBatch = { viewModel.confirmBatchLinks() },
            onClearBatch = { viewModel.clearBatchLinks() },
            onResetSelection = { viewModel.resetSheetSelection() },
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
    // Wave 13 save/update password prompt (W13-08): rendered over the page for a credential
    // captured from a submitted login form. The plaintext password never reaches this
    // composable tree; the sheet only receives the masked state.
    AutofillPromptSheet(
        state = autofillPromptState,
        onConfirm = viewModel::confirmAutofillPrompt,
        onDismiss = viewModel::dismissAutofillPrompt,
        onToggleNeverPrompt = viewModel::setAutofillNeverPromptSelected,
        onNeverPromptForSite = viewModel::neverPromptAutofillForSite,
    )

    val drawerScope = androidx.compose.runtime.rememberCoroutineScope()
    val drawerClipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    BrowserOverflowPanel(
        visible = browserMenuExpanded.value,
        onDismiss = { browserMenuExpanded.value = false },
        backEnabled = page?.canGoBack == true,
        forwardEnabled = page?.canGoForward == true,
        reloadEnabled = !page?.url.isNullOrBlank(),
        shareEnabled = !selected?.url.isNullOrBlank(),
        currentUrl = selected?.url.orEmpty(),
        currentTitle = selected?.title.orEmpty(),
        selectedMuted = selected?.muted == true,
        cloudflareDetected = com.hyperdm.browser.chrome.CloudflareHelper.isCloudflareChallenge(
            com.hyperdm.browser.chrome.CloudflarePageInput(
                title = page?.title.orEmpty(),
                url = page?.url.orEmpty(),
            ),
        ),
        cloudflareFix = cloudflareFix,
        desktopSite = desktopSite,
        hasTabLinks = tabs.any { it.url.isNotBlank() },
        hasRecentlyClosed = recentlyClosed.isNotEmpty(),
        captureAudioVideo = captureSettings.captureEnabled &&
            !viewModel.isSiteCapturePaused(selected?.url.orEmpty()),
        blockAdsEnabled = blockAdsEnabled,
        activeFilterSourceCount = activeFilterSourceCount,
        adblockerDisabledOnSite = viewModel.isAdblockerDisabledOnSite(selected?.url.orEmpty()) ||
            protection?.relaxed == true,
        darkMode = viewModel.isCurrentSiteDarkMode(selected?.url.orEmpty()),
        javascriptEnabled = viewModel.isCurrentSiteJavascriptEnabled(selected?.url.orEmpty()),
        onBack = { viewModel.goBack() },
        onForward = { viewModel.goForward() },
        onReload = { viewModel.reload() },
        onOpenTabsDrawer = { tabsDrawerOpen.value = true },
        onNewTab = { viewModel.newTab(privateTab = false) },
        onNewIncognitoTab = { viewModel.newTab(privateTab = true) },
        onOpenDownloads = onOpenDownloads,
        onOpenVault = onOpenVault,
        onOpenPrivacy = { showCustomDnsDialog = true },
        onToggleBlockAds = { viewModel.toggleBlockAds() },
        onToggleDisableAdblockerOnSite = { viewModel.toggleDisableAdblockerOnSite() },
        onHideElement = { viewModel.startHideElementPicker() },
        onToggleCaptureAudioVideo = {
            val enabled = viewModel.toggleCaptureAudioVideo()
            android.widget.Toast.makeText(
                context,
                if (enabled) R.string.browser_capture_enabled_toast else R.string.browser_capture_paused_toast,
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        },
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
                        value = if (pageUrl.startsWith("https://", ignoreCase = true)) "HTTPS" else "Not secure",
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
        onTranslatePage = {
            if (translateViewModel.ui.value.phase == TranslateBarPhase.TRANSLATED) {
                translateViewModel.showOriginal()
            } else {
                translateViewModel.translate()
            }
        },
        onOpenQr = { showQrConfirmDialog = true },
        onCloneTab = { showCloneDialog = true },
        onOpenLinkGrabber = {
            com.hyperdm.app.features.linkgrabber.PendingLinkGrabberLaunch.set(
                com.hyperdm.app.features.linkgrabber.GrabberLaunchRequest.fromTabs(
                    listOf(
                        Triple(
                            selected?.url.orEmpty(),
                            selected?.title.orEmpty(),
                            sheetState.videos.flatMap { g -> g.qualities.map { it.url } },
                        ),
                    ),
                ),
            )
            onOpenLinkGrabber()
        },
        onOpenHistory = onOpenHistory,
        onOpenClipboardLinks = onOpenClipboardLinks,
        onOpenClearData = onOpenClearData,
        onOpenPlayer = onOpenPlayer,
        onViewPageSource = {
            val url = selected?.url.orEmpty()
            drawerScope.launch {
                val html = com.hyperdm.app.features.savedpages.PageArchiveFetcher.fetchHtml(url)
                if (html == null) {
                    android.widget.Toast.makeText(
                        context,
                        R.string.wave8_sp_save_failed,
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    pageSourceHtml = html
                }
            }
        },
        onViewPageSourceWith = {
            val url = selected?.url.orEmpty()
            drawerScope.launch {
                val html = com.hyperdm.app.features.savedpages.PageArchiveFetcher.fetchHtml(url)
                if (html == null || !BrowserPageTools.openSourceWith(context, html)) {
                    android.widget.Toast.makeText(
                        context,
                        R.string.wave8_sp_save_failed,
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        },
        onPrintPage = {
            val url = selected?.url.orEmpty()
            val title = selected?.title.orEmpty()
            drawerScope.launch {
                val html = com.hyperdm.app.features.savedpages.PageArchiveFetcher.fetchHtml(url)
                if (html == null || !BrowserPageTools.printPage(context, title, url, html)) {
                    android.widget.Toast.makeText(
                        context,
                        R.string.wave8_sp_save_failed,
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        },
        onSavePage = {
            val url = selected?.url.orEmpty()
            val title = selected?.title.orEmpty()
            drawerScope.launch {
                val html = com.hyperdm.app.features.savedpages.PageArchiveFetcher.fetchHtml(url)
                if (html == null) {
                    android.widget.Toast.makeText(
                        context,
                        R.string.wave8_sp_save_failed,
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    com.hyperdm.app.features.savedpages.PendingSavedPage.set(
                        com.hyperdm.app.features.savedpages.PendingSavedPageRequest(
                            title = title,
                            url = url,
                            html = html,
                            asPdf = false,
                        ),
                    )
                    onOpenSavedPages()
                }
            }
        },
        onSavePagePdf = {
            val url = selected?.url.orEmpty()
            val title = selected?.title.orEmpty()
            drawerScope.launch {
                val html = com.hyperdm.app.features.savedpages.PageArchiveFetcher.fetchHtml(url)
                if (html == null) {
                    android.widget.Toast.makeText(
                        context,
                        R.string.wave8_sp_save_failed,
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    com.hyperdm.app.features.savedpages.PendingSavedPage.set(
                        com.hyperdm.app.features.savedpages.PendingSavedPageRequest(
                            title = title,
                            url = url,
                            html = html,
                            asPdf = true,
                        ),
                    )
                    onOpenSavedPages()
                }
            }
        },
        onOpenSavedPages = onOpenSavedPages,
        onFindInPage = { findOpen = true },
        onCopyLink = {
            val url = selected?.url.orEmpty()
            if (url.isNotBlank()) {
                drawerClipboard.setText(androidx.compose.ui.text.AnnotatedString(url))
                android.widget.Toast.makeText(
                    context,
                    R.string.browser_copy_link_toast,
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        },
        onCopyAllTabLinks = { viewModel.copyAllTabLinks() },
        onOpenBookmarks = onOpenBookmarks,
        onSharePage = { sharePage() },
        onToggleDarkMode = { viewModel.toggleSiteDarkMode() },
        onToggleDesktopSite = { viewModel.toggleSiteDesktopMode() },
        onToggleJavascript = { viewModel.toggleSiteJavascript() },
        onAddToShortcuts = {
            com.hyperdm.app.features.homepage.BrowserShortcutActions.addToShortcutsWithFeedback(
                context,
                selected?.title.orEmpty(),
                selected?.url.orEmpty(),
            )
        },
        onOpenReader = { selected?.tabId?.takeIf { it.isNotBlank() }?.let(onOpenReader) },
        onManageFilters = onManageFilters,
        onOpenSiteControls = onOpenSiteControls,
        onOpenUserscripts = {
            if (userscriptsAccepted) {
                onOpenUserscripts()
            } else {
                showUserscriptsDisclaimer = true
            }
        },
        onOpenBrowserSettings = onOpenBrowserSettings,
        onOpenSettings = onOpenSettings,
        onOpenAbout = onOpenAbout,
        onProtection = { viewModel.openProtectionPanel() },
        onToggleMute = { viewModel.toggleSelectedTabMuted() },
        onFixCloudflare = {
            viewModel.fixCloudflare(selected?.title.orEmpty(), selected?.url.orEmpty())
        },
        onOpenRecentlyClosed = { showRecentlyClosedDialog = true },
        onOpenScheduler = onOpenScheduler,
        onToggleFullscreen = {
            focusManager.clearFocus()
            keyboard?.hide()
            fullscreen = true
        },
        onRememberAndExit = { onOpenDownloads() },
        onExitBrowser = {
            if (dontShowExitConfirm) {
                viewModel.closeAllTabs()
                onOpenDownloads()
            } else {
                showExitConfirmDialog = true
            }
        },
        onOpenInApp = {
            val url = selected?.url.orEmpty()
            if (url.isNotBlank()) BrowserPageTools.openInApp(context, url)
        },
        onLoginExternalBrowser = { showLoginExternalDialog = true },
        onAddToHomescreen = { showAddToHomescreenDialog = true },
        onShareToBrowser = {
            val url = selected?.url.orEmpty()
            if (url.isNotBlank()) BrowserPageTools.shareLinkToBrowser(context, url)
        },
        forceContextMenu = viewModel.isCurrentSiteForceContextMenu(selected?.url.orEmpty()),
        onImportCookies = { showImportCookiesDialog = true },
        onForceVideoFullscreen = { viewModel.forceVideoFullscreen() },
        onToggleForceContextMenu = { viewModel.toggleSiteForceContextMenu() },
        onAddBookmark = { showAddBookmarkDialog = true },
        onBookmarkAllTabs = { showBookmarkAllTabsDialog = true },
        onReadAloud = { selected?.tabId?.takeIf { it.isNotBlank() }?.let(onOpenReader) },
        onEnterPip = {
            val activity = context as? Activity
            val entered = activity != null && PlayerPip.enter(activity, 16, 9)
            if (!entered) {
                val url = selected?.url.orEmpty()
                if (url.isNotBlank()) onOpenPlayer(url)
            }
        },
        onBackgroundPlay = {
            val url = selected?.url.orEmpty()
            if (url.isNotBlank()) onOpenPlayer(url)
        },
    )

    BrowserTabsDrawer(
        visible = tabsDrawerOpen.value,
        tabs = tabs,
        selectedTabId = selected?.tabId,
        backEnabled = page?.canGoBack == true,
        forwardEnabled = page?.canGoForward == true,
        onDismiss = { tabsDrawerOpen.value = false },
        onSelectTab = { viewModel.selectTab(it) },
        onCloseTab = { viewModel.closeTab(it) },
        onCloseAllTabs = { viewModel.closeAllTabs() },
        onBack = { viewModel.goBack() },
        onHome = { viewModel.goHome() },
        onForward = { viewModel.goForward() },
        onNewTab = { viewModel.newTab(privateTab = false) },
        onOpenFullTabSwitcher = onOpenTabs,
    )

    pageSourceHtml?.let { html ->
        PageSourceDialog(
            title = selected?.title.orEmpty(),
            html = html,
            onDismiss = { pageSourceHtml = null },
        )
    }
    if (showAddToHomescreenDialog) {
        AddToHomescreenDialog(
            defaultTitle = selected?.title.orEmpty(),
            url = selected?.url.orEmpty(),
            onDismiss = { showAddToHomescreenDialog = false },
        )
    }
    if (showLoginExternalDialog) {
        LoginExternalBrowserDialog(
            url = selected?.url.orEmpty(),
            onDismiss = { showLoginExternalDialog = false },
        )
    }
    if (showExitConfirmDialog) {
        ExitBrowserConfirmDialog(
            onDismiss = { showExitConfirmDialog = false },
            onConfirmExit = { dontShow ->
                if (dontShow) {
                    dontShowExitConfirm = true
                    uiPrefs.edit().putBoolean("dont_show_exit_confirm", true).apply()
                }
                showExitConfirmDialog = false
                viewModel.closeAllTabs()
                onOpenDownloads()
            },
        )
    }
    if (showImportCookiesDialog) {
        ImportCookiesDialog(
            onDismiss = { showImportCookiesDialog = false },
            onImport = { payload ->
                val count = viewModel.importCookiesForCurrentSite(payload)
                if (count > 0) {
                    android.widget.Toast.makeText(
                        context,
                        R.string.browser_cookies_imported,
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            },
        )
    }
    if (showQrConfirmDialog) {
        QrScanConfirmDialog(
            onDismiss = { showQrConfirmDialog = false },
            onConfirm = {
                showQrConfirmDialog = false
                onOpenQr()
            },
        )
    }
    if (showUserscriptsDisclaimer) {
        UserscriptsDisclaimerDialog(
            onDismiss = { showUserscriptsDisclaimer = false },
            onAgree = {
                userscriptsAccepted = true
                uiPrefs.edit().putBoolean("userscripts_disclaimer_accepted", true).apply()
                showUserscriptsDisclaimer = false
                onOpenUserscripts()
            },
        )
    }
    if (showAddBookmarkDialog) {
        AddBookmarkDialog(
            defaultTitle = selected?.title.orEmpty(),
            url = selected?.url.orEmpty(),
            onDismiss = { showAddBookmarkDialog = false },
            onSave = { folder ->
                viewModel.addBookmarkForCurrentTab(folder)
                showAddBookmarkDialog = false
                android.widget.Toast.makeText(
                    context,
                    R.string.browser_bookmark_saved,
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            },
        )
    }
    if (showBookmarkAllTabsDialog) {
        BookmarkAllTabsDialog(
            tabCount = tabs.count { it.url.isNotBlank() },
            onDismiss = { showBookmarkAllTabsDialog = false },
            onAdd = { folder ->
                val saved = viewModel.bookmarkAllTabs(folder)
                showBookmarkAllTabsDialog = false
                if (saved > 0) {
                    android.widget.Toast.makeText(
                        context,
                        context.getString(R.string.browser_bookmarks_saved_count, saved),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            },
        )
    }
    if (showCustomDnsDialog) {
        CustomDnsDialog(
            initialEnabled = viewModel.isCustomDnsEnabled(),
            initialDisconnectOnExit = disconnectDnsOnExit,
            onDismiss = { showCustomDnsDialog = false },
            onSave = { enabled, ipv4, ipv6, disconnect ->
                disconnectDnsOnExit = disconnect
                uiPrefs.edit().putBoolean("disconnect_dns_on_exit", disconnect).apply()
                viewModel.saveCustomDns(enabled, ipv4, ipv6)
                showCustomDnsDialog = false
                android.widget.Toast.makeText(
                    context,
                    R.string.dns_applies_on_restart,
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            },
        )
    }
}

/**
 * One compact 1DM toolbar: navigation icons, the address pill (TLS status, URL field and
 * reload), the tab-count chip, the media download entry and the overflow. Slot order and
 * alignment follow [layout] (top/bottom bar and one-hand mode). Every icon button is a 48 dp
 * target.
 */
@Composable
private fun BrowserToolbar(
    layout: ToolbarLayout,
    address: String,
    currentUrl: String,
    focused: Boolean,
    onAddressChange: (String) -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    onSubmit: () -> Unit,
    onSwipeTab: (TabSwipeDirection) -> Unit,
    tabCount: Int,
    downloadCount: Int,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onHome: () -> Unit,
    onReload: () -> Unit,
    onSecurityDetails: () -> Unit,
    backEnabled: Boolean,
    forwardEnabled: Boolean,
    reloadEnabled: Boolean,
    history: List<UrlStackEntry>,
    historyCurrentUrl: String,
    onGoToHistory: (String) -> Unit,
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
    onOpenReader: () -> Unit = {},
    onCloneTab: () -> Unit,
    onSharePage: () -> Unit,
    onProtection: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleDesktopSite: () -> Unit,
    onCopyAllTabLinks: () -> Unit,
    onOpenRecentlyClosed: () -> Unit,
    selectedMuted: Boolean,
    cloudflareDetected: Boolean = false,
    cloudflareFix: CloudflareFixState = CloudflareFixState(),
    onFixCloudflare: () -> Unit = {},
    desktopSite: Boolean,
    hasTabLinks: Boolean,
    hasRecentlyClosed: Boolean,
    onToggleFullscreen: () -> Unit,
    onOpenPrivacy: () -> Unit = {},
    onManageFilters: () -> Unit = {},
    currentTitle: String = "",
    capturedLinks: List<String> = emptyList(),
    onOpenLinkGrabber: () -> Unit = {},
    onOpenSavedPages: () -> Unit = {},
    captureAudioVideo: Boolean = true,
    onToggleCaptureAudioVideo: () -> Unit = {},
    blockAdsEnabled: Boolean = true,
    activeFilterSourceCount: Int = 0,
    adblockerDisabledOnSite: Boolean = false,
    onToggleBlockAds: () -> Unit = {},
    onToggleDisableAdblockerOnSite: () -> Unit = {},
    onHideElement: () -> Unit = {},
    expandedState: MutableState<Boolean>,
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
                    .then(
                        if (layout.isBottom) {
                            Modifier
                        } else {
                            Modifier.windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Top),
                            )
                        },
                    )
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                layout.slots.forEach { slot ->
                    when (slot) {
                        ToolbarSlot.NAVIGATION -> {
                            BackHistoryButton(
                                enabled = backEnabled,
                                history = history,
                                currentUrl = historyCurrentUrl,
                                onBack = onBack,
                                onSelectHistory = onGoToHistory,
                            )
                            ToolbarIconButton(
                                onClick = onForward,
                                enabled = forwardEnabled,
                                icon = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = stringResource(R.string.browser_forward),
                            )
                            ToolbarIconButton(
                                onClick = onHome,
                                icon = Icons.Filled.Home,
                                contentDescription = stringResource(R.string.browser_home),
                            )
                        }
                        ToolbarSlot.ADDRESS -> {
                            AddressPill(
                                address = address,
                                currentUrl = currentUrl,
                                focused = focused,
                                onAddressChange = onAddressChange,
                                onFocusChanged = onFocusChanged,
                                onSubmit = onSubmit,
                                onReload = onReload,
                                onSecurityDetails = onSecurityDetails,
                                reloadEnabled = reloadEnabled,
                                onSwipeTab = onSwipeTab,
                                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                            )
                        }
                        ToolbarSlot.ACTIONS -> {
                            if (showTabChip) {
                                TabCountChip(
                                    count = tabCount,
                                    onClick = onOpenTabs,
                                    onLongClick = onNewTab,
                                )
                            }
                            ToolbarIconButton(
                                onClick = onDownload,
                                icon = Icons.Filled.Download,
                                contentDescription = if (captureAudioVideo) {
                                    stringResource(R.string.browser_download_media, downloadCount)
                                } else {
                                    stringResource(R.string.browser_download_media_paused)
                                },
                                badgeCount = if (captureAudioVideo) downloadCount else 0,
                                dimmed = !captureAudioVideo,
                            )
                            BrowserOverflowMenu(
                                reloadEnabled = reloadEnabled,
                                shareEnabled = currentUrl.isNotBlank(),
                                tabCount = tabCount,
                                showTabsItem = !showTabChip,
                                currentUrl = currentUrl,
                                selectedMuted = selectedMuted,
                                cloudflareDetected = cloudflareDetected,
                                cloudflareFix = cloudflareFix,
                                onFixCloudflare = onFixCloudflare,
                                desktopSite = desktopSite,
                                hasTabLinks = hasTabLinks,
                                hasRecentlyClosed = hasRecentlyClosed,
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
                                onOpenReader = onOpenReader,
                                onOpenPrivacy = onOpenPrivacy,
                                onManageFilters = onManageFilters,
                                onCloneTab = onCloneTab,
                                onReload = onReload,
                                onSharePage = onSharePage,
                                onProtection = onProtection,
                                onToggleMute = onToggleMute,
                                onToggleDesktopSite = onToggleDesktopSite,
                                onCopyAllTabLinks = onCopyAllTabLinks,
                                onOpenRecentlyClosed = onOpenRecentlyClosed,
                                onOpenTabs = onOpenTabs,
                                onToggleFullscreen = onToggleFullscreen,
                                currentTitle = currentTitle,
                                capturedLinks = capturedLinks,
                                onOpenLinkGrabber = onOpenLinkGrabber,
                                onOpenSavedPages = onOpenSavedPages,
                                captureAudioVideo = captureAudioVideo,
                                onToggleCaptureAudioVideo = onToggleCaptureAudioVideo,
                                blockAdsEnabled = blockAdsEnabled,
                                activeFilterSourceCount = activeFilterSourceCount,
                                adblockerDisabledOnSite = adblockerDisabledOnSite,
                                onToggleBlockAds = onToggleBlockAds,
                                onToggleDisableAdblockerOnSite = onToggleDisableAdblockerOnSite,
                                onHideElement = onHideElement,
                                expandedState = expandedState,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Back action with a long-press URL stack menu: the current tab's committed URLs newest first,
 * with the current page marked. Tapping an entry navigates to it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BackHistoryButton(
    enabled: Boolean,
    history: List<UrlStackEntry>,
    currentUrl: String,
    onBack: () -> Unit,
    onSelectHistory: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val backLabel = stringResource(R.string.browser_back)
    Box {
        Box(
            modifier = Modifier
                .size(48.dp)
                .combinedClickable(
                    role = Role.Button,
                    onClick = { if (enabled) onBack() },
                    onLongClick = { expanded = true },
                )
                .semantics { contentDescription = backLabel },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = null,
                tint = if (enabled) {
                    HyperDMSemanticColors.onToolbar
                } else {
                    HyperDMSemanticColors.onToolbar.copy(alpha = 0.38f)
                },
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            val newestFirst = history.asReversed()
            if (newestFirst.isEmpty()) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.browser_history_empty)) },
                    onClick = {},
                    enabled = false,
                )
            } else {
                newestFirst.take(MAX_HISTORY_MENU_ENTRIES).forEach { entry ->
                    val isCurrent = entry.url == currentUrl
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(
                                    text = UrlDisplayFormatter.format(entry.url),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (entry.title.isNotBlank()) {
                                    Text(
                                        text = entry.title,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        },
                        trailingIcon = if (isCurrent) {
                            { Icon(Icons.Filled.Check, contentDescription = null) }
                        } else {
                            null
                        },
                        onClick = {
                            expanded = false
                            onSelectHistory(entry.url)
                        },
                    )
                }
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
    badgeCount: Int = 0,
    dimmed: Boolean = false,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp),
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = if (dimmed) {
                HyperDMSemanticColors.onToolbar.copy(alpha = 0.45f)
            } else {
                HyperDMSemanticColors.onToolbar
            },
            disabledContentColor = HyperDMSemanticColors.onToolbar.copy(alpha = 0.38f),
        ),
    ) {
        if (badgeCount > 0) {
            BadgedBox(
                badge = {
                    Badge(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ) {
                        Text(
                            text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                },
            ) {
                Icon(icon, contentDescription = contentDescription)
            }
        } else {
            Icon(icon, contentDescription = contentDescription)
        }
    }
}

/** The open-tab count as a compact chip on the toolbar; long-press opens a new tab. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabCountChip(count: Int, onClick: () -> Unit, onLongClick: () -> Unit) {
    val chipDescription = stringResource(R.string.browser_tabs_count, count)
    Surface(
        shape = RoundedCornerShape(percent = 50),
        color = HyperDMSemanticColors.onToolbar.copy(alpha = 0.18f),
        contentColor = HyperDMSemanticColors.onToolbar,
        modifier = Modifier
            .padding(end = 4.dp)
            .combinedClickable(
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .semantics { contentDescription = chipDescription },
    ) {
        Row(
            Modifier.heightIn(min = 32.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.Tab,
                contentDescription = null,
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
 * The 1DM address pill: TLS status, the shown URL / editable field and reload, inside one rounded
 * surface. While not editing, the URL is plain text: tapping enters edit mode without selecting
 * the URL text, and a horizontal swipe switches tabs. While editing, the field holds only what
 * the user typed; when not editing, the current URL is shown in 1DM's display form (no
 * http/https scheme, no leading www.).
 */
@Composable
private fun AddressPill(
    address: String,
    currentUrl: String,
    focused: Boolean,
    onAddressChange: (String) -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    onSubmit: () -> Unit,
    onReload: () -> Unit,
    onSecurityDetails: () -> Unit,
    reloadEnabled: Boolean,
    onSwipeTab: (TabSwipeDirection) -> Unit,
    modifier: Modifier = Modifier,
) {
    val addressLabel = stringResource(R.string.browser_address_label)
    val shown = if (focused) address else UrlDisplayFormatter.format(currentUrl)
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var swipeDx by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(focused) {
        if (focused) {
            runCatching { focusRequester.requestFocus() }
            keyboard?.show()
        }
    }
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
            SslStatusIcon(url = currentUrl, onClick = onSecurityDetails)
            Spacer(Modifier.width(8.dp))
            if (focused) {
                BasicTextField(
                    value = shown,
                    onValueChange = { value -> if (focused) onAddressChange(value) },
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
                        .defaultMinSize(minWidth = 96.dp)
                        .focusRequester(focusRequester)
                        .onFocusChanged { state ->
                            if (state.isFocused != focused) onFocusChanged(state.isFocused)
                        }
                        .semantics { contentDescription = addressLabel },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { onSubmit() }),
                    decorationBox = { innerTextField ->
                        Box(contentAlignment = Alignment.CenterStart) {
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
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 96.dp)
                        .pointerInput(focused) {
                            if (!focused) {
                                detectHorizontalDragGestures(
                                    onDragStart = { swipeDx = 0f },
                                    onHorizontalDrag = { change, dragAmount ->
                                        change.consume()
                                        swipeDx += dragAmount
                                    },
                                    onDragEnd = {
                                        tabSwipeDirection(swipeDx)?.let(onSwipeTab)
                                        swipeDx = 0f
                                    },
                                    onDragCancel = { swipeDx = 0f },
                                )
                            }
                        }
                        .clickable(role = Role.Button) { onFocusChanged(true) }
                        .semantics { contentDescription = addressLabel },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = shown.ifEmpty { stringResource(R.string.browser_address_placeholder) },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (shown.isEmpty()) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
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
private fun SslStatusIcon(url: String, onClick: () -> Unit) {
    val secure = url.startsWith("https://")
    val hasPage = url.isNotBlank()
    Icon(
        imageVector = when {
            secure -> Icons.Filled.Lock
            hasPage -> Icons.Filled.Warning
            else -> Icons.Filled.Info
        },
        contentDescription = stringResource(
            when {
                secure -> R.string.browser_secure_connection
                hasPage -> R.string.browser_not_secure
                else -> R.string.browser_no_page_loaded
            },
        ),
        tint = when {
            secure -> HyperDMSemanticColors.tlsValid
            hasPage -> HyperDMSemanticColors.tlsNone
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = Modifier.size(44.dp).clickable(role = Role.Button, onClick = onClick).padding(13.dp),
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
    selectedMuted: Boolean,
    cloudflareDetected: Boolean = false,
    cloudflareFix: CloudflareFixState = CloudflareFixState(),
    onFixCloudflare: () -> Unit = {},
    desktopSite: Boolean,
    hasTabLinks: Boolean,
    hasRecentlyClosed: Boolean,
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
    onOpenReader: () -> Unit = {},
    onCloneTab: () -> Unit,
    onReload: () -> Unit,
    onSharePage: () -> Unit,
    onProtection: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleDesktopSite: () -> Unit,
    onCopyAllTabLinks: () -> Unit,
    onOpenRecentlyClosed: () -> Unit,
    onOpenTabs: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onSecurityDetails: () -> Unit = {},
    onOpenPrivacy: () -> Unit = {},
    onManageFilters: () -> Unit = {},
    currentTitle: String = "",
    capturedLinks: List<String> = emptyList(),
    onOpenLinkGrabber: () -> Unit = {},
    onOpenSavedPages: () -> Unit = {},
    captureAudioVideo: Boolean = true,
    onToggleCaptureAudioVideo: () -> Unit = {},
    blockAdsEnabled: Boolean = true,
    activeFilterSourceCount: Int = 0,
    adblockerDisabledOnSite: Boolean = false,
    onToggleBlockAds: () -> Unit = {},
    onToggleDisableAdblockerOnSite: () -> Unit = {},
    onHideElement: () -> Unit = {},
    expandedState: MutableState<Boolean>,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(cloudflareFix.notDetected) {
        if (cloudflareFix.notDetected) {
            android.widget.Toast.makeText(
                context,
                R.string.cf_fix_not_detected,
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }
    ToolbarIconButton(
        onClick = { expandedState.value = true },
        icon = Icons.Filled.MoreVert,
        contentDescription = stringResource(R.string.browser_more_options),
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
 * The fullscreen menu strip: navigation and tab actions over the page. It hides on scroll-down
 * and is revealed by scrolling up, pulling down from the top edge, or swiping in from the right
 * edge.
 */
@Composable
private fun FullscreenMenuStrip(
    modifier: Modifier = Modifier,
    tabCount: Int,
    backEnabled: Boolean,
    forwardEnabled: Boolean,
    reloadEnabled: Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onHome: () -> Unit,
    onReload: () -> Unit,
    onOpenTabs: () -> Unit,
    onExit: () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = HyperDMSemanticColors.toolbar.copy(alpha = 0.94f),
        contentColor = HyperDMSemanticColors.onToolbar,
        tonalElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp),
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
            ToolbarIconButton(
                onClick = onHome,
                icon = Icons.Filled.Home,
                contentDescription = stringResource(R.string.browser_home),
            )
            ToolbarIconButton(
                onClick = onReload,
                enabled = reloadEnabled,
                icon = Icons.Filled.Refresh,
                contentDescription = stringResource(R.string.browser_reload),
            )
            Spacer(Modifier.weight(1f))
            ToolbarIconButton(
                onClick = onOpenTabs,
                icon = Icons.Filled.Tab,
                contentDescription = stringResource(R.string.browser_tabs_count, tabCount),
            )
            ToolbarIconButton(
                onClick = onExit,
                icon = Icons.Filled.FullscreenExit,
                contentDescription = stringResource(R.string.browser_exit_fullscreen),
            )
        }
    }
}

/** Clone dialog: pick mobile or desktop rendering for the duplicated tab. */
@Composable
private fun CloneTabDialog(
    onDismiss: () -> Unit,
    onClone: (desktop: Boolean) -> Unit,
) {
    var desktop by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_clone_dialog_title)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.browser_clone_dialog_message),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(8.dp))
                CloneChoiceRow(
                    label = stringResource(R.string.browser_clone_mobile),
                    selected = !desktop,
                    onClick = { desktop = false },
                )
                CloneChoiceRow(
                    label = stringResource(R.string.browser_clone_desktop),
                    selected = desktop,
                    onClick = { desktop = true },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onClone(desktop) }) {
                Text(stringResource(R.string.browser_clone_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.browser_cancel))
            }
        },
    )
}

@Composable
private fun CloneChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

/** Recently closed tabs list with open and clear actions. */
@Composable
private fun RecentlyClosedTabsDialog(
    closed: List<ClosedTab>,
    onDismiss: () -> Unit,
    onOpen: (String) -> Unit,
    onClear: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tabs_recently_closed_title)) },
        text = {
            if (closed.isEmpty()) {
                Text(stringResource(R.string.tabs_recently_closed_empty))
            } else {
                Column {
                    closed.take(8).forEach { tab ->
                        val host = runCatching { java.net.URI(tab.url).host }
                            .getOrNull()
                            ?.takeIf { it.isNotBlank() }
                        val label = tab.title.ifBlank { host ?: stringResource(R.string.tabs_untitled) }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Button) { onOpen(tab.tabId) }
                                .padding(vertical = 8.dp),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            host?.takeIf { it != label }?.let { hostLabel ->
                                Text(
                                    text = hostLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.tabs_recently_closed_close))
            }
        },
        dismissButton = {
            if (closed.isNotEmpty()) {
                TextButton(onClick = onClear) {
                    Text(stringResource(R.string.tabs_recently_closed_clear))
                }
            }
        },
    )
}

/**
 * The only control left on screen when the fullscreen strip is hidden. A 48 dp target with an
 * explicit content description; Back on the keyboard or gesture also leaves fullscreen.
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

/** Pull-down distance needed to reveal the hidden fullscreen strip, in pixels. */
private const val EDGE_REVEAL_PX = 24f

/** Edge swipe distance needed to trigger a fullscreen gesture, in pixels. */
private const val EDGE_SWIPE_PX = 48f

/** Maximum number of URLs listed in the Back long-press history menu. */
private const val MAX_HISTORY_MENU_ENTRIES = 12
