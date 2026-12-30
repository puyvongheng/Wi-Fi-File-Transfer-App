package com.koyshare.app.util

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import com.koyshare.app.MainActivity

/**
 * Publishes an active Android MediaSession + Notification.MediaStyle notification
 * so MP3, Voice Note, and Video playback appear on the Android Lock Screen & Notification Shade.
 */
object KoyMediaNotificationHelper {
    private const val CHANNEL_ID = "koy_media_playback"
    private const val NOTIFICATION_ID = 47899

    @Volatile
    private var mediaSession: MediaSession? = null

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Media Playback",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Lock screen controls for KOY SHARE audio, voice & video playback"
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    setSound(null, null)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    fun updatePlayback(
        context: Context,
        title: String,
        subtitle: String,
        isPlaying: Boolean,
        positionMs: Long = 0L,
        durationMs: Long = 0L,
    ) {
        try {
            val appCtx = context.applicationContext
            ensureChannel(appCtx)
            val session = mediaSession ?: MediaSession(appCtx, "KoyShareMedia").also {
                it.isActive = true
                mediaSession = it
            }
            session.isActive = true

            val meta = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title.ifBlank { "KOY SHARE Media" })
                .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle.ifBlank { "KOY SHARE" })
                .apply {
                    if (durationMs > 0L) putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
                }
                .build()
            session.setMetadata(meta)

            val state = PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or
                        PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_STOP,
                )
                .setState(
                    if (isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    positionMs.coerceAtLeast(0L),
                    if (isPlaying) 1.0f else 0.0f,
                )
                .build()
            session.setPlaybackState(state)

            val launchIntent = Intent(appCtx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                appCtx,
                0,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(appCtx, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(appCtx)
            }

            val notification = builder
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(title.ifBlank { "KOY SHARE Media" })
                .setContentText(subtitle.ifBlank { if (isPlaying) "Playing" else "Paused" })
                .setContentIntent(pendingIntent)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(isPlaying)
                .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken))
                .build()

            val nm = appCtx.getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIFICATION_ID, notification)
        } catch (_: Exception) {
        }
    }

    fun clear(context: Context) {
        try {
            val nm = context.applicationContext.getSystemService(NotificationManager::class.java)
            nm?.cancel(NOTIFICATION_ID)
            mediaSession?.isActive = false
            mediaSession?.release()
            mediaSession = null
        } catch (_: Exception) {
        }
    }
}
