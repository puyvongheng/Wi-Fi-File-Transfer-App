package com.koyshare.app.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build

data class WifiLinkInfo(
    val standardLabel: String,   // e.g. "Wi-Fi 6", "Wi-Fi 5", "Wi-Fi 7", "Hotspot / LAN"
    val linkSpeedMbps: Int,      // e.g. 1201
    val bandLabel: String,       // e.g. "5 GHz", "2.4 GHz", "6 GHz"
    val rssiDbm: Int,
    val isWifi: Boolean,
) {
    fun summaryLine(): String {
        val parts = ArrayList<String>(3)
        parts.add(standardLabel)
        if (linkSpeedMbps > 0) parts.add("$linkSpeedMbps Mbps")
        if (bandLabel.isNotBlank()) parts.add(bandLabel)
        return parts.joinToString(" • ")
    }
}

object WifiStatusHelper {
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
            val info = wm?.connectionInfo

            if (hasWifi && info != null && info.networkId != -1) {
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
                WifiLinkInfo(
                    standardLabel = standard,
                    linkSpeedMbps = speed,
                    bandLabel = band,
                    rssiDbm = info.rssi,
                    isWifi = true,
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
