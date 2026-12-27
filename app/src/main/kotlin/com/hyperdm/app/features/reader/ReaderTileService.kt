package com.hyperdm.app.features.reader

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.hyperdm.app.R

/**
 * Quick Settings tile "Read webpage aloud" (2.1.17).
 *
 * The tile is registered by the manifest entry delivered in the W14-08 handoff report:
 * `ReaderTileService` with `android.permission.BIND_QUICK_SETTINGS_TILE`, action
 * `android.service.quicksettings.action.QS_TILE` and the `TOGGLEABLE_TILE` / `ACTIVE_TILE`
 * meta-data. Clicking while reading stops playback; clicking otherwise reads the page the
 * browser last extracted (through [ReaderReadAloudHost]). When no session or page text is
 * available the tile stays inactive and the browser is not launched with any page data.
 */
class ReaderTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { toggleReadAloud() }
        } else {
            toggleReadAloud()
        }
    }

    private fun toggleReadAloud() {
        val session = ReaderReadAloudHost.session()
        if (session != null) {
            val state = session.state.value
            when (state.status) {
                TtsStatus.SPEAKING, TtsStatus.PAUSED, TtsStatus.PREPARING -> session.stopReading()
                else -> session.toggleReadAloud()
            }
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile: Tile = qsTile ?: return
        val state = ReaderReadAloudHost.session()?.state?.value
        val active = state?.status == TtsStatus.SPEAKING || state?.status == TtsStatus.PAUSED
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(
            if (active) R.string.w14_tile_read_aloud_active else R.string.w14_tile_read_aloud_label,
        )
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            tile.subtitle = getString(
                if (active) R.string.w14_tile_read_aloud_subtitle_active else R.string.w14_tile_read_aloud_subtitle_idle,
            )
        }
        tile.updateTile()
    }
}

/**
 * Session seam between the tile/notification and the browser's read-aloud controller.
 * MainActivity (or an app-scoped holder) installs a provider once; the tile never owns a TTS
 * engine itself, so releasing the activity does not leak a TextToSpeech instance.
 */
interface ReaderReadAloudSession {
    val state: kotlinx.coroutines.flow.StateFlow<TtsState>

    /** Starts reading the current page text, or pauses/restarts depending on state. */
    fun toggleReadAloud(): Boolean

    /** Stops and releases read-aloud resources. */
    fun stopReading(): Boolean
}

object ReaderReadAloudHost {
    @Volatile
    private var provider: (() -> ReaderReadAloudSession?)? = null

    fun install(provider: (() -> ReaderReadAloudSession?)?) {
        this.provider = provider
    }

    fun session(): ReaderReadAloudSession? = try {
        provider?.invoke()
    } catch (_: RuntimeException) {
        null
    }
}

/** Contract constants for the Captain-owned manifest/resource integration. */
object ReaderTileSpec {
    const val SERVICE_CLASS = "com.hyperdm.app.features.reader.ReaderTileService"
    const val SERVICE_PERMISSION = "android.permission.BIND_QUICK_SETTINGS_TILE"
    const val TILE_ACTION = "android.service.quicksettings.action.QS_TILE"
    const val META_TOGGLEABLE = "android.service.quicksettings.TOGGLEABLE_TILE"
    const val META_ACTIVE = "android.service.quicksettings.ACTIVE_TILE"
    // R fields are non-final under AGP 8+, so these are plain vals, not consts.
    val LABEL_RES = R.string.w14_tile_read_aloud_label
    val ICON_RES = R.drawable.ic_w14_tile_read_aloud

    /** Exact `<service>` element to add inside `<application>` in app/src/main/AndroidManifest.xml. */
    const val MANIFEST_SERVICE_SNIPPET: String = """
    <service
        android:name="com.hyperdm.app.features.reader.ReaderTileService"
        android:label="@string/w14_tile_read_aloud_label"
        android:icon="@drawable/ic_w14_tile_read_aloud"
        android:permission="android.permission.BIND_QUICK_SETTINGS_TILE"
        android:exported="true">
        <intent-filter>
            <action android:name="android.service.quicksettings.action.QS_TILE" />
        </intent-filter>
        <meta-data
            android:name="android.service.quicksettings.TOGGLEABLE_TILE"
            android:value="true" />
        <meta-data
            android:name="android.service.quicksettings.ACTIVE_TILE"
            android:value="true" />
    </service>
"""
}
