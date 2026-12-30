package com.koyshare.core.config

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.util.UUID

/**
 * Persistent SharedPreferences-backed configuration for KOY SHARE Android.
 */
class AppSettings(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("koy_share_prefs", Context.MODE_PRIVATE)

    val deviceId: String
        get() {
            var id = prefs.getString("device_id", null)
            if (id.isNullOrBlank()) {
                id = stableAndroidDeviceId()
                prefs.edit().putString("device_id", id).apply()
            }
            return id
        }

    private fun stableAndroidDeviceId(): String {
        return try {
            val androidId = Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
            if (androidId.isNullOrBlank() || androidId == "9774d56d682e549c") {
                UUID.randomUUID().toString()
            } else {
                val hash = MessageDigest.getInstance("SHA-256")
                    .digest("KOYSHARE-ANDROID-V1:$androidId".toByteArray(Charsets.UTF_8))
                val bytes = hash.copyOf(16)
                bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x50).toByte() // UUID v5
                bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte() // RFC 4122 variant
                val hex = bytes.joinToString("") { "%02x".format(it) }
                "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20, 32)}"
            }
        } catch (_: Exception) {
            UUID.randomUUID().toString()
        }
    }

    var deviceName: String
        get() = prefs.getString("device_name", defaultDeviceName()) ?: defaultDeviceName()
        set(value) = prefs.edit().putString("device_name", value.ifBlank { defaultDeviceName() }.take(48)).apply()

    var userBio: String
        get() = prefs.getString("user_bio", "") ?: ""
        set(value) = prefs.edit().putString("user_bio", value.trim().take(160)).apply()

    var themeMode: String
        get() = prefs.getString("theme_mode", "dark") ?: "dark"
        set(value) = prefs.edit().putString("theme_mode", value).apply()

    var autoDiscovery: Boolean
        get() = prefs.getBoolean("auto_discovery", true)
        set(value) = prefs.edit().putBoolean("auto_discovery", value).apply()

    var autoAcceptTrusted: Boolean
        get() = prefs.getBoolean("auto_accept_trusted", true)
        set(value) = prefs.edit().putBoolean("auto_accept_trusted", value).apply()

    var askBeforeReceiving: Boolean
        get() = prefs.getBoolean("ask_before_receiving", true)
        set(value) = prefs.edit().putBoolean("ask_before_receiving", value).apply()

    var verifySha256: Boolean
        get() = prefs.getBoolean("verify_sha256", true)
        set(value) = prefs.edit().putBoolean("verify_sha256", value).apply()

    var notificationsEnabled: Boolean
        get() = prefs.getBoolean("notifications_enabled", true)
        set(value) = prefs.edit().putBoolean("notifications_enabled", value).apply()

    var keepAliveInBackground: Boolean
        get() = prefs.getBoolean("keep_alive_in_background", true)
        set(value) = prefs.edit().putBoolean("keep_alive_in_background", value).apply()

    var maxSimultaneousTransfers: Int
        get() = prefs.getInt("max_simultaneous_transfers", 3).coerceIn(1, 8)
        set(value) = prefs.edit().putInt("max_simultaneous_transfers", value.coerceIn(1, 8)).apply()

    var downloadTreeUri: String
        get() = prefs.getString("download_tree_uri", "") ?: ""
        set(value) = prefs.edit().putString("download_tree_uri", value).apply()

    var language: String
        get() = prefs.getString("language", "en") ?: "en"
        set(value) = prefs.edit().putString("language", value).apply()

    var networkMode: String
        get() = prefs.getString("network_mode", "local") ?: "local"
        set(value) = prefs.edit().putString("network_mode", if (value == "online") "online" else "local").apply()

    var callQualityMode: String
        get() = prefs.getString("call_quality_mode", "auto") ?: "auto"
        set(value) = prefs.edit().putString("call_quality_mode", value).apply()

    var preferUdpMedia: Boolean
        get() = prefs.getBoolean("prefer_udp_media", true)
        set(value) = prefs.edit().putBoolean("prefer_udp_media", value).apply()

    var udpMediaPort: Int
        get() = prefs.getInt("udp_media_port", 47892).coerceIn(1024, 65535)
        set(value) = prefs.edit().putInt("udp_media_port", value.coerceIn(1024, 65535)).apply()

    var remotePeersJson: String
        get() = prefs.getString("remote_peers_json", "[]") ?: "[]"
        set(value) = prefs.edit().putString("remote_peers_json", value).apply()

    data class RemotePeerEntry(val host: String, val port: Int, val name: String)

    fun getRemotePeers(): List<RemotePeerEntry> {
        return try {
            val arr = JSONArray(remotePeersJson)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val host = obj.optString("host").trim()
                    val port = obj.optInt("port", 47890)
                    val name = obj.optString("name", host)
                    if (host.isNotBlank()) add(RemotePeerEntry(host, port, name))
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addRemotePeer(host: String, port: Int, name: String) {
        val clean = host.trim()
        if (clean.isBlank()) return
        val existing = getRemotePeers().filterNot { it.host == clean && it.port == port }
        val updated = listOf(RemotePeerEntry(clean, port, name.ifBlank { clean })) + existing
        val arr = JSONArray()
        updated.forEach {
            arr.put(JSONObject().put("host", it.host).put("port", it.port).put("name", it.name))
        }
        remotePeersJson = arr.toString()
    }

    fun removeRemotePeer(host: String, port: Int) {
        val updated = getRemotePeers().filterNot { it.host == host && it.port == port }
        val arr = JSONArray()
        updated.forEach {
            arr.put(JSONObject().put("host", it.host).put("port", it.port).put("name", it.name))
        }
        remotePeersJson = arr.toString()
    }

    fun getReachableAddresses(tcpPort: Int): List<Pair<String, String>> {
        val out = mutableListOf<Triple<Int, String, String>>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val n = iface.name.lowercase()
                for (addr in iface.inetAddresses) {
                    if (addr !is Inet4Address || addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                    val ip = addr.hostAddress ?: continue
                    val parts = ip.split(".").mapNotNull { it.toIntOrNull() }
                    val isCgnat = parts.size == 4 && parts[0] == 100 && parts[1] in 64..127
                    val isVpn = isCgnat || listOf("tun", "wg", "tailscale", "zt", "vpn", "ppp").any { n.contains(it) }
                    val (rank, label) = when {
                        isVpn -> 0 to "Overlay VPN (${iface.name})"
                        addr.isSiteLocalAddress -> 1 to "Local LAN (${iface.name})"
                        else -> 2 to "Public IP (${iface.name})"
                    }
                    out.add(Triple(rank, label, "$ip:$tcpPort"))
                }
            }
        } catch (_: Exception) {
        }
        return out.sortedWith(compareBy({ it.first }, { it.second })).map { it.second to it.third }
    }

    fun getDeviceType(): String {
        val sw = android.content.res.Resources.getSystem().configuration.smallestScreenWidthDp
        return if (sw >= 600) "tablet" else "phone"
    }

    fun getStorageStats(): Pair<Long, Long> {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            stat.availableBytes to stat.totalBytes
        } catch (_: Exception) {
            0L to 0L
        }
    }

    private fun defaultDeviceName(): String {
        val mfg = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }
        val model = Build.MODEL.orEmpty()
        return "$mfg $model".trim().ifBlank { "Android Device" }.take(48)
    }
}
