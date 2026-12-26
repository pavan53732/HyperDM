package com.hyperdm.app.features.mediaplayer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.data
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Thin wrapper around an [ExoPlayer] with the state the overlay UI renders. Audio focus is
 * handled by [ExoPlayer.setAudioAttributes] with the movie content type, so background audio
 * and other apps duck/fade correctly.
 *
 * Preferences (speed, loop, aspect, subtitle scale) are read once from [PlayerSettingsStore] on
 * construction and written back whenever the overlay changes them. The media session is published
 * through [PlayerNotificationHelper] so playback survives backgrounding and PiP.
 */
class VideoPlaybackController(context: Context) {

    private val appContext = context.applicationContext
    private val store = PlayerSettingsStore(appContext)

    private val _settings = MutableStateFlow(store.load())
    val settings: StateFlow<PlayerSettingsSnapshot> = _settings.asStateFlow()

    val player: ExoPlayer = ExoPlayer.Builder(appContext).build().apply {
        setAudioAttributes(
            AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .setUsage(C.USAGE_MEDIA)
                .build(),
            true,
        )
    }

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _buffering = MutableStateFlow(false)
    val buffering: StateFlow<Boolean> = _buffering.asStateFlow()

    private val _hasSubtitle = MutableStateFlow(false)
    val hasSubtitle: StateFlow<Boolean> = _hasSubtitle.asStateFlow()

    /**
     * A string resource id describing the failure, never the raw [PlaybackException.message].
     * That message can embed the media URL including its signed query string, so it must not
     * reach the UI, a log, or a crash reporter.
     */
    private val _errorRes = MutableStateFlow<Int?>(null)
    val errorRes: StateFlow<Int?> = _errorRes.asStateFlow()

    /** Invoked when the transport controls ask to close the overlay (notification action). */
    var onCloseRequest: (() -> Unit)? = null

    private val notification = PlayerNotificationHelper(appContext) { command ->
        handleTransportCommand(command)
    }

    /** Title shown on the media notification. Deliberately the host label, never the raw URL. */
    private var notificationTitle: String = ""
    private var currentUri: String? = null
    private var subtitleCacheFile: File? = null

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _isPlaying.value = isPlaying
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                _buffering.value = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    _durationMs.value = player.duration.takeIf { it > 0 } ?: 0L
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                _errorRes.value = PlayerErrorMapping.messageResForErrorCode(error.errorCode)
            }
        })
        applySettings(_settings.value)
    }

    private fun handleTransportCommand(command: String) {
        when {
            command == PlayerNotificationHelper.CMD_TOGGLE -> togglePlayPause()
            command == PlayerNotificationHelper.CMD_REWIND -> seekBy(-10_000L)
            command == PlayerNotificationHelper.CMD_FORWARD -> seekBy(10_000L)
            command == PlayerNotificationHelper.CMD_CLOSE -> onCloseRequest?.invoke()
            command.startsWith(PlayerNotificationHelper.CMD_SEEK_PREFIX) -> {
                command.removePrefix(PlayerNotificationHelper.CMD_SEEK_PREFIX).toLongOrNull()?.let { seekTo(it) }
            }
        }
    }

    /** Loads [uri] and starts playback. */
    fun play(uri: String) {
        currentUri = uri
        _errorRes.value = null
        clearSubtitleCacheFile()
        _hasSubtitle.value = false
        notificationTitle = runCatching { java.net.URI(uri).host }.getOrNull().orEmpty()
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        player.play()
    }

    /**
     * Attaches converted WebVTT subtitle text to the currently playing item while preserving
     * position and play/pause state. The temp file lives in cacheDir and is removed on replace
     * or release.
     */
    fun attachSubtitle(webVtt: String): Boolean {
        val uri = currentUri ?: return false
        return runCatching {
            clearSubtitleCacheFile()
            val subFile = File.createTempFile("hyperdm-sub-", ".vtt", appContext.cacheDir)
            subFile.writeText(webVtt, Charsets.UTF_8)
            subtitleCacheFile = subFile

            val resumePos = player.currentPosition.coerceAtLeast(0L)
            val resumePlaying = player.playWhenReady
            val subtitleConfig = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(subFile))
                .setMimeType(MimeTypes.TEXT_VTT)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            val item = MediaItem.Builder()
                .setUri(uri)
                .setSubtitleConfigurations(listOf(subtitleConfig))
                .build()
            player.setMediaItem(item, resumePos)
            player.prepare()
            player.playWhenReady = resumePlaying
            _hasSubtitle.value = true
            true
        }.getOrDefault(false)
    }

    /** Removes any attached external subtitle track, preserving playback position and state. */
    fun clearSubtitle() {
        val uri = currentUri ?: return
        clearSubtitleCacheFile()
        if (!_hasSubtitle.value) return
        val resumePos = player.currentPosition.coerceAtLeast(0L)
        val resumePlaying = player.playWhenReady
        player.setMediaItem(MediaItem.fromUri(uri), resumePos)
        player.prepare()
        player.playWhenReady = resumePlaying
        _hasSubtitle.value = false
    }

    private fun clearSubtitleCacheFile() {
        subtitleCacheFile?.delete()
        subtitleCacheFile = null
    }

    fun togglePlayPause() {
        if (player.isPlaying) player.pause() else player.play()
    }

    fun seekTo(positionMs: Long) {
        player.seekTo(PlayerSettingsLogic.clampSeekMs(positionMs, player.duration))
    }

    /** Relative seek in milliseconds, clamped to the media bounds. */
    fun seekBy(deltaMs: Long) {
        seekTo(player.currentPosition + deltaMs)
    }

    /** Copies the player's live position into [positionMs] for the UI. */
    fun updatePositionFromUi() {
        _positionMs.value = player.currentPosition
    }

    /** Cycles to the next persisted speed and applies it immediately. */
    fun cycleSpeed() = updateSettings { it.copy(speed = PlayerSettingsLogic.nextSpeed(it.speed)) }

    fun toggleLoop() = updateSettings { it.copy(loop = !it.loop) }

    fun cycleAspect() {
        val order = PlayerSettingsLogic.ASPECT_CYCLE
        updateSettings { current ->
            val next = order[(order.indexOf(current.aspectMode) + 1).mod(order.size)]
            current.copy(aspectMode = next)
        }
    }

    fun setSubtitleScale(scale: Float) =
        updateSettings { it.copy(subtitleTextScale = scale.coerceIn(0.5f, 2.5f)) }

    private fun updateSettings(transform: (PlayerSettingsSnapshot) -> PlayerSettingsSnapshot) {
        val updated = transform(_settings.value)
        _settings.value = updated
        store.save(updated)
        applySettings(updated)
    }

    private fun applySettings(snapshot: PlayerSettingsSnapshot) {
        runCatching { player.setPlaybackSpeed(PlayerSettingsLogic.sanitizeSpeed(snapshot.speed)) }
        runCatching { player.repeatMode = PlayerSettingsLogic.repeatModeFor(snapshot.loop) }
    }

    /** Pushes the current transport state to the lockscreen/notification media session. */
    fun syncNotification() {
        notification.update(
            isPlaying = player.isPlaying,
            positionMs = player.currentPosition,
            speed = _settings.value.speed,
            title = notificationTitle,
            showNotification = true,
        )
    }

    fun release() {
        clearSubtitleCacheFile()
        runCatching { notification.release() }
        player.release()
    }
}

/**
 * Full-screen overlay video player: video surface, gesture layer (double-tap seek, left/right
 * vertical brightness/volume drags, horizontal scrub), external subtitle picker (via
 * [SubtitleFileLoader] + [SubtitleCodec]), picture-in-picture entry (via [PlayerPip]), speed,
 * loop, aspect ratio, screen lock, orientation lock, and lockscreen media controls.
 */
@Composable
fun OverlayVideoPlayer(
    uri: String,
    controller: VideoPlaybackController,
    onClose: () -> Unit,
) {
    val isPlaying by controller.isPlaying.collectAsStateWithLifecycle()
    val positionMs by controller.positionMs.collectAsStateWithLifecycle()
    val durationMs by controller.durationMs.collectAsStateWithLifecycle()
    val buffering by controller.buffering.collectAsStateWithLifecycle()
    val errorRes by controller.errorRes.collectAsStateWithLifecycle()
    val settings by controller.settings.collectAsStateWithLifecycle()
    val hasSubtitle by controller.hasSubtitle.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    var positionJob by remember { mutableStateOf<Job?>(null) }
    var dragPositionMs by remember { mutableStateOf<Float?>(null) }
    var controlsLocked by remember { mutableStateOf(false) }
    var orientationLocked by remember { mutableStateOf(false) }
    var showOverflow by remember { mutableStateOf(false) }
    var keepAliveInPip by remember { mutableStateOf(false) }
    var playerView by remember { mutableStateOf<PlayerView?>(null) }

    // Transient HUD indicator shown while dragging brightness, volume, or seeking.
    var gestureHudText by remember { mutableStateOf<String?>(null) }
    var dragStartBrightness by remember { mutableFloatStateOf(0.5f) }
    var dragStartVolumeFraction by remember { mutableFloatStateOf(0.5f) }
    var dragVerticalTotal by remember { mutableFloatStateOf(0f) }
    var dragHorizontalTotal by remember { mutableFloatStateOf(0f) }
    var dragStartSeekMs by remember { mutableLongStateOf(0L) }

    val subtitleLoadedMsg = stringResource(R.string.wave9_player_subtitle_loaded)
    val subtitleFailedMsg = stringResource(R.string.wave9_player_subtitle_failed)
    val pipUnsupportedMsg = stringResource(R.string.wave9_player_pip_unsupported)
    val seekBackLabel = stringResource(R.string.wave9_player_seek_back)
    val seekForwardLabel = stringResource(R.string.wave9_player_seek_forward)

    val subtitlePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { pickedUri: Uri? ->
        if (pickedUri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val conversion = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = context.contentResolver.openInputStream(pickedUri)?.use { it.readBytes() }
                        ?: return@runCatching null
                    val hint = pickedUri.lastPathSegment ?: "subtitle.vtt"
                    SubtitleFileLoader.toWebVtt(bytes, hint, settings.subtitleEncoding)
                }.getOrNull()
            }
            val attached = conversion?.let { controller.attachSubtitle(it.webVtt) } == true
            Toast.makeText(
                context,
                if (attached) subtitleLoadedMsg else subtitleFailedMsg,
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    LaunchedEffect(uri) {
        controller.play(uri)
    }

    LaunchedEffect(isPlaying) {
        positionJob?.cancel()
        if (isPlaying) {
            positionJob = scope.launch {
                while (true) {
                    controller.updatePositionFromUi()
                    controller.syncNotification()
                    delay(500)
                }
            }
        }
    }

    LaunchedEffect(controller) {
        controller.onCloseRequest = onClose
    }

    DisposableEffect(Unit) {
        onDispose {
            positionJob?.cancel()
            controller.onCloseRequest = null
        }
    }

    // Releasing a player that is still driving a live picture-in-picture window leaves a blank
    // PiP surface, so release is deferred while PiP is active.
    DisposableEffect(controller, activity) {
        onDispose {
            if (keepAliveInPip || activity?.isInPictureInPictureMode == true) {
                controllerDeferredRelease(controller, activity)
            } else {
                controller.release()
            }
        }
    }

    // Aspect ratio and subtitle text scale are view-level properties in Media3.
    LaunchedEffect(settings.aspectMode, playerView) {
        playerView?.resizeMode = settings.aspectMode.resizeMode
    }
    LaunchedEffect(settings.subtitleTextScale, playerView) {
        playerView?.subtitleView?.setFractionalTextSize(
            (0.0533f * settings.subtitleTextScale).coerceIn(0.02f, 0.14f),
        )
    }

    // Orientation lock is applied to the host activity; reset on dispose.
    LaunchedEffect(orientationLocked) {
        activity?.requestedOrientation = if (orientationLocked) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    DisposableEffect(Unit) {
        onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }

    val sliderValue = dragPositionMs ?: positionMs.toFloat()
    val sliderMax = maxOf(durationMs, 1L).toFloat()
    val aspectLabel = when (settings.aspectMode) {
        AspectRatioMode.FILL -> stringResource(R.string.wave9_player_aspect_fill)
        AspectRatioMode.ZOOM -> stringResource(R.string.wave9_player_aspect_zoom)
        AspectRatioMode.FIXED_16_9 -> "16:9"
        AspectRatioMode.FIXED_4_3 -> "4:3"
        AspectRatioMode.FIT -> stringResource(R.string.wave9_player_aspect_fit)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = controller.player
                    useController = false
                    resizeMode = settings.aspectMode.resizeMode
                    playerView = this
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        // Gesture layer sits outside AndroidView bounds so PlayerView never competes for touches.
        if (!controlsLocked && settings.gesturesEnabled) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(settings.gesturesEnabled, settings.doubleTapSeekSeconds) {
                        detectTapGestures(
                            onDoubleTap = { offset ->
                                val width = size.width.coerceAtLeast(1)
                                val fraction = offset.x / width.toFloat()
                                val deltaMs = PlayerGestureMath.doubleTapSeekDeltaMs(
                                    tapFraction = fraction,
                                    seekSeconds = settings.doubleTapSeekSeconds,
                                    gesturesEnabled = settings.gesturesEnabled,
                                )
                                if (deltaMs != 0L) {
                                    controller.seekBy(deltaMs)
                                    controller.updatePositionFromUi()
                                    val secs = kotlin.math.abs(deltaMs / 1000L)
                                    gestureHudText = if (deltaMs < 0) "$seekBackLabel ${secs}s" else "$seekForwardLabel ${secs}s"
                                    scope.launch {
                                        delay(700)
                                        gestureHudText = null
                                    }
                                }
                            },
                        )
                    }
                    .pointerInput(settings.gesturesEnabled, durationMs) {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                dragHorizontalTotal = 0f
                                dragStartSeekMs = controller.player.currentPosition.coerceAtLeast(0L)
                            },
                            onHorizontalDrag = { _, dragAmount ->
                                dragHorizontalTotal += dragAmount
                                val target = PlayerGestureMath.seekTargetAfterDrag(
                                    startPositionMs = dragStartSeekMs,
                                    dragDxTotal = dragHorizontalTotal,
                                    durationMs = controller.player.duration.takeIf { it > 0 } ?: durationMs,
                                    gesturesEnabled = settings.gesturesEnabled,
                                )
                                dragPositionMs = target.toFloat()
                                gestureHudText = formatTime(target)
                            },
                            onDragEnd = {
                                dragPositionMs?.let { controller.seekTo(it.toLong()) }
                                dragPositionMs = null
                                gestureHudText = null
                            },
                            onDragCancel = {
                                dragPositionMs = null
                                gestureHudText = null
                            },
                        )
                    }
                    .pointerInput(settings.gesturesEnabled, activity, audioManager) {
                        var isLeftSide = true
                        detectVerticalDragGestures(
                            onDragStart = { offset ->
                                dragVerticalTotal = 0f
                                isLeftSide = (offset.x / size.width.coerceAtLeast(1).toFloat()) < 0.5f
                                if (isLeftSide) {
                                    val current = activity?.window?.attributes?.screenBrightness ?: 0.5f
                                    dragStartBrightness = if (current in 0.02f..1f) current else 0.5f
                                } else {
                                    val maxVol = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 1
                                    val curVol = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
                                    dragStartVolumeFraction = curVol.toFloat() / maxVol.coerceAtLeast(1).toFloat()
                                }
                            },
                            onVerticalDrag = { _, dragAmount ->
                                dragVerticalTotal += dragAmount
                                if (isLeftSide) {
                                    val next = PlayerGestureMath.brightnessAfterDrag(
                                        startBrightness = dragStartBrightness,
                                        dragDyTotal = dragVerticalTotal,
                                        gesturesEnabled = settings.gesturesEnabled,
                                    )
                                    activity?.window?.let { win ->
                                        val attrs = win.attributes
                                        attrs.screenBrightness = next
                                        win.attributes = attrs
                                    }
                                    gestureHudText = "${(next * 100).toInt()}%"
                                } else {
                                    val next = PlayerGestureMath.volumeFractionAfterDrag(
                                        startFraction = dragStartVolumeFraction,
                                        dragDyTotal = dragVerticalTotal,
                                        gesturesEnabled = settings.gesturesEnabled,
                                    )
                                    audioManager?.let { am ->
                                        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                        val targetIdx = kotlin.math.round(next * maxVol).toInt().coerceIn(0, maxVol)
                                        am.setStreamVolume(AudioManager.STREAM_MUSIC, targetIdx, 0)
                                    }
                                    gestureHudText = "${(next * 100).toInt()}%"
                                }
                            },
                            onDragEnd = { gestureHudText = null },
                            onDragCancel = { gestureHudText = null },
                        )
                    },
            ) {
                if (gestureHudText != null) {
                    Text(
                        text = gestureHudText.orEmpty(),
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .background(Color(0xAA000000))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(Color(0x99000000))
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(R.string.player_close),
                    tint = Color.White,
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = formatSpeed(settings.speed),
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
            )
        }

        if (buffering) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = Color.White,
            )
        }

        // Error text is always a fixed resource string: the Media3 exception message can carry
        // the media URL, so it is never surfaced.
        errorRes?.let { res ->
            Text(
                text = stringResource(res),
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(16.dp),
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0x99000000))
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Slider(
                value = sliderValue,
                onValueChange = { if (!controlsLocked) dragPositionMs = it },
                onValueChangeFinished = {
                    dragPositionMs?.let { controller.seekTo(it.toLong()) }
                    dragPositionMs = null
                },
                valueRange = 0f..sliderMax,
                enabled = !controlsLocked,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { controller.togglePlayPause() }, enabled = !controlsLocked) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(
                            if (isPlaying) R.string.player_pause else R.string.player_play,
                        ),
                        tint = Color.White,
                    )
                }
                Text(
                    text = formatTime(positionMs),
                    color = Color.White,
                    style = MaterialTheme.typography.data,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = formatTime(durationMs),
                    color = Color.White,
                    style = MaterialTheme.typography.data,
                )
                Spacer(Modifier.weight(1f))
                Box {
                    IconButton(
                        onClick = { showOverflow = true },
                        modifier = Modifier,
                    ) {
                        Text(
                            text = "\u22EE",
                            color = Color.White,
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                    DropdownMenu(expanded = showOverflow, onDismissRequest = { showOverflow = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.wave9_player_speed) + " · " + formatSpeed(settings.speed)) },
                            onClick = { controller.cycleSpeed(); showOverflow = false },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(R.string.wave9_player_loop) +
                                        if (settings.loop) " \u2713" else "",
                                )
                            },
                            onClick = { controller.toggleLoop(); showOverflow = false },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.wave9_player_aspect) + " · " + aspectLabel) },
                            onClick = { controller.cycleAspect(); showOverflow = false },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.wave9_player_subtitle_pick)) },
                            onClick = {
                                showOverflow = false
                                subtitlePicker.launch(arrayOf("*/*"))
                            },
                        )
                        if (hasSubtitle) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_player_subtitle_off)) },
                                onClick = { controller.clearSubtitle(); showOverflow = false },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.wave9_player_pip)) },
                            onClick = {
                                showOverflow = false
                                val entered = activity != null && PlayerPip.enter(
                                    activity = activity,
                                    width = controller.player.videoSize.width,
                                    height = controller.player.videoSize.height,
                                )
                                if (entered) {
                                    keepAliveInPip = true
                                } else {
                                    Toast.makeText(context, pipUnsupportedMsg, Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(
                                        if (orientationLocked) R.string.wave9_player_rotate_auto
                                        else R.string.wave9_player_rotate,
                                    ),
                                )
                            },
                            onClick = { orientationLocked = !orientationLocked; showOverflow = false },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(
                                        if (controlsLocked) R.string.wave9_player_unlock
                                        else R.string.wave9_player_lock,
                                    ),
                                )
                            },
                            onClick = { controlsLocked = !controlsLocked; showOverflow = false },
                        )
                    }
                }
            }
        }

        // Full-surface tap catcher while locked so an accidental touch cannot pause or seek.
        if (controlsLocked) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures { controlsLocked = false }
                    },
            )
        }
    }
}

/**
 * Defers player release while a picture-in-picture window is still on screen.
 *
 * The composable owning the player may leave composition once PiP takes over, so release is
 * attached to the activity's ON_DESTROY — when the PiP window is definitively finished.
 */
private fun controllerDeferredRelease(controller: VideoPlaybackController, activity: Activity?) {
    val lifecycle = (activity as? LifecycleOwner)?.lifecycle
    if (lifecycle == null) {
        controller.release()
        return
    }
    val observer = object : LifecycleEventObserver {
        override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
            if (event == Lifecycle.Event.ON_DESTROY) {
                source.lifecycle.removeObserver(this)
                controller.release()
            }
        }
    }
    lifecycle.addObserver(observer)
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

private fun formatSpeed(speed: Float): String =
    if (kotlin.math.abs(speed - speed.toInt()) < 0.001f) "${speed.toInt()}x" else "${speed}x"

private fun formatTime(ms: Long): String {
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}
