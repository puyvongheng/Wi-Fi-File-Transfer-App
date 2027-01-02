package com.koyshare.app.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build

data class WifiLinkInfo(
    val standardLabel: String,   // e.g. "Wi-Fi 6", "Wi-Fi 5", "Wi-Fi 7", "Hotspot / LAN"
    val linkSpeedMbps: Int,      // e.g. 1201
    val bandLabel: String,       // e.g. "5 GHz", "2.4 GHz", "6 GHz"
    val rssiDbm: Int,
    val isWifi: Boolean,
    val ssid: String = "",
) {
    fun summaryLine(): String {
        val parts = ArrayList<String>(4)
        if (ssid.isNotBlank()) parts.add(ssid)
        parts.add(standardLabel)
        if (bandLabel.isNotBlank()) parts.add(bandLabel)
        if (linkSpeedMbps > 0) parts.add("$linkSpeedMbps Mbps")
        return parts.joinToString(" • ")
    }
}

object WifiStatusHelper {
    private fun cleanSsid(raw: String?): String {
        val s = raw.orEmpty().trim().removeSurrounding("\"").trim()
        return if (
            s.isBlank() ||
            s.equals("<unknown ssid>", ignoreCase = true) ||
            s.equals("0x", ignoreCase = true)
        ) {
            ""
        } else {
            s
        }
    }

    fun readTotalNetworkBytes(): Pair<Long, Long> {
        val tx = TrafficStats.getTotalTxBytes()
        val rx = TrafficStats.getTotalRxBytes()
        val safeTx = if (tx == TrafficStats.UNSUPPORTED.toLong() || tx < 0L) 0L else tx
        val safeRx = if (rx == TrafficStats.UNSUPPORTED.toLong() || rx < 0L) 0L else rx
        return safeTx to safeRx
    }

    @Suppress("DEPRECATION")
    fun readCurrentWifiInfo(context: Context): WifiLinkInfo {
        return try {
            val appCtx = context.applicationContext
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val activeNet = cm?.activeNetwork
            val caps = if (activeNet != null) cm.getNetworkCapabilities(activeNet) else null
            val hasWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            val hasEth = caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true

            val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val capsInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                caps?.transportInfo as? WifiInfo
            } else {
                null
            }
            val info = capsInfo ?: wm?.connectionInfo

            if (hasWifi && info != null) {
                val standard = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    when (info.wifiStandard) {
                        8 -> "Wi-Fi 7" // ScanResult.WIFI_STANDARD_11BE
                        ScanResult.WIFI_STANDARD_11AX -> "Wi-Fi 6"
                        ScanResult.WIFI_STANDARD_11AC -> "Wi-Fi 5"
                        ScanResult.WIFI_STANDARD_11N -> "Wi-Fi 4"
                        ScanResult.WIFI_STANDARD_LEGACY -> "Wi-Fi (Legacy)"
                        else -> "Wi-Fi"
                    }
                } else {
                    if (info.linkSpeed >= 433) "Wi-Fi 5" else "Wi-Fi 4"
                }
                val freq = info.frequency
                val band = when {
                    freq >= 5925 -> "6 GHz"
                    freq >= 4900 -> "5 GHz"
                    freq >= 2400 -> "2.4 GHz"
                    else -> ""
                }
                val speed = info.linkSpeed.coerceAtLeast(0)
                val ssid = cleanSsid(info.ssid).ifBlank { cleanSsid(wm?.connectionInfo?.ssid) }
                WifiLinkInfo(
                    standardLabel = standard,
                    linkSpeedMbps = speed,
                    bandLabel = band,
                    rssiDbm = info.rssi,
                    isWifi = true,
                    ssid = ssid,
                )
            } else if (hasEth) {
                WifiLinkInfo("Ethernet / USB LAN", 0, "Wired", 0, false)
            } else {
                WifiLinkInfo("Hotspot / Local LAN", 0, "", 0, false)
            }
        } catch (_: Exception) {
            WifiLinkInfo("Local LAN", 0, "", 0, false)
        }
    }
}
