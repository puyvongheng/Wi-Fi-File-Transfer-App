package com.koyshare.core.model

enum class TrustStatus(val wire: String) {
    UNKNOWN("unknown"),
    TRUSTED("trusted"),
    BLOCKED("blocked");

    companion object {
        fun fromWire(value: String): TrustStatus =
            entries.firstOrNull { it.wire == value } ?: UNKNOWN
    }
}

enum class TransferStatus(val wire: String) {
    QUEUED("queued"),
    AWAITING_APPROVAL("awaiting_approval"),
    CONNECTING("connecting"),
    TRANSFERRING("transferring"),
    PAUSED("paused"),
    VERIFYING("verifying"),
    COMPLETED("completed"),
    FAILED("failed"),
    CANCELLED("cancelled"),
    REJECTED("rejected");

    companion object {
        fun fromWire(value: String): TransferStatus =
            entries.firstOrNull { it.wire == value } ?: QUEUED
    }
}

data class DiscoveredDevice(
    val id: String,
    val name: String,
    val deviceType: String = "unknown",
    val os: String = "unknown",
    val osVersion: String = "",
    val host: String,
    val port: Int,
    val quicPort: Int = 0,
    val fingerprintPreview: String = "",
    val lastSeenMs: Long = System.currentTimeMillis(),
    val online: Boolean = true,
    val trustStatus: TrustStatus = TrustStatus.UNKNOWN,
    val storageFreeBytes: Long = 0L,
    val storageTotalBytes: Long = 0L,
    val source: String = "nsd",
)

data class TransferProgressEvent(
    val transferId: String,
    val status: TransferStatus,
    val fileName: String,
    val fileSize: Long,
    val transferredBytes: Long,
    val progress: Double,
    val speedBytesPerSec: Double,
    val etaSeconds: Double,
    val deviceId: String,
    val direction: String,
    val errorMessage: String = "",
)

data class IncomingTransferRequest(
    val transferId: String,
    val senderId: String,
    val senderName: String,
    val senderFingerprint: String,
    val displayName: String,
    val totalSize: Long,
    val itemCount: Int,
    val isFolder: Boolean,
    val onDecision: (accepted: Boolean, trust: Boolean, block: Boolean) -> Unit,
)

object FormatUtils {
    fun formatBytes(numBytes: Long): String {
        var value = numBytes.toDouble().coerceAtLeast(0.0)
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        for (unit in units) {
            if (value < 1024.0 || unit == "TB") {
                return if (unit == "B") "${value.toLong()} B" else "%.1f %s".format(value, unit)
            }
            value /= 1024.0
        }
        return "0 B"
    }

    fun formatSpeed(bytesPerSec: Double): String = "${formatBytes(bytesPerSec.toLong())}/s"

    fun formatEta(seconds: Double): String {
        if (seconds <= 0 || seconds.isNaN() || seconds.isInfinite()) return "--"
        val s = seconds.toInt()
        if (s < 60) return "${s}s"
        val m = s / 60
        val rem = s % 60
        if (m < 60) return "${m}m ${rem}s"
        val h = m / 60
        return "${h}h ${m % 60}m"
    }

    fun formatDuration(seconds: Double): String {
        if (seconds <= 0.0 || seconds.isNaN() || seconds.isInfinite()) return "0.1s"
        if (seconds < 60.0) return "%.1fs".format(java.util.Locale.US, seconds.coerceAtLeast(0.1))
        val total = seconds.toInt()
        val m = total / 60
        val rem = total % 60
        if (m < 60) return "%dm %ds".format(java.util.Locale.US, m, rem)
        val h = m / 60
        return "%dh %dm".format(java.util.Locale.US, h, m % 60)
    }
}
