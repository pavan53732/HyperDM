package com.hyperdm.app.browser

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddToHomeScreen
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LayersClear
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.ListAlt
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.browser.tabs.TabEntry

/**
 * 1DM+ style right-anchored 51%-width full-height overflow panel with a pinned 6-icon
 * header toolbar (Back / Forward / Star / Reload / Gear / Grid) and a single continuous
 * scrollable list of browser actions and toggles.
 */
@Composable
internal fun BrowserOverflowPanel(
    visible: Boolean,
    onDismiss: () -> Unit,
    backEnabled: Boolean,
    forwardEnabled: Boolean,
    reloadEnabled: Boolean,
    shareEnabled: Boolean,
    currentUrl: String,
    currentTitle: String,
    selectedMuted: Boolean,
    cloudflareDetected: Boolean,
    cloudflareFix: CloudflareFixState,
    desktopSite: Boolean,
    hasTabLinks: Boolean,
    hasRecentlyClosed: Boolean,
    captureAudioVideo: Boolean,
    blockAdsEnabled: Boolean,
    activeFilterSourceCount: Int,
    adblockerDisabledOnSite: Boolean,
    darkMode: Boolean,
    javascriptEnabled: Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReload: () -> Unit,
    onOpenTabsDrawer: () -> Unit,
    onNewTab: () -> Unit,
    onNewIncognitoTab: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenVault: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onToggleBlockAds: () -> Unit,
    onToggleDisableAdblockerOnSite: () -> Unit,
    onHideElement: () -> Unit,
    onToggleCaptureAudioVideo: () -> Unit,
    onOpenPageResources: () -> Unit,
    onTranslatePage: (String) -> Unit,
    onOpenQr: () -> Unit,
    onCloneTab: () -> Unit,
    onOpenLinkGrabber: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenClipboardLinks: () -> Unit,
    onOpenClearData: () -> Unit,
    onOpenPlayer: (String) -> Unit,
    onViewPageSource: () -> Unit,
    onViewPageSourceWith: () -> Unit,
    onPrintPage: () -> Unit,
    onSavePage: () -> Unit,
    onSavePagePdf: () -> Unit,
    onOpenSavedPages: () -> Unit,
    onFindInPage: () -> Unit,
    onCopyLink: () -> Unit,
    onCopyAllTabLinks: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onSharePage: () -> Unit,
    onToggleDarkMode: () -> Unit,
    onToggleDesktopSite: () -> Unit,
    onToggleJavascript: () -> Unit,
    onAddToShortcuts: () -> Unit,
    onOpenReader: () -> Unit,
    onManageFilters: () -> Unit,
    onOpenSiteControls: () -> Unit,
    onOpenUserscripts: () -> Unit,
    onOpenBrowserSettings: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAbout: () -> Unit,
    onProtection: () -> Unit,
    onToggleMute: () -> Unit,
    onFixCloudflare: () -> Unit,
    onOpenRecentlyClosed: () -> Unit,
    onOpenScheduler: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onRememberAndExit: () -> Unit = {},
    onExitBrowser: () -> Unit = {},
    onOpenInApp: () -> Unit = {},
    onLoginExternalBrowser: () -> Unit = {},
    onAddToHomescreen: () -> Unit = {},
    onShareToBrowser: () -> Unit = {},
    forceContextMenu: Boolean = false,
    onImportCookies: () -> Unit = {},
    onForceVideoFullscreen: () -> Unit = {},
    onToggleForceContextMenu: () -> Unit = {},
    onAddBookmark: () -> Unit = {},
    onBookmarkAllTabs: () -> Unit = {},
    onReadAloud: () -> Unit = {},
    onEnterPip: () -> Unit = {},
    onBackgroundPlay: () -> Unit = {},
) {
    if (visible) {
        BackHandler(onBack = onDismiss)
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.42f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
            AnimatedVisibility(
                visible = visible,
                enter = slideInHorizontally(initialOffsetX = { it }),
                exit = slideOutHorizontally(targetOffsetX = { it }),
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(0.51f)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 3.dp,
                    shadowElevation = 12.dp,
                ) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(
                                    WindowInsetsSides.Top + WindowInsetsSides.Bottom + WindowInsetsSides.End,
                                ),
                            ),
                    ) {
                        // Pinned 6-icon header toolbar: Back / Forward / Star / Reload / Gear / Grid
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .padding(horizontal = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            HeaderIcon(
                                icon = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.browser_back),
                                enabled = backEnabled,
                                onClick = { onBack(); onDismiss() },
                            )
                            HeaderIcon(
                                icon = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = stringResource(R.string.browser_forward),
                                enabled = forwardEnabled,
                                onClick = { onForward(); onDismiss() },
                            )
                            HeaderIcon(
                                icon = Icons.Filled.StarBorder,
                                contentDescription = stringResource(R.string.browser_bookmarks),
                                enabled = currentUrl.isNotBlank(),
                                onClick = { onDismiss(); onOpenBookmarks() },
                            )
                            HeaderIcon(
                                icon = Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.browser_reload),
                                enabled = reloadEnabled,
                                onClick = { onDismiss(); onReload() },
                            )
                            HeaderIcon(
                                icon = Icons.Filled.Settings,
                                contentDescription = stringResource(R.string.settings_title),
                                onClick = { onDismiss(); onOpenBrowserSettings() },
                            )
                            HeaderIcon(
                                icon = Icons.Filled.GridView,
                                contentDescription = stringResource(R.string.tabs_drawer_title),
                                onClick = { onDismiss(); onOpenTabsDrawer() },
                            )
                        }
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("browser_overflow_list"),
                        ) {
                            item {
                                PanelActionRow(Icons.Filled.Add, stringResource(R.string.browser_new_tab)) {
                                    onDismiss(); onNewTab()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.VisibilityOff, stringResource(R.string.browser_new_incognito_tab)) {
                                    onDismiss(); onNewIncognitoTab()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.Download, stringResource(R.string.browser_open_downloads)) {
                                    onDismiss(); onOpenDownloads()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.Key, stringResource(R.string.vault_title)) {
                                    onDismiss(); onOpenVault()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.Dns, stringResource(R.string.privacy_secured_dns)) {
                                    onDismiss(); onOpenPrivacy()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.Save, stringResource(R.string.browser_remember_exit)) {
                                    onDismiss(); onRememberAndExit()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.PowerSettingsNew, stringResource(R.string.browser_exit_browser)) {
                                    onDismiss(); onExitBrowser()
                                }
                            }
                            item {
                                PanelToggleRow(
                                    icon = Icons.Filled.Shield,
                                    label = stringResource(R.string.browser_block_ads),
                                    checked = blockAdsEnabled,
                                    badgeCount = activeFilterSourceCount,
                                ) {
                                    onDismiss(); onToggleBlockAds()
                                }
                            }
                            item {
                                PanelToggleRow(
                                    icon = Icons.Filled.Shield,
                                    label = stringResource(R.string.browser_disable_adblocker_site),
                                    checked = adblockerDisabledOnSite,
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onToggleDisableAdblockerOnSite()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.LayersClear,
                                    stringResource(R.string.browser_hide_element),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onHideElement()
                                }
                            }
                            item {
                                PanelToggleRow(
                                    icon = Icons.Filled.Movie,
                                    label = stringResource(R.string.browser_capture_audio_video),
                                    checked = captureAudioVideo,
                                ) {
                                    onDismiss(); onToggleCaptureAudioVideo()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.ListAlt, stringResource(R.string.browser_page_resources)) {
                                    onDismiss(); onOpenPageResources()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.Translate,
                                    stringResource(R.string.browser_translate_page),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onTranslatePage(currentUrl)
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.OpenInNew,
                                    stringResource(R.string.browser_open_in_app),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onOpenInApp()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.QrCodeScanner, stringResource(R.string.browser_scan_qr)) {
                                    onDismiss(); onOpenQr()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.Key,
                                    stringResource(R.string.browser_import_cookies),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onImportCookies()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.Key,
                                    stringResource(R.string.browser_login_external_browser),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onLoginExternalBrowser()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.ContentCopy, stringResource(R.string.browser_clone_tab)) {
                                    onDismiss(); onCloneTab()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.Link,
                                    stringResource(R.string.wave9_grabber_title),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onOpenLinkGrabber()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.History, stringResource(R.string.browser_history)) {
                                    onDismiss(); onOpenHistory()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.Link, stringResource(R.string.browser_clipboard_links)) {
                                    onDismiss(); onOpenClipboardLinks()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.DeleteSweep, stringResource(R.string.browser_clear_browsing_data)) {
                                    onDismiss(); onOpenClearData()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.VolumeUp,
                                    stringResource(R.string.browser_read_aloud),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onReadAloud()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.Fullscreen,
                                    stringResource(R.string.browser_force_video_fullscreen),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onForceVideoFullscreen()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.Fullscreen,
                                    stringResource(R.string.browser_enter_pip),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onEnterPip()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.Movie,
                                    stringResource(R.string.browser_background_play),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onBackgroundPlay()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.Code,
                                    stringResource(R.string.browser_view_page_source),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onViewPageSource()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.OpenInNew,
                                    stringResource(R.string.browser_view_page_source_with),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onViewPageSourceWith()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.Print,
                                    stringResource(R.string.browser_print_page),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onPrintPage()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.Save,
                                    stringResource(R.string.browser_save_page),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onSavePage()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.PictureAsPdf,
                                    stringResource(R.string.browser_save_page_pdf),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onSavePagePdf()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.Save, stringResource(R.string.wave8_sp_title)) {
                                    onDismiss(); onOpenSavedPages()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.FindInPage,
                                    stringResource(R.string.browser_find_in_page),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onFindInPage()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.Link,
                                    stringResource(R.string.browser_copy_link),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onCopyLink()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.ContentCopy,
                                    stringResource(R.string.browser_copy_all_links),
                                    enabled = hasTabLinks,
                                ) {
                                    onDismiss(); onCopyAllTabLinks()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.AddToHomeScreen,
                                    stringResource(R.string.browser_add_to_homescreen),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onAddToHomescreen()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.Bookmarks, stringResource(R.string.browser_bookmarks)) {
                                    onDismiss(); onOpenBookmarks()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.Share,
                                    stringResource(R.string.browser_share_page),
                                    enabled = shareEnabled,
                                ) {
                                    onDismiss(); onSharePage()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.Share,
                                    stringResource(R.string.browser_share_to_browser),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onShareToBrowser()
                                }
                            }
                            item {
                                PanelToggleRow(
                                    icon = Icons.Filled.DarkMode,
                                    label = stringResource(R.string.browser_dark_mode),
                                    checked = darkMode,
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onToggleDarkMode()
                                }
                            }
                            item {
                                PanelToggleRow(
                                    icon = Icons.Filled.DesktopWindows,
                                    label = stringResource(
                                        if (desktopSite) R.string.browser_mobile_site else R.string.browser_desktop_site,
                                    ),
                                    checked = desktopSite,
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onToggleDesktopSite()
                                }
                            }
                            item {
                                PanelToggleRow(
                                    icon = Icons.Filled.Code,
                                    label = stringResource(R.string.browser_enable_javascript),
                                    checked = javascriptEnabled,
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onToggleJavascript()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.StarBorder,
                                    stringResource(R.string.browser_add_bookmark),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onAddBookmark()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.AddToHomeScreen,
                                    stringResource(R.string.browser_add_to_shortcuts),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onAddToShortcuts()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.Bookmarks,
                                    stringResource(R.string.browser_bookmark_all_tabs),
                                    enabled = hasTabLinks,
                                ) {
                                    onDismiss(); onBookmarkAllTabs()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.AutoMirrored.Filled.MenuBook,
                                    stringResource(R.string.w14_reader_open),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onOpenReader()
                                }
                            }
                            item {
                                val hostLabel = remember(currentUrl) {
                                    runCatching { android.net.Uri.parse(currentUrl).host }
                                        .getOrNull()
                                        ?.takeIf { it.isNotBlank() }
                                        ?: "this website"
                                }
                                PanelToggleRow(
                                    icon = Icons.Filled.Menu,
                                    label = stringResource(R.string.browser_force_context_menu, hostLabel),
                                    checked = forceContextMenu,
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onToggleForceContextMenu()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.Shield, stringResource(R.string.browser_manage_adblock_filters)) {
                                    onDismiss(); onManageFilters()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.Tune, stringResource(R.string.site_settings_action)) {
                                    onDismiss(); onOpenSiteControls()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.Code, stringResource(R.string.usr_title)) {
                                    onDismiss(); onOpenUserscripts()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.Settings, stringResource(R.string.settings_title)) {
                                    onDismiss(); onOpenSettings()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.Info, stringResource(R.string.about_title)) {
                                    onDismiss(); onOpenAbout()
                                }
                            }
                            // Additional HyperDM live utilities
                            item {
                                PanelActionRow(
                                    Icons.Filled.Movie,
                                    stringResource(R.string.browser_video_overlay),
                                    enabled = currentUrl.isNotBlank(),
                                ) {
                                    onDismiss(); onOpenPlayer(currentUrl)
                                }
                            }
                            if (cloudflareFix.waiting) {
                                item {
                                    PanelActionRow(
                                        Icons.Filled.Security,
                                        stringResource(R.string.cf_fix_reloading_in, cloudflareFix.secondsRemaining),
                                        enabled = false,
                                    ) {}
                                }
                            } else if (cloudflareFix.giveUp) {
                                item {
                                    PanelActionRow(
                                        Icons.Filled.Security,
                                        stringResource(R.string.cf_fix_give_up),
                                        enabled = false,
                                    ) {}
                                }
                            } else if (cloudflareDetected) {
                                item {
                                    PanelActionRow(Icons.Filled.Security, stringResource(R.string.cf_fix_action)) {
                                        onDismiss(); onFixCloudflare()
                                    }
                                }
                            }
                            item {
                                PanelActionRow(
                                    if (selectedMuted) Icons.Filled.VolumeUp else Icons.Filled.VolumeOff,
                                    stringResource(if (selectedMuted) R.string.browser_unmute_tab else R.string.browser_mute_tab),
                                ) {
                                    onDismiss(); onToggleMute()
                                }
                            }
                            item {
                                PanelActionRow(
                                    Icons.Filled.History,
                                    stringResource(R.string.browser_recently_closed),
                                    enabled = hasRecentlyClosed,
                                ) {
                                    onDismiss(); onOpenRecentlyClosed()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.Schedule, stringResource(R.string.browser_scheduler)) {
                                    onDismiss(); onOpenScheduler()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.Security, stringResource(R.string.browser_site_protection)) {
                                    onDismiss(); onProtection()
                                }
                            }
                            item {
                                PanelActionRow(Icons.Filled.Fullscreen, stringResource(R.string.browser_fullscreen)) {
                                    onDismiss(); onToggleFullscreen()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 1DM+ style left-anchored 50%-width Tabs drawer (`06-tab-drawer`) opened from the
 * address-bar tab-count chip or the overflow header Grid icon.
 * Includes: hamburger + "Tabs" + search header, ordinal tab rows with active highlight
 * and close button, and a 5-icon bottom bar (Power / Back / Home / Forward / +).
 */
@Composable
internal fun BrowserTabsDrawer(
    visible: Boolean,
    tabs: List<TabEntry>,
    selectedTabId: String?,
    backEnabled: Boolean,
    forwardEnabled: Boolean,
    onDismiss: () -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onCloseAllTabs: () -> Unit,
    onBack: () -> Unit,
    onHome: () -> Unit,
    onForward: () -> Unit,
    onNewTab: () -> Unit,
    onOpenFullTabSwitcher: () -> Unit,
    mediaCounts: Map<String, Int> = emptyMap(),
) {
    if (visible) {
        BackHandler(onBack = onDismiss)
    }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val filteredTabs = remember(tabs, searchQuery, searchOpen) {
        if (!searchOpen || searchQuery.isBlank()) {
            tabs
        } else {
            val q = searchQuery.trim().lowercase()
            tabs.filter {
                it.title.lowercase().contains(q) || it.url.lowercase().contains(q)
            }
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.42f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
            AnimatedVisibility(
                visible = visible,
                enter = slideInHorizontally(initialOffsetX = { -it }),
                exit = slideOutHorizontally(targetOffsetX = { -it }),
                modifier = Modifier.align(Alignment.CenterStart),
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(0.50f)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 3.dp,
                    shadowElevation = 12.dp,
                ) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(
                                    WindowInsetsSides.Top + WindowInsetsSides.Bottom + WindowInsetsSides.Start,
                                ),
                            ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = { onDismiss(); onOpenFullTabSwitcher() },
                                modifier = Modifier.size(40.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Menu,
                                    contentDescription = stringResource(R.string.tabs_drawer_title),
                                )
                            }
                            Text(
                                text = stringResource(R.string.tabs_drawer_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            IconButton(
                                onClick = {
                                    searchOpen = !searchOpen
                                    if (!searchOpen) searchQuery = ""
                                },
                                modifier = Modifier.size(40.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Search,
                                    contentDescription = stringResource(R.string.tabs_search_hint),
                                )
                            }
                        }
                        if (searchOpen) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text(stringResource(R.string.tabs_search_hint)) },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        ) {
                            itemsIndexed(filteredTabs, key = { _, t -> t.tabId }) { index, tab ->
                                val active = tab.tabId == selectedTabId
                                val title = tab.title.ifBlank {
                                    tab.url.ifBlank { stringResource(R.string.browser_new_tab) }
                                }
                                val dismissState = rememberSwipeToDismissBoxState()
                                // Close only once the swipe animation has settled, so the row
                                // slides out smoothly instead of disappearing mid-gesture.
                                LaunchedEffect(dismissState.currentValue) {
                                    if (dismissState.currentValue != SwipeToDismissBoxValue.Settled) {
                                        onCloseTab(tab.tabId)
                                    }
                                }
                                SwipeToDismissBox(
                                    state = dismissState,
                                    modifier = Modifier.fillMaxWidth(),
                                    backgroundContent = {
                                        val swiping =
                                            dismissState.dismissDirection != SwipeToDismissBoxValue.Settled
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(
                                                    if (swiping) {
                                                        MaterialTheme.colorScheme.errorContainer
                                                    } else {
                                                        Color.Transparent
                                                    },
                                                )
                                                .padding(horizontal = 16.dp),
                                            contentAlignment = if (
                                                dismissState.dismissDirection ==
                                                SwipeToDismissBoxValue.StartToEnd
                                            ) {
                                                Alignment.CenterStart
                                            } else {
                                                Alignment.CenterEnd
                                            },
                                        ) {
                                            if (swiping) {
                                                Icon(
                                                    imageVector = Icons.Filled.Close,
                                                    contentDescription = stringResource(R.string.close),
                                                    modifier = Modifier.size(18.dp),
                                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                                )
                                            }
                                        }
                                    },
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(
                                                if (active) {
                                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                                } else {
                                                    Color.Transparent
                                                },
                                            )
                                            .clickable {
                                                onSelectTab(tab.tabId)
                                                onDismiss()
                                            }
                                            .padding(start = 10.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "${index + 1}.",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.width(24.dp),
                                        )
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (tab.url.isNotBlank()) {
                                                Text(
                                                    text = tab.url.removePrefix("https://").removePrefix("http://"),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        val mediaCount = mediaCounts[tab.tabId] ?: 0
                                        if (mediaCount > 0) {
                                            MediaCountPill(count = mediaCount)
                                            Spacer(Modifier.width(4.dp))
                                        }
                                        IconButton(
                                            onClick = { onCloseTab(tab.tabId) },
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(
                                                Icons.Filled.Close,
                                                contentDescription = stringResource(R.string.close),
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        // Bottom 5-icon bar: Power / Back / Home / Forward / +
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            HeaderIcon(
                                icon = Icons.Filled.PowerSettingsNew,
                                contentDescription = stringResource(R.string.tabs_close_all),
                                enabled = tabs.isNotEmpty(),
                                onClick = { onCloseAllTabs(); onDismiss() },
                            )
                            HeaderIcon(
                                icon = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.browser_back),
                                enabled = backEnabled,
                                onClick = { onBack(); onDismiss() },
                            )
                            HeaderIcon(
                                icon = Icons.Filled.Home,
                                contentDescription = stringResource(R.string.browser_home),
                                onClick = { onHome(); onDismiss() },
                            )
                            HeaderIcon(
                                icon = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = stringResource(R.string.browser_forward),
                                enabled = forwardEnabled,
                                onClick = { onForward(); onDismiss() },
                            )
                            HeaderIcon(
                                icon = Icons.Filled.Add,
                                contentDescription = stringResource(R.string.browser_new_tab),
                                onClick = { onNewTab(); onDismiss() },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Compact "N media ready" pill for a drawer row whose tab owns cached media.
 *
 * Only the count is rendered: the cache never exposes a URL, cookie or token, and the icon is
 * decorative because the number is already readable text.
 */
@Composable
private fun MediaCountPill(count: Int) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.extraSmall,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Download,
                contentDescription = null,
                modifier = Modifier.size(12.dp),
            )
            Spacer(Modifier.width(2.dp))
            Text(
                text = if (count > 99) "99+" else count.toString(),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HeaderIcon(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(36.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(20.dp),
            tint = if (enabled) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
            },
        )
    }
}

@Composable
private fun PanelActionRow(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = if (enabled) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
            },
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (enabled) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PanelToggleRow(
    icon: ImageVector,
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    badgeCount: Int = 0,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .clickable(enabled = enabled, onClick = onToggle)
            .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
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
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = if (enabled) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                },
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (enabled) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = Modifier.size(32.dp),
        )
    }
}
