package com.hyperdm.app.features.mediaplayer

import android.content.Context

/** Immutable snapshot of persisted player preferences (2.12.2, 2.12.4–2.12.6). */
data class PlayerSettingsSnapshot(
    val speed: Float = 1f,
    val loop: Boolean = false,
    val aspectMode: AspectRatioMode = AspectRatioMode.FIT,
    val zoom: Float = 1f,
    val volumeBoost: Float = 1f,
    val rememberAcrossVideos: Boolean = true,
    val gesturesEnabled: Boolean = true,
    val doubleTapSeekSeconds: Int = 10,
    val touchHoldSpeed: Float = 2f,
    val holdAction: HoldAction = HoldAction.BOOST_SPEED,
    val matchRefreshRate: Boolean = false,
    val toolbarButtons: Set<String> = DEFAULT_TOOLBAR_BUTTONS,
    val subtitleEncoding: SubtitleEncoding = SubtitleEncoding.AUTO,
    val subtitleTextScale: Float = 1f,
    val subtitleTextColor: Int = 0xFFFFFFFF.toInt(),
    val subtitleBackgroundColor: Int = 0x80000000.toInt(),
    val subtitleBottomPaddingFraction: Float = 0.08f,
) {
    companion object {
        val DEFAULT_TOOLBAR_BUTTONS: Set<String> = setOf(
            "speed", "aspect", "loop", "subtitle", "eq", "pip", "rotate", "lock",
        )
        val ALL_TOOLBAR_BUTTONS: List<String> = listOf(
            "speed", "aspect", "loop", "subtitle", "eq", "pip", "rotate", "lock",
        )
    }
}

/** SharedPreferences persistence for player speed/loop/size/zoom/boost/gestures/subtitle style. */
class PlayerSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): PlayerSettingsSnapshot = PlayerSettingsSnapshot(
        speed = PlayerSettingsLogic.sanitizeSpeed(prefs.getFloat(KEY_SPEED, 1f)),
        loop = prefs.getBoolean(KEY_LOOP, false),
        aspectMode = AspectRatioMode.fromCode(prefs.getString(KEY_ASPECT, AspectRatioMode.FIT.code)),
        zoom = PlayerSettingsLogic.sanitizeZoom(prefs.getFloat(KEY_ZOOM, 1f)),
        volumeBoost = PlayerSettingsLogic.sanitizeVolumeBoost(prefs.getFloat(KEY_BOOST, 1f)),
        rememberAcrossVideos = prefs.getBoolean(KEY_REMEMBER, true),
        gesturesEnabled = prefs.getBoolean(KEY_GESTURES, true),
        doubleTapSeekSeconds = PlayerSettingsLogic.sanitizeDoubleTapSeekSeconds(prefs.getInt(KEY_DOUBLE_TAP, 10)),
        touchHoldSpeed = PlayerSettingsLogic.sanitizeTouchHoldSpeed(prefs.getFloat(KEY_HOLD_SPEED, 2f)),
        holdAction = if (prefs.getString(KEY_HOLD_ACTION, HoldAction.BOOST_SPEED.name) == HoldAction.FAST_SEEK.name) HoldAction.FAST_SEEK else HoldAction.BOOST_SPEED,
        matchRefreshRate = prefs.getBoolean(KEY_MATCH_REFRESH, false),
        toolbarButtons = prefs.getString(KEY_TOOLBAR, null)
            ?.split(',')?.filter { it.isNotBlank() }?.toSet()
            ?: PlayerSettingsSnapshot.DEFAULT_TOOLBAR_BUTTONS,
        subtitleEncoding = SubtitleEncoding.fromName(prefs.getString(KEY_SUB_ENCODING, null)),
        subtitleTextScale = prefs.getFloat(KEY_SUB_SCALE, 1f).coerceIn(0.5f, 2.5f),
        subtitleTextColor = prefs.getInt(KEY_SUB_TEXT_COLOR, 0xFFFFFFFF.toInt()),
        subtitleBackgroundColor = prefs.getInt(KEY_SUB_BG_COLOR, 0x80000000.toInt()),
        subtitleBottomPaddingFraction = prefs.getFloat(KEY_SUB_BOTTOM, 0.08f).coerceIn(0f, 0.35f),
    )

    fun save(snapshot: PlayerSettingsSnapshot) {
        prefs.edit()
            .putFloat(KEY_SPEED, snapshot.speed)
            .putBoolean(KEY_LOOP, snapshot.loop)
            .putString(KEY_ASPECT, snapshot.aspectMode.code)
            .putFloat(KEY_ZOOM, snapshot.zoom)
            .putFloat(KEY_BOOST, snapshot.volumeBoost)
            .putBoolean(KEY_REMEMBER, snapshot.rememberAcrossVideos)
            .putBoolean(KEY_GESTURES, snapshot.gesturesEnabled)
            .putInt(KEY_DOUBLE_TAP, snapshot.doubleTapSeekSeconds)
            .putFloat(KEY_HOLD_SPEED, snapshot.touchHoldSpeed)
            .putString(KEY_HOLD_ACTION, snapshot.holdAction.name)
            .putBoolean(KEY_MATCH_REFRESH, snapshot.matchRefreshRate)
            .putString(KEY_TOOLBAR, snapshot.toolbarButtons.joinToString(","))
            .putString(KEY_SUB_ENCODING, snapshot.subtitleEncoding.name)
            .putFloat(KEY_SUB_SCALE, snapshot.subtitleTextScale)
            .putInt(KEY_SUB_TEXT_COLOR, snapshot.subtitleTextColor)
            .putInt(KEY_SUB_BG_COLOR, snapshot.subtitleBackgroundColor)
            .putFloat(KEY_SUB_BOTTOM, snapshot.subtitleBottomPaddingFraction)
            .apply()
    }

    fun subtitleOffsetMs(): Long = prefs.getLong(KEY_SUB_OFFSET, 0L)
    fun setSubtitleOffsetMs(value: Long) { prefs.edit().putLong(KEY_SUB_OFFSET, value).apply() }

    private companion object {
        const val PREFS_NAME = "wave9_player_settings"
        const val KEY_SPEED = "speed"
        const val KEY_LOOP = "loop"
        const val KEY_ASPECT = "aspect"
        const val KEY_ZOOM = "zoom"
        const val KEY_BOOST = "volume_boost"
        const val KEY_REMEMBER = "remember_across_videos"
        const val KEY_GESTURES = "gestures_enabled"
        const val KEY_DOUBLE_TAP = "double_tap_sec"
        const val KEY_HOLD_SPEED = "hold_speed"
        const val KEY_HOLD_ACTION = "hold_action"
        const val KEY_MATCH_REFRESH = "match_refresh_rate"
        const val KEY_TOOLBAR = "toolbar_buttons"
        const val KEY_SUB_ENCODING = "sub_encoding"
        const val KEY_SUB_SCALE = "sub_scale"
        const val KEY_SUB_TEXT_COLOR = "sub_text_color"
        const val KEY_SUB_BG_COLOR = "sub_bg_color"
        const val KEY_SUB_BOTTOM = "sub_bottom"
        const val KEY_SUB_OFFSET = "sub_offset_ms"
    }
}
