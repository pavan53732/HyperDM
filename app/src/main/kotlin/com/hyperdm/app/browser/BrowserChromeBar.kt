package com.hyperdm.app.browser

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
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
import com.hyperdm.app.ui.components.rememberHyperHaptics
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
import kotlinx.coroutines.delay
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

/**
 * One compact 1DM toolbar: navigation icons, the address pill (TLS status, URL field and
 * reload), the tab-count chip, the media download entry and the overflow. Slot order and
 * alignment follow [layout] (top/bottom bar and one-hand mode). Every icon button is a 48 dp
 * target.
 *
 * While [incognito] is true the bar is tinted with the Hyper Purple accent and carries a
 * one-line [IncognitoBanner] above the controls, so a private tab is recognisable at a glance.
 */
@Composable
internal fun BrowserToolbar(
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
    incognito: Boolean = false,
    loading: Boolean = false,
    onStopLoading: () -> Unit = {},
) {
    val haptics = rememberHyperHaptics()
    // The media badge pulses once whenever the captured-media count grows, and the first capture
    // of a session also gets a confirm haptic so media found in a background tab is noticeable.
    var previousMediaCount by remember { mutableIntStateOf(downloadCount) }
    var mediaPulseTarget by remember { mutableFloatStateOf(1f) }
    val mediaPulse by animateFloatAsState(
        targetValue = mediaPulseTarget,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow,
        ),
        label = "mediaBadgePulse",
    )
    LaunchedEffect(downloadCount) {
        val previous = previousMediaCount
        previousMediaCount = downloadCount
        if (downloadCount > previous) {
            if (previous == 0) haptics.confirm()
            mediaPulseTarget = MEDIA_BADGE_PULSE_SCALE
            delay(MEDIA_BADGE_PULSE_HOLD_MS)
            mediaPulseTarget = 1f
        }
    }
    Surface(
        modifier = Modifier.semantics { testTag = "browser_toolbar" },
        color = if (incognito) {
            HyperDMSemanticColors.hyperPurple
        } else {
            HyperDMSemanticColors.toolbar
        },
        contentColor = HyperDMSemanticColors.onToolbar,
    ) {
        Column(Modifier.fillMaxWidth()) {
            if (incognito) IncognitoBanner()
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
                        ToolbarSlot.NAVIGATION -> ToolbarSlotVisibility(visible = !focused) {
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
                                loading = loading,
                                onStopLoading = onStopLoading,
                                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                            )
                        }
                        ToolbarSlot.ACTIONS -> ToolbarSlotVisibility(visible = !focused) {
                            if (showTabChip) {
                                TabCountChip(
                                    count = tabCount,
                                    onClick = onOpenTabs,
                                    onLongClick = onNewTab,
                                )
                            }
                            // The pulse scales the whole button (icon plus badge) so the badge
                            // itself keeps its Material sizing and semantics.
                            Box(
                                Modifier.graphicsLayer {
                                    scaleX = mediaPulse
                                    scaleY = mediaPulse
                                },
                            ) {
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
                            }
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
}

/**
 * A slim one-line strip shown above the toolbar controls while the active tab is private.
 *
 * It is a reminder only: it has no actions, so it never takes focus, and it is capped to one
 * line with ellipsis so a long translation cannot break a 360 dp layout. The translucent fill
 * lightens the purple toolbar surface instead of introducing a second brand colour.
 */
@Composable
internal fun IncognitoBanner(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            // Polite so TalkBack announces the banner when a private tab becomes active,
            // without interrupting whatever the user is currently reading.
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = HyperDMSemanticColors.onToolbar.copy(alpha = 0.12f),
        contentColor = HyperDMSemanticColors.onToolbar,
    ) {
        Text(
            text = stringResource(R.string.browser_incognito_banner),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
        )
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
    val haptics = rememberHyperHaptics()
    val backLabel = stringResource(R.string.browser_back)
    Box {
        Box(
            modifier = Modifier
                .size(48.dp)
                .combinedClickable(
                    role = Role.Button,
                    onClick = { if (enabled) onBack() },
                    onLongClick = {
                        haptics.confirm()
                        expanded = true
                    },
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

/**
 * Holds one toolbar slot in the layout tree while animating it in and out, so the address pill
 * can grow to the full toolbar width while editing and the navigation and action clusters
 * collapse away instead of vanishing abruptly.
 */
@Composable
private fun ToolbarSlotVisibility(visible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(TOOLBAR_SLOT_EXPAND_MS)) + expandHorizontally(),
        exit = fadeOut(tween(TOOLBAR_SLOT_COLLAPSE_MS)) + shrinkHorizontally(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) { content() }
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
    val haptics = rememberHyperHaptics()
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
                onLongClick = {
                    haptics.confirm()
                    onLongClick()
                },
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
    loading: Boolean = false,
    onStopLoading: () -> Unit = {},
) {
    val haptics = rememberHyperHaptics()
    val addressLabel = stringResource(R.string.browser_address_label)
    val shown = UrlDisplayFormatter.format(currentUrl)
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var swipeDx by remember { mutableFloatStateOf(0f) }
    // The editable text is a TextFieldValue so entering the bar can select the whole URL:
    // typing then replaces it, while a tap still places the caret anywhere inside it.
    var fieldValue by remember { mutableStateOf(TextFieldValue(address)) }
    // Guards the mount race: a BasicTextField composed with focused = true reports
    // isFocused = false on its first layout pass, before focusRequester.requestFocus()
    // completes. Without this latch that transient false would immediately collapse the bar.
    var hasGainedFocus by remember(focused) { mutableStateOf(false) }
    LaunchedEffect(focused) {
        if (focused) {
            fieldValue = TextFieldValue(
                text = address,
                selection = TextRange(0, address.length),
            )
            runCatching { focusRequester.requestFocus() }
            keyboard?.show()
        }
    }
    // The host may pre-fill the current URL just after focus is granted; adopt it (fully
    // selected) so the user can type over it straight away.
    LaunchedEffect(address, focused) {
        if (focused && fieldValue.text != address) {
            fieldValue = TextFieldValue(
                text = address,
                selection = TextRange(0, address.length),
            )
        }
    }
    // Back collapses the bar instead of leaving the screen while the field owns focus.
    BackHandler(enabled = focused) { onFocusChanged(false) }
    val borderColor by animateColorAsState(
        targetValue = if (focused) MaterialTheme.colorScheme.primary else Color.Transparent,
        animationSpec = tween(ADDRESS_FOCUS_ANIM_MS),
        label = "addressPillBorderColor",
    )
    val borderWidth by animateDpAsState(
        targetValue = if (focused) ADDRESS_FOCUS_BORDER_WIDTH else 0.dp,
        animationSpec = tween(ADDRESS_FOCUS_ANIM_MS),
        label = "addressPillBorderWidth",
    )
    val pillElevation by animateDpAsState(
        targetValue = if (focused) ADDRESS_FOCUS_ELEVATION else 0.dp,
        animationSpec = tween(ADDRESS_FOCUS_ANIM_MS),
        label = "addressPillElevation",
    )
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(percent = 50),
        color = HyperDMSemanticColors.addressField,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(borderWidth, borderColor),
        tonalElevation = pillElevation,
        shadowElevation = pillElevation,
    ) {
        Row(
            Modifier
                .heightIn(min = 44.dp)
                .animateContentSize()
                .padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (focused) {
                IconButton(
                    onClick = { onFocusChanged(false) },
                    modifier = Modifier.size(40.dp),
                    colors = IconButtonDefaults.iconButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.browser_address_close_edit),
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                SslStatusIcon(url = currentUrl, onClick = onSecurityDetails)
            }
            Spacer(Modifier.width(8.dp))
            if (focused) {
                BasicTextField(
                    value = fieldValue,
                    onValueChange = { value ->
                        fieldValue = value
                        onAddressChange(value.text)
                    },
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
                            if (state.isFocused) {
                                hasGainedFocus = true
                            } else if (hasGainedFocus) {
                                onFocusChanged(false)
                            }
                        }
                        .semantics { contentDescription = addressLabel },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { onSubmit() }),
                    decorationBox = { innerTextField ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (fieldValue.text.isEmpty()) {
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
                                        tabSwipeDirection(swipeDx)?.let { direction ->
                                            haptics.tick()
                                            onSwipeTab(direction)
                                        }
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
            if (focused) {
                if (address.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            fieldValue = TextFieldValue("")
                            onAddressChange("")
                        },
                        modifier = Modifier.size(40.dp),
                        colors = IconButtonDefaults.iconButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.browser_address_clear),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                IconButton(
                    onClick = onSubmit,
                    modifier = Modifier.size(40.dp),
                    colors = IconButtonDefaults.iconButtonColors(
                        contentColor = MaterialTheme.colorScheme.primary,
                    ),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = stringResource(R.string.browser_go_to_address),
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else if (loading) {
                // While a page is loading the reload action becomes a stop action, so the
                // user can abort a slow or wrong navigation without leaving the toolbar.
                IconButton(
                    onClick = onStopLoading,
                    modifier = Modifier.size(40.dp),
                    colors = IconButtonDefaults.iconButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.browser_stop_loading),
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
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
internal fun ChromeSlot(visible: Boolean, content: @Composable () -> Unit) {
    if (visible) content()
}

/**
 * The fullscreen menu strip: navigation and tab actions over the page. It hides on scroll-down
 * and is revealed by scrolling up, pulling down from the top edge, or swiping in from the right
 * edge.
 */
@Composable
internal fun FullscreenMenuStrip(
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
internal fun CloneTabDialog(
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
internal fun RecentlyClosedTabsDialog(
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
internal fun FullscreenExitButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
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
internal fun AiRankingStatusLine(status: String, modifier: Modifier = Modifier) {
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

/** Enter duration of the toolbar slot expand/collapse animation, in milliseconds. */
private const val TOOLBAR_SLOT_EXPAND_MS = 300

/** Exit duration of the toolbar slot expand/collapse animation, in milliseconds. */
private const val TOOLBAR_SLOT_COLLAPSE_MS = 150

/** Duration of the address pill's focus border and elevation animation, in milliseconds. */
private const val ADDRESS_FOCUS_ANIM_MS = 180

/** Border width of the address pill while it is being edited. */
private val ADDRESS_FOCUS_BORDER_WIDTH = 1.5.dp

/** Elevation of the address pill while it is being edited. */
private val ADDRESS_FOCUS_ELEVATION = 4.dp

/** Pull-down distance needed to reveal the hidden fullscreen strip, in pixels. */
private const val EDGE_REVEAL_PX = 24f

/** Edge swipe distance needed to trigger a fullscreen gesture, in pixels. */
private const val EDGE_SWIPE_PX = 48f

/** Maximum number of URLs listed in the Back long-press history menu. */
private const val MAX_HISTORY_MENU_ENTRIES = 12

/** Peak scale of the media badge pulse when the captured-media count grows. */
private const val MEDIA_BADGE_PULSE_SCALE = 1.18f

/** How long the media badge holds its peak scale before settling back to 1f. */
private const val MEDIA_BADGE_PULSE_HOLD_MS = 160L
