package com.hyperdm.app.features.mediaplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.widget.Toast
import androidx.core.app.RemoteInput
import com.hyperdm.app.R

/**
 * Background playback notification + lockscreen/PiP transport controls (2.12.3) using the
 * platform [MediaSession] (no extra library or manifest service required to show controls).
 */
class PlayerNotificationHelper(
    private val context: Context,
    private val onCommand: (String) -> Unit,
) {
    val mediaSession: MediaSession = MediaSession(context, "HyperDMOverlayPlayer")
    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    private var receiverRegistered = false
    private var released = false

    private val commandReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_TOGGLE -> onCommand(CMD_TOGGLE)
                ACTION_REWIND -> onCommand(CMD_REWIND)
                ACTION_FORWARD -> onCommand(CMD_FORWARD)
                ACTION_CLOSE -> onCommand(CMD_CLOSE)
            }
        }
    }

    init {
        mediaSession.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { onCommand(CMD_PLAY) }
            override fun onPause() { onCommand(CMD_PAUSE) }
            override fun onStop() { onCommand(CMD_PAUSE) }
            override fun onSeekTo(pos: Long) { onCommand(CMD_SEEK_PREFIX + pos) }
            override fun onFastForward() { onCommand(CMD_FORWARD) }
            override fun onRewind() { onCommand(CMD_REWIND) }
        })
        mediaSession.isActive = true
        runCatching { registerReceiver() }
        createChannel()
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_TOGGLE)
            addAction(ACTION_REWIND)
            addAction(ACTION_FORWARD)
            addAction(ACTION_CLOSE)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(commandReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(commandReceiver, filter)
        }
        receiverRegistered = true
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.wave9_player_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { setShowBadge(false) }
            notificationManager?.createNotificationChannel(channel)
        }
    }

    private fun broadcastPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(action).setPackage(context.packageName)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun contentPendingIntent(): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.apply { addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP) }
            ?: return null
        return PendingIntent.getActivity(
            context,
            900,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun update(isPlaying: Boolean, positionMs: Long, speed: Float, title: String, showNotification: Boolean) {
        if (released) return
        runCatching {
            val state = if (isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
            val playbackState = PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO or
                        PlaybackState.ACTION_REWIND or PlaybackState.ACTION_FAST_FORWARD or
                        PlaybackState.ACTION_STOP,
                )
                .setState(state, positionMs.coerceAtLeast(0L), if (isPlaying) speed else 0f)
                .build()
            mediaSession.setPlaybackState(playbackState)
            mediaSession.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, context.getString(R.string.app_name))
                    .build(),
            )

            if (showNotification) showNotificationInternal(isPlaying)
            else notificationManager?.cancel(NOTIFICATION_ID)
        }
    }

    private fun showNotificationInternal(isPlaying: Boolean) {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        val rewindPi = broadcastPendingIntent(ACTION_REWIND, 901)
        val togglePi = broadcastPendingIntent(ACTION_TOGGLE, 902)
        val forwardPi = broadcastPendingIntent(ACTION_FORWARD, 903)

        builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(context.getString(R.string.app_name))
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(Notification.Action.Builder(Icon.createWithResource(context, android.R.drawable.ic_media_rew), "Rewind", rewindPi).build())
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(context, if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play),
                    context.getString(if (isPlaying) R.string.player_pause else R.string.player_play),
                    togglePi,
                ).build(),
            )
            .addAction(Notification.Action.Builder(Icon.createWithResource(context, android.R.drawable.ic_media_ff), "Forward", forwardPi).build())

        val style = Notification.MediaStyle().setMediaSession(mediaSession.sessionToken)
        if (Build.VERSION.SDK_INT >= 21) {
            style.setShowActionsInCompactView(0, 1, 2)
        }
        builder.setStyle(style)
        contentPendingIntent()?.let(builder::setContentIntent)

        notificationManager?.notify(NOTIFICATION_ID, builder.build())
    }

    fun buildPipActions(): List<android.app.RemoteAction> {
        fun remote(iconRes: Int, label: String, action: String, code: Int) = android.app.RemoteAction(
            Icon.createWithResource(context, iconRes),
            label,
            label,
            broadcastPendingIntent(action, code),
        )
        return listOf(
            remote(android.R.drawable.ic_media_rew, context.getString(R.string.wave9_player_rewind_short), ACTION_REWIND, 901),
            remote(
                if (mediaSession.controller?.playbackState?.state == PlaybackState.STATE_PLAYING) android.R.drawable.ic_media_pause
                else android.R.drawable.ic_media_play,
                context.getString(if (mediaSession.controller?.playbackState?.state == PlaybackState.STATE_PLAYING) R.string.player_pause else R.string.player_play),
                ACTION_TOGGLE,
                902,
            ),
            remote(android.R.drawable.ic_media_ff, context.getString(R.string.wave9_player_forward_short), ACTION_FORWARD, 903),
        )
    }

    fun release() {
        if (released) return
        released = true
        runCatching { notificationManager?.cancel(NOTIFICATION_ID) }
        runCatching { mediaSession.isActive = false; mediaSession.release() }
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(commandReceiver) }
            receiverRegistered = false
        }
    }

    companion object {
        const val CHANNEL_ID = "wave9_player_controls"
        const val NOTIFICATION_ID = 90421

        const val ACTION_TOGGLE = "com.hyperdm.app.wave9.player.TOGGLE"
        const val ACTION_REWIND = "com.hyperdm.app.wave9.player.REWIND"
        const val ACTION_FORWARD = "com.hyperdm.app.wave9.player.FORWARD"
        const val ACTION_CLOSE = "com.hyperdm.app.wave9.player.CLOSE"

        const val CMD_TOGGLE = "toggle"
        const val CMD_PLAY = "play"
        const val CMD_PAUSE = "pause"
        const val CMD_REWIND = "rewind"
        const val CMD_FORWARD = "forward"
        const val CMD_CLOSE = "close"
        const val CMD_SEEK_PREFIX = "seek:"
    }
}
