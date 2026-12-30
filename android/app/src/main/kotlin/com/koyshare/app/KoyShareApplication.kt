package com.koyshare.app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.koyshare.core.config.AppSettings
import com.koyshare.core.model.DiscoveredDevice
import com.koyshare.core.protocol.KspConstants
import com.koyshare.core.security.DeviceIdentity
import com.koyshare.database.DeviceEntity
import com.koyshare.database.KoyShareDatabase
import com.koyshare.database.KoyShareRepository
import com.koyshare.database.MessageEntity
import java.util.UUID
import com.koyshare.discovery.DiscoveryManager
import com.koyshare.network.KspServer
import com.koyshare.network.TcpBridgeRelayServer
import com.koyshare.notifications.TransferNotificationManager
import com.koyshare.transfer.CallEngine
import com.koyshare.transfer.TransferEngine
import com.koyshare.transfer.VoiceNoteRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

class KoyShareApplication : Application() {
    lateinit var settings: AppSettings
        private set
    lateinit var identity: DeviceIdentity
        private set
    lateinit var repository: KoyShareRepository
        private set
    lateinit var notifications: TransferNotificationManager
        private set
    lateinit var server: KspServer
        private set
    lateinit var relayServer: TcpBridgeRelayServer
        private set
    lateinit var transferEngine: TransferEngine
        private set
    lateinit var callEngine: CallEngine
        private set
    lateinit var voiceRecorder: VoiceNoteRecorder
        private set
    lateinit var discoveryManager: DiscoveryManager
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gossipInflight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
        com.koyshare.core.config.AvatarStore.restoreSelfProfileIfMissing(this, settings)
        identity = DeviceIdentity.loadOrCreate(File(filesDir, "identity"), settings.deviceId)
        repository = KoyShareRepository(KoyShareDatabase.getInstance(this))
        notifications = TransferNotificationManager(this)

        appScope.launch {
            repository.markAllDevicesOffline()
        }

        server = KspServer(
            identity = identity,
            preferredPort = KspConstants.DEFAULT_TCP_PORT,
            onConnection = { conn -> transferEngine.handleIncomingConnection(conn) },
        )

        transferEngine = TransferEngine(
            context = this,
            settings = settings,
            identity = identity,
            repo = repository,
            notifications = notifications,
            tcpPortProvider = { server.boundPort },
        )

        callEngine = CallEngine(
            context = this,
            settings = settings,
            connectAndHello = { peer -> transferEngine.openAuthenticatedConnection(peer) },
            onCallFinished = { peerId, direction, mode, durationSec ->
                val dirLabel = if (direction == "incoming") "Incoming" else "Outgoing"
                val modeLabel = when (mode) {
                    "video" -> "Video Call"
                    "screen" -> "Screen Share"
                    else -> "Voice Call"
                }
                val m = durationSec / 60
                val s = durationSec % 60
                val durText = if (m > 0) "${m}m ${s}s" else "${s}s"
                appScope.launch {
                    repository.addMessage(
                        MessageEntity(
                            id = "call:${UUID.randomUUID()}",
                            conversationId = "conv:$peerId",
                            deviceId = peerId,
                            direction = direction,
                            messageType = "call",
                            body = "$dirLabel $modeLabel • $durText",
                            createdAt = System.currentTimeMillis(),
                        ),
                    )
                }
            },
        )
        transferEngine.onCallInvite = { conn, sender, invite ->
            callEngine.handleIncomingCall(conn, sender, invite)
        }
        voiceRecorder = VoiceNoteRecorder(this)

        relayServer = TcpBridgeRelayServer(
            targetLookup = { did -> discoveryManager.getDirectTarget(did) },
        )

        discoveryManager = DiscoveryManager(
            context = this,
            settings = settings,
            identity = identity,
            tcpPortProvider = { server.boundPort },
            relayPortProvider = { relayServer.boundPort },
            onDeviceChanged = { dev -> persistDiscoveredDevice(dev) },
            onGossipPeer = { peerObj, bridgeHost, bridgeRport ->
                val host = peerObj.optString("host").trim()
                val port = peerObj.optInt("port", KspConstants.DEFAULT_TCP_PORT)
                val devId = peerObj.optString("id").trim()
                if (host.isNotBlank() && !(devId.isNotBlank() && discoveryManager.isOnlineDirect(devId))) {
                    if (devId.isNotBlank() && bridgeRport > 0 && discoveryManager.getRelayRoute(devId) != null) {
                        discoveryManager.registerRelayedPeer(
                            DiscoveredDevice(
                                id = devId,
                                name = peerObj.optString("name").ifBlank { "Device-${devId.take(6)}" },
                                deviceType = peerObj.optString("type", "unknown"),
                                os = peerObj.optString("os", "unknown"),
                                osVersion = peerObj.optString("osv", ""),
                                host = host,
                                port = port,
                                fingerprintPreview = peerObj.optString("fp", ""),
                                lastSeenMs = System.currentTimeMillis(),
                                online = true,
                                source = "relay:$bridgeHost:$bridgeRport",
                            ),
                            bridgeHost,
                            bridgeRport,
                        )
                    } else {
                        val key = devId.ifBlank { host }
                        if (gossipInflight.add(key)) {
                            appScope.launch {
                                try {
                                    delay(600L)
                                    if (devId.isNotBlank() && discoveryManager.isOnlineDirect(devId)) return@launch
                                    if (discoveryManager.hasOnlineHost(host)) return@launch
                                    val directOk = try {
                                        transferEngine.connectRemotePeer(host, port, timeoutMs = 1_500).isSuccess
                                    } catch (_: Exception) {
                                        false
                                    }
                                    if (!directOk && devId.isNotBlank() && bridgeHost.isNotBlank() && bridgeRport > 0) {
                                        discoveryManager.registerRelayedPeer(
                                            DiscoveredDevice(
                                                id = devId,
                                                name = peerObj.optString("name").ifBlank { "Device-${devId.take(6)}" },
                                                deviceType = peerObj.optString("type", "unknown"),
                                                os = peerObj.optString("os", "unknown"),
                                                osVersion = peerObj.optString("osv", ""),
                                                host = host,
                                                port = port,
                                                fingerprintPreview = peerObj.optString("fp", ""),
                                                lastSeenMs = System.currentTimeMillis(),
                                                online = true,
                                                source = "relay:$bridgeHost:$bridgeRport",
                                            ),
                                            bridgeHost,
                                            bridgeRport,
                                        )
                                    }
                                } finally {
                                    gossipInflight.remove(key)
                                }
                            }
                        }
                    }
                }
            },
        )
        transferEngine.relayRouteProvider = { did -> discoveryManager.getRelayRoute(did) }
        transferEngine.onPeerDiscovered = { dev ->
            if (!dev.source.startsWith("relay:") && discoveryManager.getRelayRoute(dev.id) == null) {
                discoveryManager.registerKnownPeer(dev)
            }
        }

        ensureNetworkRunning()
    }

    @Volatile
    private var networkRunning = false

    @Synchronized
    fun ensureNetworkRunning() {
        if (networkRunning) return
        networkRunning = true
        server.start(appScope)
        relayServer.start(appScope)
        discoveryManager.start()
        transferEngine.probeSavedRemotePeers()
    }

    @Synchronized
    fun stopNetwork() {
        if (!networkRunning) return
        networkRunning = false
        discoveryManager.stop()
        relayServer.stop()
        server.stop()
        appScope.launch { repository.markAllDevicesOffline() }
    }

    private fun persistDiscoveredDevice(dev: DiscoveredDevice) {
        appScope.launch {
            repository.upsertDevice(
                DeviceEntity(
                    id = dev.id,
                    deviceName = dev.name,
                    deviceType = dev.deviceType,
                    operatingSystem = dev.os,
                    osVersion = dev.osVersion,
                    networkAddress = dev.host,
                    port = dev.port,
                    publicIdentity = dev.fingerprintPreview,
                    lastSeen = dev.lastSeenMs,
                    connectionStatus = if (dev.online) "online" else "offline",
                    storageFreeBytes = dev.storageFreeBytes,
                    storageTotalBytes = dev.storageTotalBytes,
                ),
                preserveTrust = true,
            )
            if (dev.online && transferEngine.needsPeerSync(dev.id)) {
                transferEngine.flushPendingMessages(dev)
            }
        }
    }

    override fun onTerminate() {
        discoveryManager.stop()
        relayServer.stop()
        server.stop()
        super.onTerminate()
    }
}

class TransferActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == TransferNotificationManager.ACTION_CANCEL_TRANSFER) {
            val tid = intent.getStringExtra(TransferNotificationManager.EXTRA_TRANSFER_ID) ?: return
            val app = context.applicationContext as? KoyShareApplication ?: return
            app.transferEngine.cancel(tid)
        }
    }
}
