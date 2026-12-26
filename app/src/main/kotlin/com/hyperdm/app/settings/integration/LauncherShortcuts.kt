package com.hyperdm.app.settings.integration

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import com.hyperdm.app.MainActivity
import com.hyperdm.app.R
import com.hyperdm.app.downloads.DownloadForegroundService

/**
 * Android 7.1+ dynamic launcher shortcuts (2.23.7, 2.23.8).
 *
 * Uses the ShortcutManager API directly (minSdk 26) so no `res/xml/shortcuts.xml` is required
 * and the "disable shortcuts" preference can clear or restore them immediately. The Download
 * shortcut uses the exact action/extras already handled by `MainActivity.handleOpenDestinationIntent`.
 */
object LauncherShortcutSync {

    private const val ID_NEW_DOWNLOAD = "w10_shortcut_new_download"
    private const val ID_DOWNLOADS = "w10_shortcut_downloads"
    private const val ID_BROWSER = "w10_shortcut_browser"

    fun newDownloadShortcutInfo(context: Context): ShortcutInfo =
        ShortcutInfo.Builder(context, ID_NEW_DOWNLOAD)
            .setShortLabel(context.getString(R.string.w10_shortcut_new_download_short))
            .setLongLabel(context.getString(R.string.w10_shortcut_new_download_long))
            .setIcon(Icon.createWithResource(context, R.drawable.ic_w10_tile_link))
            .setIntent(
                Intent(context, QuickDownloadActivity::class.java).apply {
                    action = "com.hyperdm.app.action.QUICK_DOWNLOAD"
                },
            )
            .build()

    fun sync(context: Context) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        runCatching {
            if (!IntegrationPreferences.shortcutsEnabled(context)) {
                manager.removeDynamicShortcuts(listOf(ID_NEW_DOWNLOAD, ID_DOWNLOADS, ID_BROWSER))
                return
            }
            val downloads = ShortcutInfo.Builder(context, ID_DOWNLOADS)
                .setShortLabel(context.getString(R.string.w10_tile_downloads))
                .setLongLabel(context.getString(R.string.w10_shortcut_downloads_long))
                .setIcon(Icon.createWithResource(context, R.drawable.ic_w10_tile_download))
                .setIntent(
                    Intent(context, MainActivity::class.java).apply {
                        action = DownloadForegroundService.ACTION_OPEN_DOWNLOADS
                        putExtra(
                            DownloadForegroundService.EXTRA_OPEN_DESTINATION,
                            DownloadForegroundService.DESTINATION_DOWNLOADS,
                        )
                    },
                )
                .build()
            val browser = ShortcutInfo.Builder(context, ID_BROWSER)
                .setShortLabel(context.getString(R.string.w10_tile_browser))
                .setLongLabel(context.getString(R.string.w10_shortcut_browser_long))
                .setIcon(Icon.createWithResource(context, R.drawable.ic_w10_tile_browser))
                .setIntent(
                    Intent(context, MainActivity::class.java).apply {
                        action = Intent.ACTION_MAIN
                        addCategory(Intent.CATEGORY_LAUNCHER)
                    },
                )
                .build()
            manager.setDynamicShortcuts(listOf(newDownloadShortcutInfo(context), downloads, browser))
        }
    }

    fun requestPinNewDownload(context: Context): Boolean {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return false
        if (!manager.isRequestPinShortcutSupported) return false
        return runCatching {
            manager.requestPinShortcut(newDownloadShortcutInfo(context), null)
        }.getOrDefault(false)
    }
}
