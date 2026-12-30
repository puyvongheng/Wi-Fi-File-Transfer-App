package com.koyshare.discovery

import android.content.Context
import android.os.Build
import com.koyshare.core.config.AppSettings
import com.koyshare.core.model.DiscoveredDevice
import com.koyshare.core.protocol.KspConstants
import com.koyshare.core.security.DeviceIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates Android NSD, UDP fallback, stale timeouts, and Wi-Fi reconnection recovery.
 */
class DiscoveryManager(
    context: Context,
    private val settings: AppSettings,
    private val identity: DeviceIdentity,
    private val tcpPortProvider: () -> Int,
    private val relayPortProvider: () -> Int = { 0 },
    private val onDeviceChanged: (DiscoveredDevice) -> Unit,
    private val onGossipPeer: ((JSONObject, String, Int) -> Unit)? = null,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val devices = ConcurrentHashMap<String, DiscoveredDevice>()
    private val relayRoutes = ConcurrentHashMap<String, Pair<String, Int>>()
    private val _discoveredDevices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<DiscoveredDevice>> = _discoveredDevices.asStateFlow()

    private val nsd = NsdDiscoveryService(
        context = appContext,
        localDeviceId = settings.deviceId,
        onDeviceFound = ::handleFound,
        onDeviceRemoved = ::handleRemoved,
    )
    private val udp = UdpDiscoveryFallback(
        context = appContext,
        localDeviceId = settings.deviceId,
        metadataProvider = ::buildBeaconJson,
        onDeviceFound = ::handleFound,
        onDeviceRemoved = ::handleRemoved,
        onGossipPeer = onGossipPeer,
    )
    private val networkMonitor = NetworkMonitor(
        context = appContext,
        onNetworkAvailable = { scope.launch { refreshNow() } },
        onNetworkLost = { /* Keep stale pruning graceful */ },
    )
    private var pruneJob: Job? = null
    private var running = false

    fun start() {
        if (running || !settings.autoDiscovery) return
        running = true
        nsd.start(
            deviceName = settings.deviceName,
            deviceType = settings.getDeviceType(),
            osVersion = Build.VERSION.RELEASE ?: "14",
            tcpPort = tcpPortProvider(),
            fingerprintPreview = identity.shortFingerprint,
        )
        udp.start(scope)
        networkMonitor.start()
        pruneJob = scope.launch {
            while (isActive && running) {
                delay(3_000L)
                val now = System.currentTimeMillis()
                devices.values.forEach { dev ->
                    if (dev.online && (now - dev.lastSeenMs) > KspConstants.DISCOVERY_STALE_TIMEOUT_MS) {
                        val offline = dev.copy(online = false)
                        devices[dev.id] = offline
                        onDeviceChanged(offline)
                    }
                }
                emitSnapshot()
            }
        }
    }

    fun refreshNow() {
        if (!running) return
        nsd.start(
            deviceName = settings.deviceName,
            deviceType = settings.getDeviceType(),
            osVersion = Build.VERSION.RELEASE ?: "14",
            tcpPort = tcpPortProvider(),
            fingerprintPreview = identity.shortFingerprint,
        )
        udp.sendProbe()
    }

    fun sendUnicastProbes(hosts: List<String>) {
        udp.sendUnicastProbes(hosts)
    }

    fun registerKnownPeer(device: DiscoveredDevice) {
        if (device.id.isBlank() || device.id == settings.deviceId) return
        val existing = devices[device.id]
        val merged = device.copy(
            trustStatus = existing?.trustStatus ?: device.trustStatus,
            storageFreeBytes = if (device.storageFreeBytes > 0) device.storageFreeBytes else existing?.storageFreeBytes ?: 0L,
            storageTotalBytes = if (device.storageTotalBytes > 0) device.storageTotalBytes else existing?.storageTotalBytes ?: 0L,
            online = true,
            lastSeenMs = System.currentTimeMillis(),
        )
        devices[merged.id] = merged
        if (merged.host.isNotBlank()) {
            udp.registerKnownPeer(merged.id, merged.host)
        }
        emitSnapshot()
    }

    fun hasOnlineHost(host: String): Boolean =
        devices.values.any { it.online && it.host == host }

    fun getGossipCandidates(): List<Pair<String, Int>> =
        udp.getGossipEndpoints()

    fun getDirectTarget(deviceId: String): Pair<String, Int>? {
        val dev = devices[deviceId] ?: return null
        if (!dev.online || dev.host.isBlank() || dev.source.startsWith("relay:")) return null
        return dev.host to (if (dev.port > 0) dev.port else KspConstants.DEFAULT_TCP_PORT)
    }

    fun getRelayRoute(deviceId: String): Pair<String, Int>? = relayRoutes[deviceId]

    fun isOnlineDirect(deviceId: String): Boolean {
        val dev = devices[deviceId] ?: return false
        return dev.online && !dev.source.startsWith("relay:")
    }

    fun registerRelayedPeer(device: DiscoveredDevice, bridgeHost: String, bridgeRport: Int) {
        if (device.id.isBlank() || device.id == settings.deviceId) return
        val existing = devices[device.id]
        if (existing != null && existing.online && !existing.source.startsWith("relay:")) return
        val merged = device.copy(
            trustStatus = existing?.trustStatus ?: device.trustStatus,
            storageFreeBytes = if (device.storageFreeBytes > 0) device.storageFreeBytes else existing?.storageFreeBytes ?: 0L,
            storageTotalBytes = if (device.storageTotalBytes > 0) device.storageTotalBytes else existing?.storageTotalBytes ?: 0L,
            online = true,
            lastSeenMs = System.currentTimeMillis(),
            source = "relay:$bridgeHost:$bridgeRport",
        )
        relayRoutes[merged.id] = bridgeHost to bridgeRport
        devices[merged.id] = merged
        onDeviceChanged(merged)
        emitSnapshot()
    }

    fun collectSubnetCandidates(extraKnownHosts: List<String> = emptyList()): List<String> {
        val localIps = HashSet<String>()
        val activePrivateIpv4s = ArrayList<String>()
        try {
            NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { iface ->
                if (iface.isUp && !iface.isLoopback) {
                    iface.inetAddresses?.toList()?.forEach { ia ->
                        if (ia is Inet4Address && !ia.isLoopbackAddress) {
                            val ip = ia.hostAddress.orEmpty()
                            if (ip.isNotBlank()) {
                                localIps.add(ip)
                                if (ia.isSiteLocalAddress) {
                                    activePrivateIpv4s.add(ip)
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        val result = LinkedHashSet<String>()
        fun addHost(h: String) {
            val clean = h.trim()
            if (clean.isBlank() || clean in localIps || clean.startsWith("127.") || ':' in clean) return
            result.add(clean)
        }
        extraKnownHosts.forEach { addHost(it) }
        val scannedPrefixes = HashSet<String>()
        for (ip in activePrivateIpv4s) {
            val parts = ip.split('.')
            if (parts.size == 4) {
                val prefix = "${parts[0]}.${parts[1]}.${parts[2]}"
                if (scannedPrefixes.add(prefix)) {
                    for (last in 1..254) {
                        addHost("$prefix.$last")
                    }
                }
            }
        }
        return result.toList()
    }

    fun stop() {
        if (!running) return
        running = false
        pruneJob?.cancel()
        networkMonitor.stop()
        udp.stop()
        nsd.stop()
    }

    private fun buildBeaconJson(): JSONObject {
        val (freeB, totalB) = settings.getStorageStats()
        // Only gossip directly reachable peers (never re-gossip relayed peers to prevent loops)
        val onlinePeers = devices.values.filter {
            it.online && it.host.isNotBlank() && !it.host.startsWith("127.") && ':' !in it.host && !it.source.startsWith("relay:")
        }
        val peerIps = onlinePeers.map { it.host }.distinct().take(16)
        val peerEndpoints = JSONArray()
        val seenHosts = HashSet<String>()
        for (p in onlinePeers) {
            if (seenHosts.add(p.host)) {
                peerEndpoints.put(
                    JSONObject().apply {
                        put("id", p.id)
                        put("name", p.name)
                        put("type", p.deviceType)
                        put("os", p.os)
                        put("osv", p.osVersion)
                        put("host", p.host)
                        put("port", if (p.port > 0) p.port else KspConstants.DEFAULT_TCP_PORT)
                        put("fp", p.fingerprintPreview)
                    },
                )
                if (peerEndpoints.length() >= 16) break
            }
        }
        return JSONObject().apply {
            put("v", 1)
            put("id", settings.deviceId)
            put("name", settings.deviceName)
            put("type", settings.getDeviceType())
            put("os", "android")
            put("osv", Build.VERSION.RELEASE ?: "14")
            put("port", tcpPortProvider())
            put("qport", 0)
            put("rport", relayPortProvider())
            put("fp", identity.shortFingerprint)
            put("caps", JSONArray(listOf("tcp", "tls13", "resume", "folder", "multidevice", "relay")))
            put("storage_free_bytes", freeB)
            put("storage_total_bytes", totalB)
            put("peers", JSONArray(peerIps))
            put("peer_endpoints", peerEndpoints)
            put("ts", System.currentTimeMillis())
        }
    }

    private fun handleFound(incoming: DiscoveredDevice) {
        if (incoming.id == settings.deviceId) return
        val existing = devices[incoming.id]
        val merged = incoming.copy(
            trustStatus = existing?.trustStatus ?: incoming.trustStatus,
            storageFreeBytes = if (incoming.storageFreeBytes > 0) incoming.storageFreeBytes else existing?.storageFreeBytes ?: 0L,
            storageTotalBytes = if (incoming.storageTotalBytes > 0) incoming.storageTotalBytes else existing?.storageTotalBytes ?: 0L,
            online = true,
            lastSeenMs = System.currentTimeMillis(),
        )
        relayRoutes.remove(merged.id) // Direct LAN supersedes relay
        devices[merged.id] = merged
        onDeviceChanged(merged)
        emitSnapshot()
    }

    private fun handleRemoved(deviceId: String) {
        val existing = devices[deviceId] ?: return
        val offline = existing.copy(online = false)
        devices[deviceId] = offline
        onDeviceChanged(offline)
        emitSnapshot()
    }

    private fun emitSnapshot() {
        _discoveredDevices.value = devices.values
            .sortedWith(compareByDescending<DiscoveredDevice> { it.online }.thenByDescending { it.lastSeenMs })
    }
}
