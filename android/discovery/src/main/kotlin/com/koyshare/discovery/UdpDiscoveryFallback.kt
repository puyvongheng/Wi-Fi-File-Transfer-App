package com.koyshare.discovery

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.koyshare.core.model.DiscoveredDevice
import com.koyshare.core.protocol.BeaconType
import com.koyshare.core.protocol.KspConstants
import com.koyshare.core.protocol.KspProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * UDP multicast (239.255.77.88) + broadcast fallback discovery.
 * Acquires WifiManager.MulticastLock while active so Android receives multicast beacons.
 */
class UdpDiscoveryFallback(
    private val context: Context,
    private val localDeviceId: String,
    private val metadataProvider: () -> JSONObject,
    private val onDeviceFound: (DiscoveredDevice) -> Unit,
    private val onDeviceRemoved: (String) -> Unit,
    private val onGossipPeer: ((JSONObject, String, Int) -> Unit)? = null,
) {
    private var socket: MulticastSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var listenJob: Job? = null
    private var announceJob: Job? = null
    private var running = false
    private val knownPeerAddrs = ConcurrentHashMap<String, InetSocketAddress>()
    private val gossipProbedHosts = ConcurrentHashMap<String, Long>()
    private val gossipEndpoints = ConcurrentHashMap<String, Int>()

    fun start(scope: CoroutineScope) {
        if (running) return
        running = true
        acquireMulticastLock()

        listenJob = scope.launch(Dispatchers.IO) {
            try {
                val sock = MulticastSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(KspConstants.DEFAULT_UDP_PORT))
                }
                socket = sock
                val groupAddr = InetAddress.getByName(KspConstants.DISCOVERY_MULTICAST_IPV4)
                val groupSockAddr = InetSocketAddress(groupAddr, KspConstants.DEFAULT_UDP_PORT)
                var joinedAny = false
                try {
                    NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { iface ->
                        if (iface.isUp && !iface.isLoopback && iface.supportsMulticast()) {
                            val hasIpv4 = iface.inetAddresses.toList().any { it is Inet4Address && !it.isLoopbackAddress }
                            if (hasIpv4) {
                                try {
                                    sock.joinGroup(groupSockAddr, iface)
                                    joinedAny = true
                                } catch (_: Exception) {
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                }
                if (!joinedAny) {
                    try {
                        @Suppress("DEPRECATION")
                        sock.joinGroup(groupAddr)
                    } catch (e: Exception) {
                        Log.d(TAG, "Multicast join unavailable, using broadcast fallback: ${e.message}")
                    }
                }

                sendBeacon(BeaconType.PROBE)
                sendBeacon(BeaconType.ANNOUNCE)

                val buf = ByteArray(8192)
                while (isActive && running) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(packet)
                        handlePacket(packet)
                    } catch (_: Exception) {
                        if (!running) break
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "UDP discovery listener error", e)
            }
        }

        announceJob = scope.launch(Dispatchers.IO) {
            while (isActive && running) {
                delay(KspConstants.DISCOVERY_ANNOUNCE_INTERVAL_MS)
                sendBeacon(BeaconType.ANNOUNCE)
            }
        }
    }

    fun sendProbe() {
        Thread {
            sendBeacon(BeaconType.PROBE)
            sendBeacon(BeaconType.ANNOUNCE)
        }.start()
    }

    fun registerKnownPeer(deviceId: String, host: String) {
        if (deviceId.isBlank() || deviceId == localDeviceId || host.isBlank() || host.startsWith("127.") || ':' in host) return
        try {
            val addr = InetAddress.getByName(host)
            knownPeerAddrs.putIfAbsent(deviceId, InetSocketAddress(addr, KspConstants.DEFAULT_UDP_PORT))
        } catch (_: Exception) {
        }
    }

    fun getGossipEndpoints(): List<Pair<String, Int>> =
        gossipEndpoints.entries.map { it.key to it.value }

    fun sendUnicastProbes(hosts: List<String>) {
        val sock = socket ?: return
        if (hosts.isEmpty()) return
        val bytes = try {
            KspProtocol.encodeUdpBeacon(BeaconType.PROBE, metadataProvider())
        } catch (_: Exception) {
            return
        }
        for (ip in hosts) {
            try {
                val addr = InetAddress.getByName(ip)
                sock.send(DatagramPacket(bytes, bytes.size, addr, KspConstants.DEFAULT_UDP_PORT))
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        try {
            sendBeacon(BeaconType.BYE)
        } catch (_: Exception) {
        }
        announceJob?.cancel()
        listenJob?.cancel()
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        releaseMulticastLock()
    }

    private fun handlePacket(packet: DatagramPacket) {
        val (btype, payload) = try {
            KspProtocol.decodeUdpBeacon(packet.data, packet.length)
        } catch (_: Exception) {
            return
        }
        val devId = payload.optString("id")
        if (devId.isBlank() || devId == localDeviceId) return

        if (btype == BeaconType.BYE) {
            knownPeerAddrs.remove(devId)
            onDeviceRemoved(devId)
            return
        }

        val host = packet.address?.hostAddress.orEmpty()
        if (host.isBlank()) return

        val senderAddr = InetSocketAddress(packet.address, packet.port)
        val isNewPeer = !knownPeerAddrs.containsKey(devId)
        knownPeerAddrs[devId] = senderAddr

        onDeviceFound(
            DiscoveredDevice(
                id = devId,
                name = payload.optString("name").ifBlank { "Device-${devId.take(6)}" },
                deviceType = payload.optString("type", "unknown"),
                os = payload.optString("os", "unknown"),
                osVersion = payload.optString("osv", ""),
                host = host,
                port = payload.optInt("port", KspConstants.DEFAULT_TCP_PORT),
                quicPort = payload.optInt("qport", 0),
                fingerprintPreview = payload.optString("fp", ""),
                lastSeenMs = System.currentTimeMillis(),
                online = true,
                storageFreeBytes = payload.optLong("storage_free_bytes", 0L),
                storageTotalBytes = payload.optLong("storage_total_bytes", 0L),
                source = "udp",
            ),
        )

        // Reply via direct unicast on PROBE *or* first sight of a new peer's ANNOUNCE
        if (btype == BeaconType.PROBE || isNewPeer) {
            try {
                val reply = KspProtocol.encodeUdpBeacon(BeaconType.ANNOUNCE, metadataProvider())
                socket?.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
            } catch (_: Exception) {
            }
        }

        // Peer-gossip: unicast PROBE any LAN peer advertised by this device that we don't know yet,
        // and notify the app so it can attempt TCP/TLS fallback or activate Bridge Relay if isolated.
        val bridgeRport = payload.optInt("rport", 0)
        val gossipCandidates = ArrayList<JSONObject>()
        val epArr = payload.optJSONArray("peer_endpoints")
        if (epArr != null && epArr.length() > 0) {
            val limit = minOf(epArr.length(), 16)
            for (i in 0 until limit) {
                val obj = epArr.optJSONObject(i) ?: continue
                val eid = obj.optString("id")
                if (eid.isNotBlank() && eid == localDeviceId) continue
                val h = obj.optString("host").trim()
                if (h.isNotBlank()) gossipCandidates.add(obj)
            }
        }
        val gossipArr = payload.optJSONArray("peers")
        if (gossipArr != null && gossipArr.length() > 0) {
            val existingH = gossipCandidates.map { it.optString("host").trim() }.toHashSet()
            val limit = minOf(gossipArr.length(), 16)
            for (i in 0 until limit) {
                val h = gossipArr.optString(i).trim()
                if (h.isNotBlank() && existingH.add(h)) {
                    gossipCandidates.add(
                        JSONObject().put("host", h).put("port", KspConstants.DEFAULT_TCP_PORT),
                    )
                }
            }
        }
        if (gossipCandidates.isNotEmpty()) {
            val knownHosts = knownPeerAddrs.values.mapNotNull { it.address?.hostAddress }.toSet()
            val localIps = collectLocalIpv4s()
            val nowMs = System.currentTimeMillis()
            var probeBytes: ByteArray? = null
            for (cand in gossipCandidates) {
                val h = cand.optString("host").trim()
                val tcpPort = cand.optInt("port", KspConstants.DEFAULT_TCP_PORT)
                if (h.isBlank() || h in localIps || h.startsWith("127.") || ':' in h) continue
                gossipEndpoints[h] = tcpPort
                if (h in knownHosts) continue
                val lastProbed = gossipProbedHosts[h] ?: 0L
                if (nowMs - lastProbed >= 10_000L) {
                    gossipProbedHosts[h] = nowMs
                    try {
                        if (probeBytes == null) {
                            probeBytes = KspProtocol.encodeUdpBeacon(BeaconType.PROBE, metadataProvider())
                        }
                        val addr = InetAddress.getByName(h)
                        socket?.send(DatagramPacket(probeBytes, probeBytes.size, addr, KspConstants.DEFAULT_UDP_PORT))
                    } catch (_: Exception) {
                    }
                }
                try {
                    onGossipPeer?.invoke(cand, host, bridgeRport)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun collectLocalIpv4s(): Set<String> {
        val out = HashSet<String>()
        try {
            NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { iface ->
                iface.inetAddresses?.toList()?.forEach { ia ->
                    if (ia is Inet4Address) ia.hostAddress?.let { out.add(it) }
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun sendBeacon(type: BeaconType) {
        val sock = socket ?: return
        val bytes = try {
            KspProtocol.encodeUdpBeacon(type, metadataProvider())
        } catch (_: Exception) {
            return
        }
        // Send multicast out EVERY active non-loopback IPv4 interface (critical for dual-homed USB + Wi-Fi/Hotspot phones)
        var mcastSent = false
        try {
            val mcastAddr = InetAddress.getByName(KspConstants.DISCOVERY_MULTICAST_IPV4)
            val mcastPkt = DatagramPacket(bytes, bytes.size, mcastAddr, KspConstants.DEFAULT_UDP_PORT)
            NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { iface ->
                if (iface.isUp && !iface.isLoopback && iface.supportsMulticast()) {
                    val hasIpv4 = iface.inetAddresses.toList().any { it is Inet4Address && !it.isLoopbackAddress }
                    if (hasIpv4) {
                        try {
                            sock.networkInterface = iface
                            sock.send(mcastPkt)
                            mcastSent = true
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        val targets = linkedSetOf(
            KspConstants.DISCOVERY_BROADCAST_IPV4,
        )
        if (!mcastSent) {
            targets.add(KspConstants.DISCOVERY_MULTICAST_IPV4)
        }
        try {
            NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { iface ->
                if (iface.isUp && !iface.isLoopback) {
                    iface.interfaceAddresses.forEach { ia ->
                        ia.broadcast?.hostAddress?.let { targets.add(it) }
                    }
                }
            }
        } catch (_: Exception) {
        }
        targets.forEach { ip ->
            try {
                val addr = InetAddress.getByName(ip)
                sock.send(DatagramPacket(bytes, bytes.size, addr, KspConstants.DEFAULT_UDP_PORT))
            } catch (_: Exception) {
            }
        }
        // Also send direct unicast to every known peer (bypasses router multicast/broadcast drops)
        knownPeerAddrs.values.forEach { dest ->
            try {
                sock.send(DatagramPacket(bytes, bytes.size, dest.address, dest.port))
            } catch (_: Exception) {
            }
        }
    }

    private fun acquireMulticastLock() {
        try {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifi.createMulticastLock("koyshare_multicast").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            Log.d(TAG, "MulticastLock unavailable: ${e.message}")
        }
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    companion object {
        private const val TAG = "KoyUdp"
    }
}
