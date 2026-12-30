package com.koyshare.transfer

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.koyshare.notifications.TransferNotificationManager

/**
 * Foreground service keeping real-time voice/video calls and MediaProjection screen sharing alive.
 * Always declares only permitted Android 14+ foreground service types to avoid SecurityException
 * or MissingForegroundServiceTypeException crashes when answering a call.
 */
class CallForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val includeProjection = intent?.getBooleanExtra(EXTRA_PROJECTION, false) == true
        val notif = TransferNotificationManager(this).buildForegroundNotification(
            title = "KOY SHARE Call",
            content = if (includeProjection) "Live call & screen sharing active" else "Live voice/video call active",
            progressPct = -1,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                }
            }
            if (includeProjection) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            try {
                startForeground(NOTIFICATION_ID, notif, type)
            } catch (_: Throwable) {
                try {
                    startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } catch (_: Throwable) {
                    stopSelf()
                }
            }
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }
        return START_NOT_STICKY
    }

    companion object {
        const val ACTION_STOP = "com.koyshare.STOP_CALL_SERVICE"
        const val EXTRA_PROJECTION = "extra_projection"
        private const val NOTIFICATION_ID = 43

        fun start(context: Context, includeProjection: Boolean = false) {
            val intent = Intent(context, CallForegroundService::class.java).apply {
                putExtra(EXTRA_PROJECTION, includeProjection)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, CallForegroundService::class.java).apply { action = ACTION_STOP }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }
    }
}
