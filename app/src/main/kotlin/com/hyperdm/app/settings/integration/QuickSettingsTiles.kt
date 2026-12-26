package com.hyperdm.app.settings.integration

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import com.hyperdm.app.MainActivity
import com.hyperdm.app.R
import com.hyperdm.app.downloads.DownloadForegroundService

/** Shared launch mechanics for API 24+ Quick Settings tiles (minSdk is 26). */
internal object TileLaunch {
    fun collapseAndLaunch(service: TileService, intent: Intent) {
        val pending = PendingIntent.getActivity(
            service,
            intent.action.hashCode(),
            intent.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            service.startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            service.startActivityAndCollapse(intent)
        }
    }

    fun refreshAppearance(service: TileService, label: String, iconRes: Int, description: String) {
        val tile: Tile = service.qsTile ?: return
        tile.label = label
        tile.icon = Icon.createWithResource(service, iconRes)
        tile.contentDescription = description
        tile.state = Tile.STATE_ACTIVE
        tile.updateTile()
    }
}

@RequiresApi(Build.VERSION_CODES.N)
class DownloadsTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        TileLaunch.refreshAppearance(
            this,
            getString(R.string.w10_tile_downloads),
            R.drawable.ic_w10_tile_download,
            getString(R.string.w10_tile_downloads_desc),
        )
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MainActivity::class.java).apply {
            action = DownloadForegroundService.ACTION_OPEN_DOWNLOADS
            putExtra(
                DownloadForegroundService.EXTRA_OPEN_DESTINATION,
                DownloadForegroundService.DESTINATION_DOWNLOADS,
            )
        }
        TileLaunch.collapseAndLaunch(this, intent)
    }
}

@RequiresApi(Build.VERSION_CODES.N)
class QuickDownloadTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        TileLaunch.refreshAppearance(
            this,
            getString(R.string.w10_tile_quick_download),
            R.drawable.ic_w10_tile_link,
            getString(R.string.w10_tile_quick_download_desc),
        )
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, QuickDownloadActivity::class.java).apply {
            action = "com.hyperdm.app.action.QUICK_DOWNLOAD"
        }
        TileLaunch.collapseAndLaunch(this, intent)
    }
}

@RequiresApi(Build.VERSION_CODES.N)
class BrowserTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        TileLaunch.refreshAppearance(
            this,
            getString(R.string.w10_tile_browser),
            R.drawable.ic_w10_tile_browser,
            getString(R.string.w10_tile_browser_desc),
        )
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        TileLaunch.collapseAndLaunch(this, intent)
    }
}
