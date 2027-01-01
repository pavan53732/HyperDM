package com.hyperdm.app.browser

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.media3.datasource.DataSource
import com.hyperdm.app.R
import com.hyperdm.app.downloads.DownloadSheetContent
import com.hyperdm.app.downloads.PreviewSource
import com.hyperdm.downloads.sheet.DownloadSheetState

/**
 * Bottom overlays of the browser screen: the add-bookmark, bookmark-all-tabs and custom-DNS
 * dialogs plus the download sheet host.
 *
 * They live here so [BrowserScreen] stays a layout file. Each composable keeps the exact
 * behaviour, strings and test tags its call site had before the extraction.
 */

/** Add-bookmark dialog: saves the current tab and confirms with a toast. */
@Composable
fun BrowserAddBookmarkDialog(
    viewModel: BrowserViewModel,
    defaultTitle: String,
    url: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    AddBookmarkDialog(
        defaultTitle = defaultTitle,
        url = url,
        onDismiss = onDismiss,
        onSave = { folder ->
            viewModel.addBookmarkForCurrentTab(folder)
            onDismiss()
            Toast.makeText(
                context,
                R.string.browser_bookmark_saved,
                Toast.LENGTH_SHORT,
            ).show()
        },
    )
}

/** Bookmark-all-tabs dialog: saves every open tab and reports how many were written. */
@Composable
fun BrowserBookmarkAllTabsDialog(
    viewModel: BrowserViewModel,
    tabCount: Int,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    BookmarkAllTabsDialog(
        tabCount = tabCount,
        onDismiss = onDismiss,
        onAdd = { folder ->
            val saved = viewModel.bookmarkAllTabs(folder)
            onDismiss()
            if (saved > 0) {
                Toast.makeText(
                    context,
                    context.getString(R.string.browser_bookmarks_saved_count, saved),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        },
    )
}

/**
 * Custom-DNS dialog: persists the "disconnect on exit" choice through
 * [onDisconnectOnExitChange] and applies the resolver through the view model.
 */
@Composable
fun BrowserCustomDnsDialog(
    viewModel: BrowserViewModel,
    initialEnabled: Boolean,
    initialDisconnectOnExit: Boolean,
    onDismiss: () -> Unit,
    onDisconnectOnExitChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    CustomDnsDialog(
        initialEnabled = initialEnabled,
        initialDisconnectOnExit = initialDisconnectOnExit,
        onDismiss = onDismiss,
        onSave = { enabled, ipv4, ipv6, disconnect ->
            onDisconnectOnExitChange(disconnect)
            viewModel.saveCustomDns(enabled, ipv4, ipv6)
            onDismiss()
            Toast.makeText(
                context,
                R.string.dns_applies_on_restart,
                Toast.LENGTH_SHORT,
            ).show()
        },
    )
}

/**
 * Host for the native download sheet.
 *
 * [DownloadSheetContent] already owns its own modal sheet presentation, so this composable only
 * forwards the browser's state and callbacks; wrapping it in a second `ModalBottomSheet` would
 * stack two sheets and change the dismissal behaviour.
 */
@Composable
fun BrowserDownloadSheet(
    state: DownloadSheetState,
    revealed: Pair<String, String>?,
    onDismiss: () -> Unit,
    onSelectQuality: (videoId: String, qualityId: String) -> Unit,
    onDownloadNow: (videoId: String) -> Unit,
    onSaveForLater: (videoId: String) -> Unit,
    onOpenInEditor: (videoId: String, qualityId: String) -> Unit,
    onReveal: (videoId: String, qualityId: String) -> Unit,
    onCopy: (videoId: String, qualityId: String) -> Unit,
    onHideReveal: () -> Unit,
    previewSource: PreviewSource?,
    previewDataSourceFactory: DataSource.Factory?,
    showPageTitle: Boolean,
    captureControls: @Composable () -> Unit,
    captureEnabled: Boolean,
    onEnableCapture: () -> Unit,
    batchSelectedIds: Set<String>,
    onToggleBatch: (id: String) -> Unit,
    onConfirmBatch: () -> Unit,
    onClearBatch: () -> Unit,
    onResetSelection: () -> Unit,
) {
    DownloadSheetContent(
        state = state,
        saveForLaterSupported = true,
        revealed = revealed,
        onDismiss = onDismiss,
        onSelectQuality = onSelectQuality,
        onDownloadNow = onDownloadNow,
        onSaveForLater = onSaveForLater,
        onOpenInEditor = onOpenInEditor,
        onReveal = onReveal,
        onCopy = onCopy,
        onHideReveal = onHideReveal,
        previewSource = previewSource,
        previewDataSourceFactory = previewDataSourceFactory,
        showPageTitle = showPageTitle,
        captureControls = captureControls,
        captureEnabled = captureEnabled,
        onEnableCapture = onEnableCapture,
        batchSelectedIds = batchSelectedIds,
        onToggleBatch = onToggleBatch,
        onConfirmBatch = onConfirmBatch,
        onClearBatch = onClearBatch,
        onResetSelection = onResetSelection,
    )
}
