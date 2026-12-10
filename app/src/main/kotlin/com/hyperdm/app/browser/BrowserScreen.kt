package com.hyperdm.app.browser

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tab
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.downloads.DownloadSheetContent
import com.hyperdm.app.downloads.VideoReadyBanner
import com.hyperdm.browser.tabs.TabEvent
import com.hyperdm.browser.tabs.TabLoadState
import org.mozilla.geckoview.GeckoView

@Composable
fun BrowserScreen(viewModel: BrowserViewModel, onOpenTabs: () -> Unit) {
    val tabs by viewModel.tabs.collectAsStateWithLifecycle()
    val selected by viewModel.selectedTab.collectAsStateWithLifecycle()
    val engine by viewModel.selectedEngine.collectAsStateWithLifecycle()
    val page by viewModel.selectedPage.collectAsStateWithLifecycle()
    val sheetState by viewModel.sheetState.collectAsStateWithLifecycle()
    val videoReady by viewModel.videoReady.collectAsStateWithLifecycle()
    val revealed by viewModel.revealed.collectAsStateWithLifecycle()
    val sheetOpen by viewModel.sheetOpen.collectAsStateWithLifecycle()
    val pendingHandoff by viewModel.pendingHandoff.collectAsStateWithLifecycle()
    val pendingExternalLaunch by viewModel.pendingExternalLaunch.collectAsStateWithLifecycle()
    val popupApproval by viewModel.popupApproval.collectAsStateWithLifecycle()
    val adNotice by viewModel.adNotice.collectAsStateWithLifecycle()
    val permissionPrompt by viewModel.permissionPrompt.collectAsStateWithLifecycle()
    val protection by viewModel.protectionState.collectAsStateWithLifecycle()
    val protectionOpen by viewModel.protectionPanelOpen.collectAsStateWithLifecycle()
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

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
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current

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
        if (com.hyperdm.app.BuildConfig.DEBUG) {
            // Give restoration a moment so a restarted app does not gain an extra fixture tab.
            kotlinx.coroutines.delay(500)
            if (tabs.isEmpty()) {
                com.hyperdm.app.FixtureServer.start(context)?.let { viewModel.openUrl(it) }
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
                is TabEvent.LimitReached ->
                    snackbarHostState.showSnackbar("Tab limit reached: ${event.limit} tabs open.")
                is TabEvent.TabCrashed ->
                    snackbarHostState.showSnackbar("A tab's renderer crashed. Open Tabs to retry it.")
            }
        }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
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
                onProtection = { viewModel.openProtectionPanel() },
            )
            protectionModel?.let { model ->
                ProtectionRelaxedBar(model = model, onUndo = { viewModel.undoRelaxation() })
            }
            selected?.takeIf { it.state == TabLoadState.LOADING }?.let { loading ->
                val percent = loading.progress
                LinearProgressIndicator(
                    progress = { percent / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { stateDescription = "Loading page: $percent%" },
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
                            text = failed.lastError ?: "This tab failed to load.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { viewModel.retryTab(failed.tabId) }) { Text("Retry") }
                    }
                }
            }
            Box(Modifier.fillMaxSize()) {
                val current = engine
                if (current == null) {
                    Text(
                        text = if (tabs.isEmpty()) "Open a tab to start browsing." else "Preparing tab…",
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
                        modifier = Modifier.align(Alignment.BottomCenter),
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
            onDismiss = { viewModel.closeSheet() },
            onSelectQuality = { videoId, qualityId -> viewModel.selectQuality(videoId, qualityId) },
            onDownloadNow = { videoId -> viewModel.downloadNow(videoId) },
            onSaveForLater = { videoId -> viewModel.saveForLater(videoId) },
            onReveal = { videoId, qualityId -> viewModel.revealUrl(videoId, qualityId) },
            onCopy = { videoId, qualityId -> viewModel.copyUrl(videoId, qualityId) },
            onHideReveal = { viewModel.clearReveal() },
        )
    }
}

/**
 * One compact toolbar: navigation icons, a full-width address pill, the media download entry,
 * and the tab-count chip. There is no second URL row - submitting happens from the pill.
 *
 * At phone width (360 dp and up to [COMPACT_TOOLBAR_MAX_WIDTH]) the reload, protection and
 * download actions collapse into a single overflow button so the address pill keeps the
 * remaining width; wider layouts show them inline. Every icon button is a 48 dp target.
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
    onProtection: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxWidth < COMPACT_TOOLBAR_MAX_WIDTH
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, enabled = backEnabled, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                IconButton(onClick = onForward, enabled = forwardEnabled, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward")
                }
                if (!compact) {
                    IconButton(onClick = onReload, enabled = reloadEnabled, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Reload")
                    }
                }
                AddressField(
                    address = address,
                    currentUrl = currentUrl,
                    onAddressChange = onAddressChange,
                    onSubmit = onSubmit,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                )
                if (compact) {
                    BrowserOverflowMenu(
                        reloadEnabled = reloadEnabled,
                        downloadCount = downloadCount,
                        onReload = onReload,
                        onProtection = onProtection,
                        onDownload = onDownload,
                    )
                } else {
                    IconButton(onClick = onProtection, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.Shield, contentDescription = "Site protection")
                    }
                    IconButton(onClick = onDownload, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.Download, contentDescription = "Download media ($downloadCount)")
                    }
                }
                AssistChip(
                    onClick = onOpenTabs,
                    label = { Text("$tabCount") },
                    leadingIcon = {
                        Icon(Icons.Filled.Tab, contentDescription = null, modifier = Modifier.size(14.dp))
                    },
                    modifier = Modifier.semantics { contentDescription = "Tabs ($tabCount)" },
                )
            }
        }
    }
}

/** Address pill: labelled field, IME Go, and an explicit Go action. */
@Composable
private fun AddressField(
    address: String,
    currentUrl: String,
    onAddressChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    OutlinedTextField(
        // While editing, the field holds only what the user typed; the current URL
        // reappears as a placeholder instead of being edited in place.
        value = address.ifEmpty { if (focused) "" else currentUrl },
        onValueChange = onAddressChange,
        singleLine = true,
        modifier = modifier.onFocusChanged { focused = it.isFocused },
        label = { Text("Address") },
        placeholder = { Text(currentUrl.ifBlank { "Search or enter address" }, maxLines = 1) },
        textStyle = MaterialTheme.typography.bodyMedium,
        shape = MaterialTheme.shapes.extraLarge,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { onSubmit() }),
        trailingIcon = {
            IconButton(onClick = onSubmit) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Go to address")
            }
        },
    )
}

/** Compact replacement for the inline reload, protection and download buttons. */
@Composable
private fun BrowserOverflowMenu(
    reloadEnabled: Boolean,
    downloadCount: Int,
    onReload: () -> Unit,
    onProtection: () -> Unit,
    onDownload: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Filled.MoreVert, contentDescription = "More options")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("Reload") },
                onClick = {
                    expanded = false
                    onReload()
                },
                enabled = reloadEnabled,
                leadingIcon = { Icon(Icons.Filled.Refresh, contentDescription = null) },
            )
            DropdownMenuItem(
                text = { Text("Site protection") },
                onClick = {
                    expanded = false
                    onProtection()
                },
                leadingIcon = { Icon(Icons.Filled.Shield, contentDescription = null) },
            )
            DropdownMenuItem(
                text = { Text("Download media ($downloadCount)") },
                onClick = {
                    expanded = false
                    onDownload()
                },
                leadingIcon = { Icon(Icons.Filled.Download, contentDescription = null) },
            )
        }
    }
}

/** Below this toolbar width the secondary actions move into the overflow menu. */
private val COMPACT_TOOLBAR_MAX_WIDTH = 480.dp

private fun normalize(input: String): String = when {
    input.startsWith("http://") || input.startsWith("https://") -> input
    input.contains(' ') -> "https://www.google.com/search?q=${input.replace(' ', '+')}"
    input.contains('.') -> "https://$input"
    else -> "https://www.google.com/search?q=$input"
}
