package com.koyshare.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.koyshare.core.model.FormatUtils
import com.koyshare.core.model.TransferProgressEvent
import com.koyshare.core.model.TransferStatus

/**
 * Manages Android notification channels, ongoing foreground transfer notifications,
 * completion/failure alerts, and incoming transfer approval alerts.
 */
class TransferNotificationManager(private val context: Context) {
    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        ensureChannels()
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val progressChannel = NotificationChannel(
                CHANNEL_PROGRESS,
                "Active Transfers",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Real-time progress for ongoing KOY SHARE file transfers"
                setShowBadge(false)
            }
            val alertsChannel = NotificationChannel(
                CHANNEL_ALERTS,
                "Transfer Alerts",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Notifications for completed, failed, or incoming file transfers"
            }
            val bgChannel = NotificationChannel(
                CHANNEL_BACKGROUND,
                "Background Receiving",
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = "Keeps KOY SHARE ready to receive files while minimized or screen is off"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            manager.createNotificationChannel(progressChannel)
            manager.createNotificationChannel(alertsChannel)
            manager.createNotificationChannel(bgChannel)
        }
    }

    fun buildForegroundNotification(
        title: String,
        content: String,
        progressPct: Int = -1,
        cancelIntent: PendingIntent? = null,
    ): Notification {
        val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (progressPct in 0..100) {
            builder.setProgress(100, progressPct, false)
        } else {
            builder.setProgress(0, 0, true)
        }
        if (cancelIntent != null) {
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelIntent)
        }
        return builder.build()
    }

    fun buildBackgroundReadyNotification(
        openIntent: PendingIntent,
        stopIntent: PendingIntent,
    ): Notification {
        return NotificationCompat.Builder(context, CHANNEL_BACKGROUND)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("KOY SHARE Ready")
            .setContentText("Listening for files & messages on local network")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .build()
    }

    fun updateTransferProgress(event: TransferProgressEvent, enabled: Boolean) {
        if (!enabled) return
        val nid = notificationIdFor(event.transferId)
        val pct = event.progress.toInt().coerceIn(0, 100)
        when (event.status) {
            TransferStatus.TRANSFERRING, TransferStatus.CONNECTING, TransferStatus.AWAITING_APPROVAL -> {
                val verb = if (event.direction == "outgoing") "Sending" else "Receiving"
                val speed = FormatUtils.formatSpeed(event.speedBytesPerSec)
                val eta = FormatUtils.formatEta(event.etaSeconds)
                val text = "${FormatUtils.formatBytes(event.transferredBytes)} / ${FormatUtils.formatBytes(event.fileSize)} • $pct% • $speed • ETA $eta"
                val cancelBroadcast = Intent(ACTION_CANCEL_TRANSFER).apply {
                    setPackage(context.packageName)
                    putExtra(EXTRA_TRANSFER_ID, event.transferId)
                }
                val cancelPending = PendingIntent.getBroadcast(
                    context,
                    nid,
                    cancelBroadcast,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val notif = buildForegroundNotification("$verb ${event.fileName}", text, pct, cancelPending)
                notifySafe(nid, notif)
            }
            TransferStatus.COMPLETED -> {
                manager.cancel(nid)
                val verb = if (event.direction == "outgoing") "Sent" else "Received"
                notifyAlert(nid + 10000, "$verb successfully", "${event.fileName} (${FormatUtils.formatBytes(event.fileSize)})")
            }
            TransferStatus.FAILED, TransferStatus.REJECTED -> {
                manager.cancel(nid)
                notifyAlert(nid + 10000, "Transfer ${event.status.wire}", "${event.fileName}: ${event.errorMessage}")
            }
            TransferStatus.CANCELLED -> {
                manager.cancel(nid)
                notifyAlert(nid + 10000, "Transfer cancelled", event.fileName)
            }
            else -> Unit
        }
    }

    fun notifyIncomingRequest(transferId: String, senderName: String, displayName: String, totalSize: Long) {
        notifyAlert(
            notificationIdFor(transferId) + 20000,
            "Incoming from $senderName",
            "$displayName (${FormatUtils.formatBytes(totalSize)}) — open KOY SHARE to respond",
        )
    }

    private fun notifyAlert(id: Int, title: String, content: String) {
        val notif = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(content)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        notifySafe(id, notif)
    }

    private fun notifySafe(id: Int, notification: Notification) {
        try {
            manager.notify(id, notification)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS denied on Android 13+
        }
    }

    private fun notificationIdFor(transferId: String): Int =
        1000 + (transferId.hashCode() and 0x7FFF)

    companion object {
        const val CHANNEL_PROGRESS = "koy_share_progress"
        const val CHANNEL_ALERTS = "koy_share_alerts"
        const val CHANNEL_BACKGROUND = "koy_share_background"
        const val FOREGROUND_SERVICE_NOTIFICATION_ID = 42
        const val BACKGROUND_SERVICE_NOTIFICATION_ID = 47899
        const val ACTION_CANCEL_TRANSFER = "com.koyshare.ACTION_CANCEL_TRANSFER"
        const val EXTRA_TRANSFER_ID = "transfer_id"
    }
}
