package com.koyshare.transfer

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.koyshare.notifications.TransferNotificationManager

/**
 * Keeps Android file transfers alive in the background with a user-visible notification.
 */
class TransferForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val notifMgr = TransferNotificationManager(this)
        val notification = notifMgr.buildForegroundNotification(
            title = "KOY SHARE",
            content = "Local network file transfer active",
            progressPct = -1,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                TransferNotificationManager.FOREGROUND_SERVICE_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(TransferNotificationManager.FOREGROUND_SERVICE_NOTIFICATION_ID, notification)
        }
        return START_STICKY
    }

    companion object {
        const val ACTION_STOP = "com.koyshare.STOP_TRANSFER_SERVICE"

        fun start(context: Context) {
            val intent = Intent(context, TransferForegroundService::class.java)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, TransferForegroundService::class.java).apply { action = ACTION_STOP }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }
    }
}
