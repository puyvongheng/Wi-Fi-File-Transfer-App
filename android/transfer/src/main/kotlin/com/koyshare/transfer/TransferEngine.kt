package com.koyshare.transfer

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.koyshare.core.config.AppSettings
import com.koyshare.core.config.AvatarStore
import com.koyshare.core.model.DiscoveredDevice
import com.koyshare.core.model.IncomingTransferRequest
import com.koyshare.core.model.TransferProgressEvent
import com.koyshare.core.model.TransferStatus
import com.koyshare.core.model.TrustStatus
import com.koyshare.core.protocol.FrameType
import com.koyshare.core.protocol.KspConstants
import com.koyshare.core.protocol.KspProtocol
import com.koyshare.core.security.DeviceIdentity
import com.koyshare.core.security.PathSanitizer
import com.koyshare.database.DeviceEntity
import com.koyshare.database.GroupMessageEntity
import com.koyshare.database.KoyShareRepository
import com.koyshare.database.MessageEntity
import com.koyshare.database.TransferEntity
import com.koyshare.database.TransferItemEntity
import com.koyshare.network.KspConnection
import com.koyshare.network.ReceivedIncoming
import com.koyshare.notifications.TransferNotificationManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class OutgoingSourceItem(
    val index: Int,
    val uri: Uri,
    val relativePath: String,
    val size: Long,
    val mtimeMs: Long,
    val mimeType: String,
)

class TransferControl {
    val cancelled = AtomicBoolean(false)
    val paused = AtomicBoolean(false)
    @Volatile
    var resumeDeferred: CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { it.complete(Unit) }

    fun pause() {
        if (paused.compareAndSet(false, true)) {
            resumeDeferred = CompletableDeferred()
        }
    }

    fun resume() {
        if (paused.compareAndSet(true, false)) {
            resumeDeferred.complete(Unit)
        }
    }

    fun cancel() {
        cancelled.set(true)
        resumeDeferred.complete(Unit)
    }
}

/**
 * Complete KSP/1.0 streaming transfer engine for Android (SAF single/multi/folder,
 * multi-device fan-out, SHA-256 verification, verified resume, pause/cancel/retry).
 */
private sealed class IncomingWriteOp {
    data class Chunk(val offset: Long, val len: Int, val buf: ByteArray) : IncomingWriteOp()
    data class Flush(val done: CompletableDeferred<Unit>) : IncomingWriteOp()
}

private class OutgoingChunk(val offset: Long, val len: Int, val buf: ByteArray)

class TransferEngine(
    context: Context,
    private val settings: AppSettings,
    private val identity: DeviceIdentity,
    private val repo: KoyShareRepository,
    private val notifications: TransferNotificationManager,
    private val tcpPortProvider: () -> Int,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val semaphore = Semaphore(settings.maxSimultaneousTransfers)
    private val controls = ConcurrentHashMap<String, TransferControl>()
    private val flushingPeers = ConcurrentHashMap.newKeySet<String>()
    private val syncedGroupSig = ConcurrentHashMap<String, String>()
    private val typingExpiryJobs = ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    private val _typingPeers = MutableStateFlow<Set<String>>(emptySet())
    val typingPeers: StateFlow<Set<String>> = _typingPeers.asStateFlow()
    private val retrySpecs = ConcurrentHashMap<String, Triple<DiscoveredDevice, List<Uri>, Boolean>>()

    private val _progressEvents = MutableSharedFlow<TransferProgressEvent>(extraBufferCapacity = 64)
    val progressEvents: SharedFlow<TransferProgressEvent> = _progressEvents.asSharedFlow()

    private val _pendingApproval = MutableStateFlow<IncomingTransferRequest?>(null)
    val pendingApproval: StateFlow<IncomingTransferRequest?> = _pendingApproval.asStateFlow()

    private val _activeCount = MutableStateFlow(0)
    val activeCount: StateFlow<Int> = _activeCount.asStateFlow()

    private val wifiLockGuard = Any()
    private var wifiLockRefs = 0
    private var highPerfWifiLock: WifiManager.WifiLock? = null

    @Suppress("DEPRECATION")
    private fun acquireHighPerfWifiLock() {
        synchronized(wifiLockGuard) {
            wifiLockRefs++
            if (wifiLockRefs == 1) {
                try {
                    val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    val lock = wm?.createWifiLock(mode, "KoyShare:HighSpeedTransfer")
                    lock?.setReferenceCounted(false)
                    lock?.acquire()
                    highPerfWifiLock = lock
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun releaseHighPerfWifiLock() {
        synchronized(wifiLockGuard) {
            if (wifiLockRefs > 0) wifiLockRefs--
            if (wifiLockRefs == 0) {
                try {
                    highPerfWifiLock?.let { if (it.isHeld) it.release() }
                } catch (_: Exception) {
                }
                highPerfWifiLock = null
            }
        }
    }

    @Volatile
    var onCallInvite: (suspend (KspConnection, DeviceEntity, JSONObject) -> Unit)? = null

    @Volatile
    var onPeerDiscovered: ((DiscoveredDevice) -> Unit)? = null

    @Volatile
    var relayRouteProvider: ((deviceId: String) -> Pair<String, Int>?)? = null

    private fun openPeerConnection(peer: DiscoveredDevice, timeoutMs: Int = 10_000): KspConnection {
        val relay = relayRouteProvider?.invoke(peer.id)
        return if (relay != null) {
            KspConnection.openViaRelay(
                relayHost = relay.first,
                relayPort = relay.second,
                targetDeviceId = peer.id,
                targetHost = peer.host,
                targetPort = peer.port,
                timeoutMs = timeoutMs,
            )
        } else {
            KspConnection.open(peer.host, peer.port, timeoutMs)
        }
    }

    fun getDownloadDirectory(): File {
        val base = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(appContext.filesDir, "downloads")
        return File(base, "KOY SHARE").apply { mkdirs() }
    }

    fun getDownloadLocationLabel(): String =
        DownloadStorage.getDisplayLocation(appContext, settings)

    fun isCustomDownloadFolder(): Boolean =
        DownloadStorage.isCustomFolderActive(settings)

    suspend fun connectRemotePeer(
        host: String,
        port: Int = KspConstants.DEFAULT_TCP_PORT,
        timeoutMs: Int = 10_000,
    ): Result<Pair<DeviceEntity, Long>> {
        val cleanHost = host.trim()
        if (cleanHost.isBlank()) {
            return Result.failure(IllegalArgumentException("Host or IP address cannot be empty"))
        }
        return try {
            KspConnection.open(cleanHost, port, timeoutMs).use { conn ->
                val serverFp = com.koyshare.core.security.DeviceIdentity.computeFingerprint(conn.peerCertDer)
                conn.sendJson(FrameType.HELLO, buildHelloJson(conn.peerCertDer))
                val ack = conn.recvFrame()
                if (ack.type == FrameType.ERROR) {
                    return Result.failure(SecurityException(ack.asJson().optString("message", "Rejected by peer")))
                }
                if (ack.type != FrameType.HELLO_ACK) {
                    return Result.failure(IllegalStateException("Expected HELLO_ACK, got ${ack.type}"))
                }
                val ackObj = ack.asJson()
                if (ackObj.optString("fingerprint").lowercase() != serverFp) {
                    return Result.failure(SecurityException("Peer fingerprint mismatch"))
                }
                val peerId = ackObj.optString("device_id")
                if (peerId.isBlank()) {
                    return Result.failure(IllegalStateException("Peer HELLO_ACK missing device_id"))
                }

                // Real PING/PONG RTT measurement
                val t0 = System.nanoTime()
                conn.sendJson(FrameType.PING, JSONObject().put("ts_ms", System.currentTimeMillis()))
                val rttMs = try {
                    val pong = conn.recvFrame()
                    if (pong.type == FrameType.PONG) (System.nanoTime() - t0) / 1_000_000L else (System.nanoTime() - t0) / 1_000_000L
                } catch (_: Exception) {
                    (System.nanoTime() - t0) / 1_000_000L
                }

                val existing = repo.getDevice(peerId)
                if (existing != null && existing.trustStatus == TrustStatus.BLOCKED.wire) {
                    return Result.failure(SecurityException("Device ${existing.deviceName} is blocked"))
                }
                if (existing != null && existing.trustStatus == TrustStatus.TRUSTED.wire &&
                    existing.publicIdentity.length == 64 && existing.publicIdentity != serverFp
                ) {
                    return Result.failure(
                        SecurityException(
                            "Certificate fingerprint changed for trusted device ${existing.deviceName} " +
                                "(app reinstalled?). Untrust and re-trust this device to reconnect.",
                        ),
                    )
                }

                val saved = repo.upsertDevice(
                    DeviceEntity(
                        id = peerId,
                        deviceName = ackObj.optString("device_name", cleanHost),
                        deviceType = ackObj.optString("device_type", "unknown"),
                        operatingSystem = ackObj.optString("os", "unknown"),
                        osVersion = ackObj.optString("os_version", ""),
                        networkAddress = cleanHost,
                        port = port,
                        publicIdentity = serverFp,
                        lastSeen = System.currentTimeMillis(),
                        connectionStatus = "online",
                        trustStatus = existing?.trustStatus ?: TrustStatus.UNKNOWN.wire,
                    ),
                    preserveTrust = true,
                )
                val avatarB64 = ackObj.optString("avatar_b64", "")
                if (avatarB64.isNotBlank()) {
                    AvatarStore.savePeerAvatarBase64(appContext, saved.id, avatarB64)
                }
                val coverB64 = ackObj.optString("cover_b64", "")
                if (coverB64.isNotBlank()) {
                    AvatarStore.savePeerCoverBase64(appContext, saved.id, coverB64)
                }
                if (ackObj.has("bio")) {
                    AvatarStore.savePeerBio(appContext, saved.id, ackObj.optString("bio", ""))
                }
                settings.addRemotePeer(cleanHost, port, saved.deviceName)
                val discovered = DiscoveredDevice(
                    id = saved.id,
                    name = saved.deviceName,
                    deviceType = saved.deviceType,
                    os = saved.operatingSystem,
                    osVersion = saved.osVersion,
                    host = saved.networkAddress,
                    port = saved.port,
                    fingerprintPreview = saved.publicIdentity.take(16),
                    lastSeenMs = saved.lastSeen,
                    online = true,
                    source = "direct",
                )
                onPeerDiscovered?.invoke(discovered)
                if (needsPeerSync(saved.id)) {
                    flushPendingMessages(discovered)
                }
                Result.success(saved to rttMs)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun pingPeer(peer: DiscoveredDevice): Result<Pair<Long, Boolean>> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val viaRelay = relayRouteProvider?.invoke(peer.id) != null
        try {
            openPeerConnection(peer, timeoutMs = 5_000).use { conn ->
                performClientHello(conn, peer)
                val t0 = System.nanoTime()
                conn.sendJson(FrameType.PING, JSONObject().put("ts_ms", System.currentTimeMillis()))
                val pong = conn.recvFrame()
                val rttMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
                if (pong.type != FrameType.PONG) {
                    return@withContext Result.failure(IllegalStateException("Unexpected reply: ${pong.type}"))
                }
                Result.success(rttMs to viaRelay)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun probeSavedRemotePeers() {
        val peers = settings.getRemotePeers()
        if (peers.isEmpty()) return
        scope.launch {
            peers.forEach { entry ->
                try {
                    connectRemotePeer(entry.host, entry.port)
                } catch (_: Exception) {
                }
            }
        }
    }

    fun syncProfileToPeers(peers: List<DiscoveredDevice>) {
        if (peers.isEmpty()) return
        val avatarB64 = AvatarStore.getSelfAvatarBase64(appContext)
        val coverB64 = AvatarStore.getSelfCoverBase64(appContext)
        val bio = settings.userBio
        val ts = System.currentTimeMillis()
        scope.launch {
            coroutineScope {
                peers.map { peer ->
                    async {
                        try {
                            openPeerConnection(peer).use { conn ->
                                performClientHello(conn, peer)
                                conn.sendJson(
                                    FrameType.PROFILE_SYNC,
                                    JSONObject().apply {
                                        put("device_name", settings.deviceName)
                                        put("bio", bio)
                                        put("avatar_b64", avatarB64)
                                        put("cover_b64", coverB64)
                                        put("updated_at_ms", ts)
                                    },
                                )
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "PROFILE_SYNC failed for ${peer.name}", e)
                        }
                    }
                }.awaitAll()
            }
        }
    }

    fun syncGroupToPeers(
        peers: List<DiscoveredDevice>,
        groupId: String,
        name: String,
        memberIds: List<String>,
        action: String = "upsert",
    ) {
        if (peers.isEmpty() || groupId.isBlank()) return
        val allMembers = (listOf(settings.deviceId) + memberIds).filter { it.isNotBlank() }.distinct()
        val ts = System.currentTimeMillis()
        scope.launch {
            coroutineScope {
                peers.map { peer ->
                    async {
                        try {
                            openPeerConnection(peer).use { conn ->
                                val serverFp = performClientHello(conn, peer)
                                conn.sendJson(
                                    FrameType.GROUP_SYNC,
                                    JSONObject().apply {
                                        put("action", action)
                                        put("group_id", groupId)
                                        put("name", name)
                                        put("member_ids", JSONArray(allMembers))
                                        put("updated_at_ms", ts)
                                    },
                                )
                                repo.upsertDevice(
                                    DeviceEntity(
                                        id = peer.id,
                                        deviceName = peer.name,
                                        deviceType = peer.deviceType,
                                        operatingSystem = peer.os,
                                        osVersion = peer.osVersion,
                                        networkAddress = peer.host,
                                        port = peer.port,
                                        publicIdentity = serverFp,
                                        lastSeen = ts,
                                        connectionStatus = "online",
                                    ),
                                )
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "GROUP_SYNC ($action) failed for ${peer.name}", e)
                        }
                    }
                }.awaitAll()
            }
        }
    }

    private suspend fun upsertSyncedGroup(
        groupId: String,
        name: String,
        memberIdsArr: JSONArray?,
        senderId: String,
        updatedAtMs: Long,
    ) {
        if (groupId.isBlank() || name.isBlank()) return
        val extracted = mutableListOf<String>()
        if (memberIdsArr != null) {
            for (i in 0 until memberIdsArr.length()) {
                val mid = memberIdsArr.optString(i)
                if (mid.isNotBlank()) extracted.add(mid)
            }
        }
        val peerMembers = (listOf(senderId) + extracted)
            .filter { it.isNotBlank() && it != settings.deviceId }
            .distinct()
        val existing = repo.getGroup(groupId)
        val ts = System.currentTimeMillis()
        repo.saveGroup(
            com.koyshare.database.DeviceGroupEntity(
                id = groupId,
                name = name,
                memberIdsJson = KoyShareRepository.encodeMemberIds(peerMembers),
                createdAt = existing?.createdAt ?: ts,
                updatedAt = maxOf(updatedAtMs, ts),
            ),
        )
    }

    fun pause(transferId: String) {
        controls[transferId]?.pause()
    }

    fun resume(transferId: String) {
        controls[transferId]?.resume()
    }

    fun cancel(transferId: String) {
        controls[transferId]?.cancel()
    }

    fun retry(transferId: String) {
        val spec = retrySpecs[transferId] ?: return
        val (peer, uris, isFolder) = spec
        sendUrisToDevice(peer, uris, isFolder)
    }

    fun sendTextMessage(peer: DiscoveredDevice, body: String) {
        val text = body.trim()
        if (text.isEmpty()) return
        scope.launch {
            val msgId = UUID.randomUUID().toString()
            val ts = System.currentTimeMillis()
            // Persist immediately as pending so offline messages always appear in chat
            repo.addMessage(
                MessageEntity(
                    id = msgId,
                    conversationId = "conv:${peer.id}",
                    deviceId = peer.id,
                    direction = "outgoing",
                    messageType = "text",
                    body = text,
                    status = "pending",
                    createdAt = ts,
                ),
            )
            if (peer.host.isBlank()) return@launch
            try {
                openPeerConnection(peer).use { conn ->
                    val serverFp = performClientHello(conn, peer)
                    conn.sendJson(
                        FrameType.TEXT_MESSAGE,
                        JSONObject().apply {
                            put("message_id", msgId)
                            put("body", text)
                            put("sent_at_ms", ts)
                        },
                    )
                    repo.upsertDevice(
                        DeviceEntity(
                            id = peer.id,
                            deviceName = peer.name,
                            deviceType = peer.deviceType,
                            operatingSystem = peer.os,
                            osVersion = peer.osVersion,
                            networkAddress = peer.host,
                            port = peer.port,
                            publicIdentity = serverFp,
                            lastSeen = ts,
                            connectionStatus = "online",
                        ),
                    )
                    repo.updateMessageStatus(listOf(msgId), "delivered")
                }
            } catch (e: Exception) {
                Log.i(TAG, "Queued pending text $msgId for ${peer.name} (offline/unreachable)", e)
            }
        }
    }

    private suspend fun groupsSyncSignature(peerId: String): Pair<List<com.koyshare.database.DeviceGroupEntity>, String> {
        val groups = repo.getAllGroups().filter { grp ->
            peerId in KoyShareRepository.parseMemberIds(grp.memberIdsJson)
        }
        if (groups.isEmpty()) return emptyList<com.koyshare.database.DeviceGroupEntity>() to ""
        val sb = StringBuilder()
        for (g in groups) {
            val msgs = repo.getRecentGroupMessages(g.id, 50)
            val lastId = msgs.lastOrNull()?.id.orEmpty()
            sb.append(g.id).append(':').append(g.updatedAt).append(':').append(msgs.size).append(':').append(lastId).append('|')
        }
        return groups to sb.toString()
    }

    suspend fun needsPeerSync(peerId: String): Boolean {
        if (repo.hasPendingSync(peerId)) return true
        val (groups, sig) = groupsSyncSignature(peerId)
        return groups.isNotEmpty() && syncedGroupSig[peerId] != sig
    }

    fun flushPendingMessages(peer: DiscoveredDevice) {
        if (peer.host.isBlank() || !flushingPeers.add(peer.id)) return
        scope.launch {
            try {
                val pendingTexts = repo.getPendingOutgoingText(peer.id)
                val pendingReceipts = repo.getSeenPendingIncomingTextIds(peer.id)
                val (groupsForPeer, grpSig) = groupsSyncSignature(peer.id)
                val needGroupSync = groupsForPeer.isNotEmpty() && syncedGroupSig[peer.id] != grpSig
                if (pendingTexts.isEmpty() && pendingReceipts.isEmpty() && !needGroupSync) return@launch

                openPeerConnection(peer).use { conn ->
                    performClientHello(conn, peer)
                    for (m in pendingTexts) {
                        conn.sendJson(
                            FrameType.TEXT_MESSAGE,
                            JSONObject().apply {
                                put("message_id", m.id)
                                put("body", m.body)
                                put("sent_at_ms", m.createdAt)
                            },
                        )
                        repo.updateMessageStatus(listOf(m.id), "delivered")
                    }
                    if (pendingReceipts.isNotEmpty()) {
                        conn.sendJson(
                            FrameType.MESSAGE_RECEIPT,
                            JSONObject().apply {
                                put("status", "seen")
                                put("message_ids", JSONArray(pendingReceipts))
                                put("ts_ms", System.currentTimeMillis())
                            },
                        )
                        repo.updateMessageStatus(pendingReceipts, "seen")
                    }
                    if (needGroupSync) {
                        for (grp in groupsForPeer) {
                            val memberIds = KoyShareRepository.parseMemberIds(grp.memberIdsJson)
                            val allMembers = (listOf(settings.deviceId) + memberIds).filter { it.isNotBlank() }.distinct()
                            conn.sendJson(
                                FrameType.GROUP_SYNC,
                                JSONObject().apply {
                                    put("action", "upsert")
                                    put("group_id", grp.id)
                                    put("name", grp.name)
                                    put("member_ids", JSONArray(allMembers))
                                    put("updated_at_ms", grp.updatedAt)
                                },
                            )
                            val recentMsgs = repo.getRecentGroupMessages(grp.id, 50)
                            for (gm in recentMsgs) {
                                if (gm.sentCount >= 0 && gm.body.isNotBlank()) {
                                    conn.sendJson(
                                        FrameType.TEXT_MESSAGE,
                                        JSONObject().apply {
                                            put("message_id", gm.id)
                                            put("body", gm.body)
                                            put("sent_at_ms", gm.createdAt)
                                            put("group_id", grp.id)
                                            put("group_name", grp.name)
                                            put("group_member_ids", JSONArray(allMembers))
                                        },
                                    )
                                }
                            }
                        }
                        syncedGroupSig[peer.id] = grpSig
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "Deferred pending sync for ${peer.name}: ${e.message}")
            } finally {
                flushingPeers.remove(peer.id)
            }
        }
    }

    fun sendTypingIndicator(peer: DiscoveredDevice, isTyping: Boolean) {
        if (peer.host.isBlank()) return
        scope.launch {
            try {
                openPeerConnection(peer).use { conn ->
                    performClientHello(conn, peer)
                    conn.sendJson(
                        FrameType.TYPING_INDICATOR,
                        JSONObject().apply {
                            put("typing", isTyping)
                            put("ts_ms", System.currentTimeMillis())
                        },
                    )
                }
            } catch (_: Exception) {
            }
        }
    }

    fun sendMessageDelete(peer: DiscoveredDevice, messageIds: List<String>) {
        val clean = messageIds.filter { it.isNotBlank() }
        if (clean.isEmpty() || peer.host.isBlank()) return
        scope.launch {
            try {
                openPeerConnection(peer).use { conn ->
                    performClientHello(conn, peer)
                    conn.sendJson(
                        FrameType.MESSAGE_DELETE,
                        JSONObject().apply {
                            put("message_ids", JSONArray(clean))
                            put("scope", "everyone")
                            put("ts_ms", System.currentTimeMillis())
                        },
                    )
                }
            } catch (e: Exception) {
                Log.d(TAG, "sendMessageDelete failed for ${peer.name}: ${e.message}")
            }
        }
    }

    fun markChatSeen(peer: DiscoveredDevice) {
        scope.launch {
            val ids = repo.getUnseenIncomingTextIds(peer.id)
            if (ids.isEmpty()) return@launch
            repo.updateMessageStatus(ids, "seen_pending")
            if (peer.host.isBlank()) return@launch
            try {
                openPeerConnection(peer).use { conn ->
                    performClientHello(conn, peer)
                    conn.sendJson(
                        FrameType.MESSAGE_RECEIPT,
                        JSONObject().apply {
                            put("status", "seen")
                            put("message_ids", JSONArray(ids))
                            put("ts_ms", System.currentTimeMillis())
                        },
                    )
                    repo.updateMessageStatus(ids, "seen")
                }
            } catch (e: Exception) {
                Log.d(TAG, "Deferred seen receipt for ${peer.name}: ${e.message}")
            }
        }
    }

    fun sendUrisToDevice(peer: DiscoveredDevice, uris: List<Uri>, folderTree: Boolean = false, skipDuplicates: Boolean = false) {
        if (uris.isEmpty()) return
        TransferForegroundService.start(appContext)
        scope.launch {
            val items = scanUris(uris, folderTree)
            if (items.isEmpty()) return@launch
            sendItemsToPeer(peer, items, folderTree, groupId = "", skipDuplicates = skipDuplicates)
        }
    }

    fun forwardTransferToPeers(
        transferId: String,
        peers: List<DiscoveredDevice>,
        groupId: String = "",
        groupName: String = "",
        groupMemberIds: List<String> = emptyList(),
    ) {
        if (peers.isEmpty() || transferId.isBlank()) return
        TransferForegroundService.start(appContext)
        scope.launch {
            val tr = repo.getTransfer(transferId)
            val dbItems = repo.getTransferItems(transferId)
            val sourceItems = mutableListOf<OutgoingSourceItem>()
            var idx = 0

            fun toUriAndSize(pathOrUri: String, fallbackSize: Long): Pair<Uri, Long>? {
                if (pathOrUri.isBlank()) return null
                return if (pathOrUri.startsWith("content://") || pathOrUri.startsWith("file://")) {
                    val uri = Uri.parse(pathOrUri)
                    val (_, queriedSize) = queryDisplayNameAndSize(uri)
                    uri to (if (queriedSize > 0L) queriedSize else fallbackSize)
                } else {
                    val f = File(pathOrUri)
                    if (!f.exists() || !f.isFile) null
                    else Uri.fromFile(f) to (if (f.length() > 0L) f.length() else fallbackSize)
                }
            }

            for (item in dbItems) {
                val resolved = toUriAndSize(item.localPath, item.fileSize) ?: continue
                val rel = PathSanitizer.sanitizeRelativePath(item.relativePath.ifBlank { "file_$idx" })
                val mime = appContext.contentResolver.getType(resolved.first) ?: "application/octet-stream"
                sourceItems.add(
                    OutgoingSourceItem(
                        index = idx++,
                        uri = resolved.first,
                        relativePath = rel,
                        size = resolved.second,
                        mtimeMs = System.currentTimeMillis(),
                        mimeType = mime,
                    ),
                )
            }

            if (sourceItems.isEmpty() && tr != null && tr.localRootPath.isNotBlank()) {
                val resolved = toUriAndSize(tr.localRootPath, tr.fileSize)
                if (resolved != null) {
                    val rel = PathSanitizer.sanitizeRelativePath(tr.fileName.ifBlank { "file_0" })
                    val mime = appContext.contentResolver.getType(resolved.first) ?: "application/octet-stream"
                    sourceItems.add(
                        OutgoingSourceItem(
                            index = 0,
                            uri = resolved.first,
                            relativePath = rel,
                            size = resolved.second,
                            mtimeMs = System.currentTimeMillis(),
                            mimeType = mime,
                        ),
                    )
                }
            }

            if (sourceItems.isEmpty()) return@launch
            val isFolder = tr?.isFolder == true || sourceItems.any { '/' in it.relativePath }
            val allMembers = if (groupName.isNotBlank()) {
                (listOf(settings.deviceId) + groupMemberIds).filter { it.isNotBlank() }.distinct()
            } else emptyList()

            coroutineScope {
                peers.map { peer ->
                    async {
                        sendItemsToPeer(
                            peer = peer,
                            items = sourceItems,
                            isFolder = isFolder,
                            groupId = groupId,
                            groupName = groupName,
                            groupMemberIds = allMembers,
                        )
                    }
                }.awaitAll()
            }
        }
    }

    private fun openSourceInputStream(uri: Uri): Pair<java.io.InputStream?, String> {
        var lastErr = "openInputStream returned null"
        if (uri.scheme == "file") {
            val rawPath = uri.path
            if (rawPath.isNullOrBlank()) return null to "empty file path"
            try {
                val f = File(rawPath)
                if (f.isFile) return FileInputStream(f) to ""
            } catch (e: Exception) {
                lastErr = "${e.javaClass.simpleName}: ${e.message}"
            }
            val decodedPath = try {
                Uri.decode(uri.encodedPath ?: rawPath)
            } catch (_: Exception) {
                rawPath
            }
            if (decodedPath != rawPath) {
                try {
                    val f = File(decodedPath)
                    if (f.isFile) return FileInputStream(f) to ""
                } catch (e: Exception) {
                    lastErr = "${e.javaClass.simpleName}: ${e.message}"
                }
            }
            try {
                appContext.contentResolver.openInputStream(uri)?.let { return it to "" }
            } catch (e: Exception) {
                lastErr = "${e.javaClass.simpleName}: ${e.message}"
            }
            try {
                val filesUri = MediaStore.Files.getContentUri("external")
                @Suppress("DEPRECATION")
                val dataCol = MediaStore.MediaColumns.DATA
                val candidates = listOf(rawPath, decodedPath).distinct()
                for (candidate in candidates) {
                    appContext.contentResolver.query(
                        filesUri,
                        arrayOf(MediaStore.MediaColumns._ID),
                        "$dataCol = ?",
                        arrayOf(candidate),
                        null,
                    )?.use { c ->
                        if (c.moveToFirst()) {
                            val id = c.getLong(0)
                            val msUri = ContentUris.withAppendedId(filesUri, id)
                            appContext.contentResolver.openInputStream(msUri)?.let { return it to "" }
                        }
                    }
                }
            } catch (e: Exception) {
                lastErr = "${e.javaClass.simpleName}: ${e.message}"
            }
            return null to lastErr
        }
        try {
            appContext.contentResolver.openInputStream(uri)?.let { return it to "" }
        } catch (e: Exception) {
            lastErr = "${e.javaClass.simpleName}: ${e.message}"
        }
        try {
            appContext.contentResolver.openFileDescriptor(uri, "r")?.let { pfd ->
                return ParcelFileDescriptor.AutoCloseInputStream(pfd) to ""
            }
        } catch (e: Exception) {
            lastErr = "${e.javaClass.simpleName}: ${e.message}"
        }
        try {
            appContext.contentResolver.openAssetFileDescriptor(uri, "r")?.createInputStream()?.let { return it to "" }
        } catch (e: Exception) {
            lastErr = "${e.javaClass.simpleName}: ${e.message}"
        }
        try {
            @Suppress("DEPRECATION")
            val dataCol = MediaStore.MediaColumns.DATA
            appContext.contentResolver.query(uri, arrayOf(dataCol), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(dataCol)
                    if (idx >= 0 && !c.isNull(idx)) {
                        val f = File(c.getString(idx))
                        if (f.exists() && f.isFile && f.canRead()) {
                            return FileInputStream(f) to ""
                        }
                    }
                }
            }
        } catch (e: Exception) {
            lastErr = "${e.javaClass.simpleName}: ${e.message}"
        }
        return null to lastErr
    }

    fun sendUrisToMultiple(
        peers: List<DiscoveredDevice>,
        uris: List<Uri>,
        folderTree: Boolean = false,
        groupId: String = "",
        groupName: String = "",
        groupMemberIds: List<String> = emptyList(),
        skipDuplicates: Boolean = false,
    ) {
        if (peers.isEmpty() || uris.isEmpty()) return
        TransferForegroundService.start(appContext)
        scope.launch {
            val items = scanUris(uris, folderTree)
            if (items.isEmpty()) return@launch
            val gid = groupId.ifBlank { UUID.randomUUID().toString() }
            val allMembers = if (groupName.isNotBlank()) {
                (listOf(settings.deviceId) + groupMemberIds).filter { it.isNotBlank() }.distinct()
            } else emptyList()
            coroutineScope {
                peers.map { peer ->
                    async { sendItemsToPeer(peer, items, folderTree, gid, groupName, allMembers, skipDuplicates = skipDuplicates) }
                }.awaitAll()
            }
        }
    }

    fun sendTextToMultiple(
        peers: List<DiscoveredDevice>,
        body: String,
        groupId: String,
        groupName: String = "",
        allMemberIds: List<String> = emptyList(),
    ) {
        val text = body.trim()
        if (peers.isEmpty() || text.isEmpty()) return
        val fullMembers = (listOf(settings.deviceId) + allMemberIds).filter { it.isNotBlank() }.distinct()
        scope.launch {
            val ts = System.currentTimeMillis()
            val results = coroutineScope {
                peers.map { peer ->
                    async {
                        try {
                            val msgId = UUID.randomUUID().toString()
                            openPeerConnection(peer).use { conn ->
                                val serverFp = performClientHello(conn, peer)
                                conn.sendJson(
                                    FrameType.TEXT_MESSAGE,
                                    JSONObject().apply {
                                        put("message_id", msgId)
                                        put("body", text)
                                        put("sent_at_ms", ts)
                                        if (groupId.isNotBlank()) {
                                            put("group_id", groupId)
                                            if (groupName.isNotBlank()) {
                                                put("group_name", groupName)
                                                put("group_member_ids", JSONArray(fullMembers))
                                            }
                                        }
                                    },
                                )
                                repo.upsertDevice(
                                    DeviceEntity(
                                        id = peer.id,
                                        deviceName = peer.name,
                                        deviceType = peer.deviceType,
                                        operatingSystem = peer.os,
                                        osVersion = peer.osVersion,
                                        networkAddress = peer.host,
                                        port = peer.port,
                                        publicIdentity = serverFp,
                                        lastSeen = ts,
                                        connectionStatus = "online",
                                    ),
                                )
                                if (groupId.isBlank()) {
                                    repo.addMessage(
                                        MessageEntity(
                                            id = msgId,
                                            conversationId = "conv:${peer.id}",
                                            deviceId = peer.id,
                                            direction = "outgoing",
                                            messageType = "text",
                                            body = text,
                                            createdAt = ts,
                                        ),
                                    )
                                }
                            }
                            true
                        } catch (e: Exception) {
                            Log.w(TAG, "Group text failed for ${peer.name}", e)
                            false
                        }
                    }
                }.awaitAll()
            }
            repo.addGroupMessage(
                GroupMessageEntity(
                    id = UUID.randomUUID().toString(),
                    groupId = groupId,
                    body = text,
                    sentCount = results.count { it },
                    createdAt = ts,
                ),
            )
        }
    }

    private suspend fun sendItemsToPeer(
        peer: DiscoveredDevice,
        items: List<OutgoingSourceItem>,
        isFolder: Boolean,
        groupId: String,
        groupName: String = "",
        groupMemberIds: List<String> = emptyList(),
        skipDuplicates: Boolean = false,
    ) {
        val transferId = UUID.randomUUID().toString()
        val totalSize = items.sumOf { it.size }
        val displayName = when {
            isFolder -> "${items.first().relativePath.substringBefore('/')} (${items.size} files)"
            items.size == 1 -> items.first().relativePath
            else -> "${items.size} files"
        }
        val control = TransferControl()
        controls[transferId] = control
        _activeCount.value = controls.size
        acquireHighPerfWifiLock()

        val entity = TransferEntity(
            transferId = transferId,
            fileName = displayName,
            fileSize = totalSize,
            direction = "outgoing",
            status = TransferStatus.QUEUED.wire,
            sourceDevice = settings.deviceId,
            destinationDevice = peer.id,
            groupId = groupId,
            isFolder = isFolder,
            itemCount = items.size,
            localRootPath = if (!isFolder && items.size == 1) items.first().uri.toString() else "",
        )
        retrySpecs[transferId] = Triple(peer, items.map { it.uri }, isFolder)
        repo.upsertTransfer(entity)
        repo.upsertTransferItems(
            items.map { it ->
                TransferItemEntity(
                    transferId = transferId,
                    itemIndex = it.index,
                    relativePath = it.relativePath,
                    fileSize = it.size,
                    transferredBytes = 0L,
                    status = "pending",
                    localPath = it.uri.toString(),
                )
            },
        )
        repo.addMessage(
            MessageEntity(
                id = "trmsg:$transferId",
                conversationId = "conv:${peer.id}",
                deviceId = peer.id,
                direction = "outgoing",
                messageType = "transfer",
                body = displayName,
                transferId = transferId,
            ),
        )
        emitProgress(entity, TransferStatus.QUEUED, 0.0, 0.0)
        var totalSent = 0L

        try {
            semaphore.withPermit {
                if (control.cancelled.get()) {
                    finishTransfer(entity, TransferStatus.CANCELLED, "Cancelled")
                    return
                }
                emitProgress(entity, TransferStatus.CONNECTING, 0.0, 0.0)
                openPeerConnection(peer).use { conn ->
                    performClientHello(conn, peer)
                    val offer = JSONObject().apply {
                        put("transfer_id", transferId)
                        put("group_id", groupId)
                        if (groupName.isNotBlank()) {
                            put("group_name", groupName)
                            put("group_member_ids", JSONArray(groupMemberIds))
                        }
                        put("display_name", displayName)
                        put("is_folder", isFolder)
                        put("resume", false)
                        put("skip_duplicates", skipDuplicates)
                        put("skip_checksum", !settings.verifySha256)
                        put("total_size", totalSize)
                        put("item_count", items.size)
                        val prefChunk = when {
                            totalSize >= 8L * 1024L * 1024L -> 4 * 1024 * 1024
                            totalSize >= 2L * 1024L * 1024L -> 2 * 1024 * 1024
                            else -> KspConstants.DEFAULT_CHUNK_SIZE_BYTES
                        }
                        put("chunk_size", prefChunk)
                        put(
                            "items",
                            JSONArray().apply {
                                items.forEach { it ->
                                    put(
                                        JSONObject().apply {
                                            put("index", it.index)
                                            put("relative_path", it.relativePath)
                                            put("size", it.size)
                                            put("mtime_ms", it.mtimeMs)
                                            put("mime_type", it.mimeType)
                                        },
                                    )
                                }
                            },
                        )
                    }
                    emitProgress(entity, TransferStatus.AWAITING_APPROVAL, 0.0, 0.0)
                    conn.sendJson(FrameType.TRANSFER_OFFER, offer)

                    val resp = conn.recvFrame()
                    if (resp.type == FrameType.TRANSFER_REJECT) {
                        val reason = resp.asJson().optString("reason", "Rejected by recipient")
                        finishTransfer(entity, TransferStatus.REJECTED, reason)
                        return
                    }
                    if (resp.type != FrameType.TRANSFER_ACCEPT) {
                        finishTransfer(entity, TransferStatus.FAILED, "Unexpected response: ${resp.type}")
                        return
                    }

                    val acceptJson = resp.asJson()
                    val prefChunk = when {
                        totalSize >= 8L * 1024L * 1024L -> 4 * 1024 * 1024
                        totalSize >= 2L * 1024L * 1024L -> 2 * 1024 * 1024
                        else -> KspConstants.DEFAULT_CHUNK_SIZE_BYTES
                    }
                    val chunkSize = minOf(
                        prefChunk,
                        acceptJson.optInt("chunk_size", prefChunk),
                    ).coerceIn(KspConstants.MIN_CHUNK_SIZE_BYTES, KspConstants.MAX_CHUNK_SIZE_BYTES)
                    val skipChecksum = !settings.verifySha256 || acceptJson.optBoolean("skip_checksum", false)

                    val transferStartNs = System.nanoTime()
                    var winStart = transferStartNs
                    var winBytes = 0L
                    var emaSpeed = 0.0
                    var lastEmit = 0L

                    for (item in items) {
                        if (control.cancelled.get()) {
                            conn.sendJson(FrameType.TRANSFER_CANCEL, JSONObject().put("transfer_id", transferId))
                            finishTransfer(entity, TransferStatus.CANCELLED, "Cancelled")
                            return
                        }
                        conn.sendJson(
                            FrameType.FILE_START,
                            JSONObject().apply {
                                put("transfer_id", transferId)
                                put("item_index", item.index)
                                put("offset", 0L)
                                put("size", item.size)
                            },
                        )

                        val digest = if (skipChecksum) null else MessageDigest.getInstance("SHA-256")
                        var itemBytesSent = 0L
                        val (openedStream, openErr) = openSourceInputStream(item.uri)
                        (openedStream ?: throw IllegalStateException("Cannot open media (${item.relativePath}): $openErr")).use { rawInput ->
                            val input = java.io.BufferedInputStream(rawInput, 2 * 1024 * 1024)
                            val freeSendBufs = Channel<ByteArray>(capacity = 3)
                            repeat(3) { freeSendBufs.trySend(ByteArray(chunkSize)) }
                            val sendQueue = Channel<OutgoingChunk>(capacity = 3)
                            val readerError = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)

                            val readerJob = scope.launch(Dispatchers.IO) {
                                var readOffset = 0L
                                try {
                                    while (!control.cancelled.get()) {
                                        val buf = freeSendBufs.receive()
                                        var filled = 0
                                        while (filled < buf.size) {
                                            val r = input.read(buf, filled, buf.size - filled)
                                            if (r <= 0) break
                                            filled += r
                                        }
                                        if (filled <= 0) {
                                            freeSendBufs.trySend(buf)
                                            break
                                        }
                                        digest?.update(buf, 0, filled)
                                        sendQueue.send(OutgoingChunk(readOffset, filled, buf))
                                        readOffset += filled
                                    }
                                } catch (t: Throwable) {
                                    if (t !is kotlinx.coroutines.CancellationException) {
                                        readerError.set(t)
                                    }
                                } finally {
                                    sendQueue.close()
                                }
                            }

                            try {
                                for (chunk in sendQueue) {
                                    if (control.cancelled.get()) {
                                        freeSendBufs.trySend(chunk.buf)
                                        conn.sendJson(FrameType.TRANSFER_CANCEL, JSONObject().put("transfer_id", transferId))
                                        finishTransfer(entity, TransferStatus.CANCELLED, "Cancelled")
                                        return
                                    }
                                    if (control.paused.get()) {
                                        conn.sendJson(FrameType.TRANSFER_PAUSE, JSONObject().put("transfer_id", transferId))
                                        emitProgress(entity.copy(transferredBytes = totalSent), TransferStatus.PAUSED, emaSpeed, 0.0)
                                        control.resumeDeferred.await()
                                        if (control.cancelled.get()) {
                                            freeSendBufs.trySend(chunk.buf)
                                            conn.sendJson(FrameType.TRANSFER_CANCEL, JSONObject().put("transfer_id", transferId))
                                            finishTransfer(entity, TransferStatus.CANCELLED, "Cancelled")
                                            return
                                        }
                                        conn.sendJson(FrameType.TRANSFER_RESUME, JSONObject().put("transfer_id", transferId))
                                        winStart = System.nanoTime()
                                        winBytes = 0L
                                    }

                                    conn.sendFileChunk(item.index, chunk.offset, chunk.buf, chunk.len)
                                    val len = chunk.len
                                    freeSendBufs.trySend(chunk.buf)
                                    itemBytesSent += len
                                    totalSent += len
                                    winBytes += len

                                    val now = System.nanoTime()
                                    val dtSec = (now - winStart) / 1e9
                                    if (dtSec >= 0.15) {
                                        val inst = winBytes / dtSec
                                        emaSpeed = if (emaSpeed <= 0.0) inst else 0.35 * inst + 0.65 * emaSpeed
                                        winStart = now
                                        winBytes = 0L
                                    }
                                    if (now - lastEmit >= 75_000_000L) {
                                        lastEmit = now
                                        val eta = if (emaSpeed > 1.0) (totalSize - totalSent) / emaSpeed else 0.0
                                        emitProgress(
                                            entity.copy(transferredBytes = totalSent),
                                            TransferStatus.TRANSFERRING,
                                            emaSpeed,
                                            eta,
                                        )
                                    }
                                }
                                readerJob.join()
                                readerError.get()?.let { throw it }
                            } finally {
                                readerJob.cancel()
                                sendQueue.close()
                                freeSendBufs.close()
                            }
                        }

                        val shaHex = digest?.digest()?.joinToString("") { "%02x".format(it) }.orEmpty()
                        conn.flush()
                        conn.sendJson(
                            FrameType.FILE_END,
                            JSONObject().apply {
                                put("transfer_id", transferId)
                                put("item_index", item.index)
                                put("size", maxOf(item.size, itemBytesSent))
                                put("sha256", shaHex)
                                if (skipChecksum) put("checksum_skipped", true)
                            },
                        )
                        val ack = conn.recvFrame()
                        if (ack.type != FrameType.FILE_ACK || ack.asJson().optString("status") != "ok") {
                            throw IllegalStateException("Peer did not acknowledge item ${item.relativePath}")
                        }
                        repo.upsertTransferItems(
                            listOf(
                                TransferItemEntity(
                                    transferId = transferId,
                                    itemIndex = item.index,
                                    relativePath = item.relativePath,
                                    fileSize = item.size,
                                    transferredBytes = item.size,
                                    checksum = shaHex,
                                    status = "completed",
                                    localPath = item.uri.toString(),
                                ),
                            ),
                        )
                    }

                    conn.sendJson(
                        FrameType.TRANSFER_COMPLETE,
                        JSONObject().apply {
                            put("transfer_id", transferId)
                            put("items_completed", items.size)
                            put("bytes_transferred", totalSent)
                        },
                    )
                    val elapsedSec = maxOf(0.05, (System.nanoTime() - transferStartNs) / 1e9)
                    val avgSpeed = if (totalSent > 0L) totalSent.toDouble() / elapsedSec else 0.0
                    finishTransfer(
                        entity.copy(
                            transferredBytes = totalSent,
                            progress = 100.0,
                            completedAt = System.currentTimeMillis(),
                        ),
                        TransferStatus.COMPLETED,
                        "",
                        finalSpeed = avgSpeed,
                        finalDurationOrEta = elapsedSec,
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Outgoing transfer failed", e)
            val msg = when (e) {
                is java.net.SocketTimeoutException,
                is java.net.ConnectException,
                is java.net.NoRouteToHostException,
                -> "Cannot reach ${peer.name} (${peer.host}:${peer.port}). Allow TCP 47890 in Windows Firewall."
                else -> "${e.javaClass.simpleName}: ${e.message ?: "Transfer error"}"
            }
            finishTransfer(entity.copy(transferredBytes = totalSent), TransferStatus.FAILED, msg)
        } finally {
            controls.remove(transferId)
            _activeCount.value = controls.size
            releaseHighPerfWifiLock()
            if (controls.isEmpty()) {
                TransferForegroundService.stop(appContext)
            }
        }
    }

    suspend fun handleIncomingConnection(conn: KspConnection) {
        val helloFrame = conn.recvFrame()
        if (helloFrame.type != FrameType.HELLO) {
            conn.sendJson(FrameType.ERROR, JSONObject().put("message", "Expected HELLO"))
            return
        }
        val hello = helloFrame.asJson()
        val verifiedFp = try {
            DeviceIdentity.verifyClientAuth(
                serverCertDer = identity.certDer,
                clientCertDerB64 = hello.optString("cert_der_b64"),
                clientNonceHex = hello.optString("client_nonce"),
                authSignatureB64 = hello.optString("auth_signature_b64"),
                claimedFingerprint = hello.optString("fingerprint"),
            )
        } catch (e: Exception) {
            conn.sendJson(FrameType.ERROR, JSONObject().put("message", "Auth failed: ${e.message}"))
            return
        }

        val devId = hello.optString("device_id")
        val existing = repo.getDevice(devId)
        if (existing != null) {
            if (existing.trustStatus == TrustStatus.BLOCKED.wire) {
                conn.sendJson(FrameType.ERROR, JSONObject().put("message", "Blocked"))
                return
            }
            if (existing.trustStatus == TrustStatus.TRUSTED.wire &&
                existing.publicIdentity.length == 64 &&
                existing.publicIdentity != verifiedFp
            ) {
                conn.sendJson(
                    FrameType.ERROR,
                    JSONObject().put("message", "Certificate mismatch (app reinstalled?). Untrust and re-trust this device."),
                )
                return
            }
        }

        val sender = repo.upsertDevice(
            DeviceEntity(
                id = devId,
                deviceName = hello.optString("device_name", "Device"),
                deviceType = hello.optString("device_type", "unknown"),
                operatingSystem = hello.optString("os", "unknown"),
                osVersion = hello.optString("os_version", ""),
                networkAddress = conn.peerHost,
                port = hello.optInt("port", KspConstants.DEFAULT_TCP_PORT),
                publicIdentity = verifiedFp,
                lastSeen = System.currentTimeMillis(),
                connectionStatus = "online",
                trustStatus = existing?.trustStatus ?: TrustStatus.UNKNOWN.wire,
            ),
        )
        val helloAvatar = hello.optString("avatar_b64", "")
        if (helloAvatar.isNotBlank()) {
            AvatarStore.savePeerAvatarBase64(appContext, sender.id, helloAvatar)
        }
        val helloCover = hello.optString("cover_b64", "")
        if (helloCover.isNotBlank()) {
            AvatarStore.savePeerCoverBase64(appContext, sender.id, helloCover)
        }
        if (hello.has("bio")) {
            AvatarStore.savePeerBio(appContext, sender.id, hello.optString("bio", ""))
        }
        val discoveredSender = DiscoveredDevice(
            id = sender.id,
            name = sender.deviceName,
            deviceType = sender.deviceType,
            os = sender.operatingSystem,
            osVersion = sender.osVersion,
            host = sender.networkAddress,
            port = sender.port,
            fingerprintPreview = sender.publicIdentity.take(16),
            lastSeenMs = sender.lastSeen,
            online = true,
            source = "direct",
        )
        onPeerDiscovered?.invoke(discoveredSender)

        conn.sendJson(FrameType.HELLO_ACK, buildHelloJson(serverCertDer = null))
        if (needsPeerSync(sender.id)) {
            flushPendingMessages(discoveredSender)
        }

        while (!conn.isClosed) {
            val frame = try {
                conn.recvFrame()
            } catch (_: Exception) {
                break
            }
            when (frame.type) {
                FrameType.PING -> conn.sendJson(FrameType.PONG, frame.asJson())
                FrameType.PROFILE_SYNC -> {
                    val obj = frame.asJson()
                    val newName = obj.optString("device_name", "").trim()
                    if (newName.isNotEmpty()) {
                        repo.renameDevice(sender.id, newName.take(48))
                    }
                    if (obj.has("avatar_b64")) {
                        AvatarStore.savePeerAvatarBase64(appContext, sender.id, obj.optString("avatar_b64", ""))
                    }
                    if (obj.has("cover_b64")) {
                        AvatarStore.savePeerCoverBase64(appContext, sender.id, obj.optString("cover_b64", ""))
                    }
                    if (obj.has("bio")) {
                        AvatarStore.savePeerBio(appContext, sender.id, obj.optString("bio", ""))
                    }
                }
                FrameType.GROUP_SYNC -> {
                    val obj = frame.asJson()
                    val gid = obj.optString("group_id", "")
                    val action = obj.optString("action", "upsert")
                    if (gid.isNotBlank()) {
                        if (action == "delete") {
                            repo.deleteGroup(gid)
                        } else {
                            upsertSyncedGroup(
                                groupId = gid,
                                name = obj.optString("name", ""),
                                memberIdsArr = obj.optJSONArray("member_ids"),
                                senderId = sender.id,
                                updatedAtMs = obj.optLong("updated_at_ms", System.currentTimeMillis()),
                            )
                        }
                    }
                }
                FrameType.TEXT_MESSAGE -> {
                    val obj = frame.asJson()
                    val msgId = obj.optString("message_id", UUID.randomUUID().toString())
                    val body = obj.optString("body")
                    val ts = obj.optLong("sent_at_ms", System.currentTimeMillis())
                    val gid = obj.optString("group_id", "")
                    if (gid.isNotBlank()) {
                        val gname = obj.optString("group_name", "")
                        if (gname.isNotBlank()) {
                            upsertSyncedGroup(
                                groupId = gid,
                                name = gname,
                                memberIdsArr = obj.optJSONArray("group_member_ids"),
                                senderId = sender.id,
                                updatedAtMs = ts,
                            )
                        }
                        repo.addGroupMessage(
                            GroupMessageEntity(
                                id = msgId,
                                groupId = gid,
                                body = "${sender.deviceName}\n$body",
                                sentCount = -1,
                                createdAt = ts,
                            ),
                        )
                    } else {
                        repo.addMessage(
                            MessageEntity(
                                id = msgId,
                                conversationId = "conv:${sender.id}",
                                deviceId = sender.id,
                                direction = "incoming",
                                messageType = "text",
                                body = body,
                                status = "delivered",
                                createdAt = ts,
                            ),
                        )
                    }
                }
                FrameType.MESSAGE_RECEIPT -> {
                    val obj = frame.asJson()
                    val status = obj.optString("status", "").trim().lowercase()
                    val arr = obj.optJSONArray("message_ids")
                    if ((status == "delivered" || status == "seen") && arr != null) {
                        val ids = (0 until arr.length()).mapNotNull { i ->
                            arr.optString(i).takeIf { it.isNotBlank() }
                        }
                        if (ids.isNotEmpty()) {
                            repo.updateMessageStatus(ids, status)
                        }
                    }
                }
                FrameType.TYPING_INDICATOR -> {
                    val isTyping = frame.asJson().optBoolean("typing", false)
                    typingExpiryJobs.remove(sender.id)?.cancel()
                    if (isTyping) {
                        _typingPeers.value = _typingPeers.value + sender.id
                        typingExpiryJobs[sender.id] = scope.launch {
                            kotlinx.coroutines.delay(5000L)
                            _typingPeers.value = _typingPeers.value - sender.id
                            typingExpiryJobs.remove(sender.id)
                        }
                    } else {
                        _typingPeers.value = _typingPeers.value - sender.id
                    }
                }
                FrameType.MESSAGE_DELETE -> {
                    val arr = frame.asJson().optJSONArray("message_ids")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val mid = arr.optString(i)
                            if (mid.isNotBlank()) repo.deleteMessage(mid)
                        }
                    }
                }
                FrameType.TRANSFER_OFFER -> handleIncomingOffer(conn, sender, frame.asJson())
                FrameType.CALL_INVITE -> {
                    val handler = onCallInvite
                    if (handler != null) {
                        handler(conn, sender, frame.asJson())
                    } else {
                        conn.sendJson(
                            FrameType.CALL_REJECT,
                            JSONObject().put("call_id", frame.asJson().optString("call_id")).put("reason", "Unavailable"),
                        )
                    }
                    break
                }
                else -> Unit
            }
        }
    }

    private suspend fun handleIncomingOffer(conn: KspConnection, sender: DeviceEntity, offer: JSONObject) {
        val transferId = offer.optString("transfer_id", UUID.randomUUID().toString())
        val totalSize = offer.optLong("total_size", 0L)
        val displayName = offer.optString("display_name", "Files")
        val isFolder = offer.optBoolean("is_folder", false)
        val itemsArr = offer.optJSONArray("items") ?: JSONArray()
        val incomingGroupId = offer.optString("group_id", "")
        val incomingGroupName = offer.optString("group_name", "")
        if (incomingGroupId.isNotBlank() && incomingGroupName.isNotBlank()) {
            upsertSyncedGroup(
                groupId = incomingGroupId,
                name = incomingGroupName,
                memberIdsArr = offer.optJSONArray("group_member_ids"),
                senderId = sender.id,
                updatedAtMs = System.currentTimeMillis(),
            )
        }

        val needPrompt = !(sender.trustStatus == TrustStatus.TRUSTED.wire && settings.autoAcceptTrusted) &&
            settings.askBeforeReceiving

        if (needPrompt) {
            val decision = CompletableDeferred<Triple<Boolean, Boolean, Boolean>>()
            notifications.notifyIncomingRequest(transferId, sender.deviceName, displayName, totalSize)
            _pendingApproval.value = IncomingTransferRequest(
                transferId = transferId,
                senderId = sender.id,
                senderName = sender.deviceName,
                senderFingerprint = sender.publicIdentity,
                displayName = displayName,
                totalSize = totalSize,
                itemCount = itemsArr.length(),
                isFolder = isFolder,
                onDecision = { accepted, trust, block ->
                    _pendingApproval.value = null
                    decision.complete(Triple(accepted, trust, block))
                },
            )
            val (accepted, trust, block) = decision.await()
            if (block) {
                repo.setTrust(sender.id, TrustStatus.BLOCKED, sender.publicIdentity)
                conn.sendJson(FrameType.TRANSFER_REJECT, JSONObject().put("transfer_id", transferId).put("reason", "Blocked"))
                return
            }
            if (accepted && trust) {
                repo.setTrust(sender.id, TrustStatus.TRUSTED, sender.publicIdentity)
            }
            if (!accepted) {
                conn.sendJson(FrameType.TRANSFER_REJECT, JSONObject().put("transfer_id", transferId).put("reason", "Declined"))
                return
            }
        }

        TransferForegroundService.start(appContext)
        val control = TransferControl()
        controls[transferId] = control
        _activeCount.value = controls.size
        acquireHighPerfWifiLock()

        var entity = TransferEntity(
            transferId = transferId,
            fileName = displayName,
            fileSize = totalSize,
            direction = "incoming",
            status = TransferStatus.TRANSFERRING.wire,
            sourceDevice = sender.id,
            destinationDevice = settings.deviceId,
            groupId = incomingGroupId,
            isFolder = isFolder,
            itemCount = itemsArr.length(),
            localRootPath = "",
        )
        repo.upsertTransfer(entity)
        repo.addMessage(
            MessageEntity(
                id = "trmsg:$transferId",
                conversationId = "conv:${sender.id}",
                deviceId = sender.id,
                direction = "incoming",
                messageType = "transfer",
                body = displayName,
                transferId = transferId,
            ),
        )

        val itemMap = (0 until itemsArr.length()).associate { i ->
            val obj = itemsArr.getJSONObject(i)
            obj.getInt("index") to obj
        }

        var openRaf: RandomAccessFile? = null
        var openBos: java.io.BufferedOutputStream? = null
        var openDirectTarget: DirectPendingTarget? = null
        var openPartFile: File? = null
        var openDigest: MessageDigest? = null
        var openMeta: JSONObject? = null
        var receivedTotal = 0L
        val itemBytes = mutableMapOf<Int, Long>()
        var winStart = System.nanoTime()
        var winBytes = 0L
        var emaSpeed = 0.0
        var lastEmit = 0L
        val transferStartNs = System.nanoTime()
        val skipDuplicates = offer.optBoolean("skip_duplicates", false)
        val skipChecksum = !settings.verifySha256 || offer.optBoolean("skip_checksum", false)

        // 4-slot reusable buffer pool + async writer coroutine so socket reads NEVER block on flash I/O or SHA-256
        val negotiatedChunk = offer.optInt("chunk_size", 4 * 1024 * 1024)
            .coerceIn(KspConstants.MIN_CHUNK_SIZE_BYTES, KspConstants.MAX_CHUNK_SIZE_BYTES)
        val slotSize = maxOf(negotiatedChunk, 4 * 1024 * 1024)
        val freeBuffers = Channel<ByteArray>(capacity = 4)
        repeat(4) { freeBuffers.trySend(ByteArray(slotSize)) }
        val writeQueue = Channel<IncomingWriteOp>(capacity = 4)
        var writerError: Throwable? = null
        val writerJob: Job = scope.launch(Dispatchers.IO) {
            try {
                for (op in writeQueue) {
                    when (op) {
                        is IncomingWriteOp.Chunk -> {
                            try {
                                val digest = openDigest
                                val direct = openDirectTarget
                                val bos = openBos
                                when {
                                    direct != null -> direct.outputStream.write(op.buf, 0, op.len)
                                    bos != null -> bos.write(op.buf, 0, op.len)
                                    else -> {
                                        val raf = openRaf ?: error("Chunk without FILE_START")
                                        if (raf.filePointer != op.offset) raf.seek(op.offset)
                                        raf.write(op.buf, 0, op.len)
                                    }
                                }
                                digest?.update(op.buf, 0, op.len)
                            } finally {
                                freeBuffers.trySend(op.buf)
                            }
                        }
                        is IncomingWriteOp.Flush -> {
                            op.done.complete(Unit)
                        }
                    }
                }
            } catch (t: Throwable) {
                writerError = t
            }
        }

        try {
            conn.sendJson(
                FrameType.TRANSFER_ACCEPT,
                JSONObject().apply {
                    put("transfer_id", transferId)
                    put("chunk_size", negotiatedChunk)
                    put("skip_checksum", skipChecksum)
                },
            )
            emitProgress(entity, TransferStatus.TRANSFERRING, 0.0, 0.0)

            while (true) {
                writerError?.let { throw it }
                if (control.cancelled.get()) {
                    conn.sendJson(FrameType.TRANSFER_CANCEL, JSONObject().put("transfer_id", transferId))
                    finishTransfer(entity, TransferStatus.CANCELLED, "Cancelled")
                    return
                }
                val scratch = freeBuffers.receive()
                val incoming = try {
                    conn.recvFrameOrChunk(scratch)
                } catch (e: Exception) {
                    freeBuffers.trySend(scratch)
                    throw e
                }
                if (incoming is ReceivedIncoming.ChunkData) {
                    writeQueue.send(IncomingWriteOp.Chunk(incoming.offset, incoming.dataLen, incoming.buffer))
                    itemBytes[incoming.itemIndex] = incoming.offset + incoming.dataLen
                    receivedTotal = itemBytes.values.sum()
                    winBytes += incoming.dataLen

                    val now = System.nanoTime()
                    val dtSec = (now - winStart) / 1e9
                    if (dtSec >= 0.15) {
                        val inst = winBytes / dtSec
                        emaSpeed = if (emaSpeed <= 0.0) inst else 0.35 * inst + 0.65 * emaSpeed
                        winStart = now
                        winBytes = 0L
                    }
                    if (now - lastEmit >= 75_000_000L) {
                        lastEmit = now
                        val eta = if (emaSpeed > 1.0) (totalSize - receivedTotal) / emaSpeed else 0.0
                        emitProgress(
                            entity.copy(transferredBytes = receivedTotal),
                            TransferStatus.TRANSFERRING,
                            emaSpeed,
                            eta,
                        )
                    }
                    continue
                }
                freeBuffers.trySend(scratch)
                val frame = (incoming as ReceivedIncoming.ControlFrame).frame
                when (frame.type) {
                    FrameType.RESUME_QUERY -> {
                        val resumeArr = JSONArray()
                        itemMap.forEach { (idx, _) ->
                            val part = DownloadStorage.getPartFile(appContext, transferId, idx)
                            if (part.exists() && part.length() > 0L) {
                                val prefix = computeSha256(part, part.length())
                                resumeArr.put(
                                    JSONObject().apply {
                                        put("index", idx)
                                        put("received_bytes", part.length())
                                        put("prefix_sha256", prefix)
                                        put("completed", false)
                                    },
                                )
                            }
                        }
                        conn.sendJson(
                            FrameType.RESUME_STATE,
                            JSONObject().put("transfer_id", transferId).put("resume_items", resumeArr),
                        )
                    }
                    FrameType.FILE_START -> {
                        val data = frame.asJson()
                        val idx = data.getInt("item_index")
                        val offset = data.optLong("offset", 0L)
                        val meta = itemMap[idx] ?: error("Unknown item index $idx")
                        val digest = if (skipChecksum) null else MessageDigest.getInstance("SHA-256")
                        openDirectTarget?.let { DownloadStorage.abortDirectMediaStoreTarget(appContext, it) }
                        openDirectTarget = null
                        openBos?.close()
                        openBos = null
                        openRaf?.close()
                        openRaf = null
                        openPartFile = null

                        // Zero-copy direct MediaStore IS_PENDING=1 stream on Android 10+ when offset=0
                        val direct = if (offset == 0L && !skipDuplicates) {
                            DownloadStorage.openDirectMediaStoreTarget(
                                context = appContext,
                                settings = settings,
                                relativePath = meta.getString("relative_path"),
                                mimeType = meta.optString("mime_type", ""),
                            )
                        } else null

                        if (direct != null) {
                            openDirectTarget = direct
                        } else {
                            val partFile = DownloadStorage.getPartFile(appContext, transferId, idx)
                            partFile.parentFile?.mkdirs()
                            if (offset > 0 && partFile.length() >= offset) {
                                val raf = RandomAccessFile(partFile, "rw")
                                raf.setLength(offset)
                                if (digest != null) {
                                    raf.seek(0)
                                    hashPrefixInto(raf, offset, digest)
                                }
                                raf.seek(offset)
                                openRaf = raf
                            } else {
                                openBos = java.io.BufferedOutputStream(java.io.FileOutputStream(partFile), 4 * 1024 * 1024)
                            }
                            openPartFile = partFile
                        }
                        openDigest = digest
                        openMeta = meta
                        itemBytes[idx] = offset
                        receivedTotal = itemBytes.values.sum()
                    }
                    FrameType.FILE_CHUNK -> {
                        val chunk = KspProtocol.decodeChunkPayload(frame.payload)
                        val barrier = CompletableDeferred<Unit>()
                        writeQueue.send(IncomingWriteOp.Flush(barrier))
                        barrier.await()
                        val digest = openDigest
                        val direct = openDirectTarget
                        val bos = openBos
                        when {
                            direct != null -> direct.outputStream.write(chunk.data)
                            bos != null -> bos.write(chunk.data)
                            else -> {
                                val raf = openRaf ?: error("Chunk without FILE_START")
                                if (raf.filePointer != chunk.offset) raf.seek(chunk.offset)
                                raf.write(chunk.data)
                            }
                        }
                        digest?.update(chunk.data)
                        itemBytes[chunk.itemIndex] = chunk.offset + chunk.data.size
                        receivedTotal = itemBytes.values.sum()
                        winBytes += chunk.data.size
                    }
                    FrameType.FILE_END -> {
                        val barrier = CompletableDeferred<Unit>()
                        writeQueue.send(IncomingWriteOp.Flush(barrier))
                        barrier.await()
                        writerError?.let { throw it }

                        val endData = frame.asJson()
                        val expectedSha = endData.optString("sha256").lowercase()
                        val meta = openMeta ?: error("FILE_END without active item")
                        val digest = openDigest
                        val direct = openDirectTarget
                        val partFile = openPartFile
                        openBos?.flush()
                        openBos?.close()
                        openBos = null
                        openRaf?.close()
                        openRaf = null

                        val actualSha = digest?.digest()?.joinToString("") { "%02x".format(it) }.orEmpty()
                        if (expectedSha.isNotEmpty() && actualSha.isNotEmpty() && actualSha != expectedSha) {
                            if (direct != null) {
                                DownloadStorage.abortDirectMediaStoreTarget(appContext, direct)
                                openDirectTarget = null
                            }
                            partFile?.delete()
                            conn.sendJson(
                                FrameType.FILE_ACK,
                                JSONObject().put("transfer_id", transferId).put("status", "error").put("reason", "SHA-256 mismatch"),
                            )
                            throw SecurityException("SHA-256 mismatch on ${meta.getString("relative_path")}")
                        }

                        val published = if (direct != null) {
                            openDirectTarget = null
                            DownloadStorage.commitDirectMediaStoreTarget(appContext, direct)
                        } else {
                            DownloadStorage.publishVerifiedFile(
                                context = appContext,
                                settings = settings,
                                partFile = partFile ?: error("Missing part file"),
                                relativePath = meta.getString("relative_path"),
                                mimeType = meta.optString("mime_type", ""),
                                mtimeMs = meta.optLong("mtime_ms", 0L),
                                skipDuplicates = skipDuplicates,
                            )
                        }
                        if (entity.itemCount == 1) {
                            entity = entity.copy(localRootPath = published.uriOrPath, fileName = published.displayName)
                            repo.upsertTransfer(entity)
                        }
                        val idx = meta.getInt("index")
                        repo.upsertTransferItems(
                            listOf(
                                TransferItemEntity(
                                    transferId = transferId,
                                    itemIndex = idx,
                                    relativePath = meta.getString("relative_path"),
                                    fileSize = meta.getLong("size"),
                                    transferredBytes = meta.getLong("size"),
                                    checksum = actualSha,
                                    status = "completed",
                                    localPath = published.uriOrPath,
                                ),
                            ),
                        )
                        conn.sendJson(
                            FrameType.FILE_ACK,
                            JSONObject().put("transfer_id", transferId).put("item_index", idx).put("status", "ok").put("sha256", actualSha),
                        )
                        openPartFile = null
                        openDigest = null
                        openMeta = null
                    }
                    FrameType.TRANSFER_PAUSE -> emitProgress(entity.copy(transferredBytes = receivedTotal), TransferStatus.PAUSED, 0.0, 0.0)
                    FrameType.TRANSFER_RESUME -> {
                        winStart = System.nanoTime()
                        winBytes = 0L
                        emitProgress(entity.copy(transferredBytes = receivedTotal), TransferStatus.TRANSFERRING, emaSpeed, 0.0)
                    }
                    FrameType.TRANSFER_CANCEL -> {
                        finishTransfer(entity.copy(transferredBytes = receivedTotal), TransferStatus.CANCELLED, "Cancelled by sender")
                        return
                    }
                    FrameType.TRANSFER_COMPLETE -> {
                        val elapsedSec = maxOf(0.05, (System.nanoTime() - transferStartNs) / 1e9)
                        val avgSpeed = if (receivedTotal > 0L) receivedTotal.toDouble() / elapsedSec else 0.0
                        finishTransfer(
                            entity.copy(
                                transferredBytes = receivedTotal,
                                progress = 100.0,
                                completedAt = System.currentTimeMillis(),
                            ),
                            TransferStatus.COMPLETED,
                            "",
                            finalSpeed = avgSpeed,
                            finalDurationOrEta = elapsedSec,
                        )
                        return
                    }
                    else -> Unit
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Incoming transfer failed", e)
            finishTransfer(entity.copy(transferredBytes = receivedTotal), TransferStatus.FAILED, e.message ?: "Receive failed")
        } finally {
            writeQueue.close()
            writerJob.cancel()
            openDirectTarget?.let { DownloadStorage.abortDirectMediaStoreTarget(appContext, it) }
            try {
                openBos?.close()
            } catch (_: Exception) {
            }
            try {
                openRaf?.close()
            } catch (_: Exception) {
            }
            controls.remove(transferId)
            _activeCount.value = controls.size
            releaseHighPerfWifiLock()
            if (controls.isEmpty()) {
                TransferForegroundService.stop(appContext)
            }
        }
    }

    suspend fun openAuthenticatedConnection(peer: DiscoveredDevice): KspConnection {
        val conn = openPeerConnection(peer)
        try {
            performClientHello(conn, peer)
            return conn
        } catch (e: Exception) {
            conn.close()
            throw e
        }
    }

    private suspend fun performClientHello(conn: KspConnection, peer: DiscoveredDevice): String {
        val serverCertDer = conn.peerCertDer
        val serverFp = DeviceIdentity.computeFingerprint(serverCertDer)
        val stored = repo.getDevice(peer.id)
        if (stored != null) {
            if (stored.trustStatus == TrustStatus.BLOCKED.wire) {
                throw SecurityException("Device ${peer.name} is blocked")
            }
            if (stored.trustStatus == TrustStatus.TRUSTED.wire &&
                stored.publicIdentity.length == 64 &&
                stored.publicIdentity != serverFp
            ) {
                throw SecurityException("Certificate fingerprint mismatch for trusted device ${peer.name}")
            }
        }
        conn.sendJson(FrameType.HELLO, buildHelloJson(serverCertDer))
        val ack = conn.recvFrame()
        if (ack.type == FrameType.ERROR) {
            throw SecurityException(ack.asJson().optString("message", "Rejected by peer"))
        }
        if (ack.type != FrameType.HELLO_ACK) {
            throw IllegalStateException("Expected HELLO_ACK, got ${ack.type}")
        }
        val ackJson = ack.asJson()
        if (ackJson.optString("fingerprint").lowercase() != serverFp) {
            throw SecurityException("Peer HELLO_ACK fingerprint mismatch")
        }
        val ackAvatar = ackJson.optString("avatar_b64", "")
        if (ackAvatar.isNotBlank()) {
            AvatarStore.savePeerAvatarBase64(appContext, peer.id, ackAvatar)
        }
        val ackCover = ackJson.optString("cover_b64", "")
        if (ackCover.isNotBlank()) {
            AvatarStore.savePeerCoverBase64(appContext, peer.id, ackCover)
        }
        if (ackJson.has("bio")) {
            AvatarStore.savePeerBio(appContext, peer.id, ackJson.optString("bio", ""))
        }
        return serverFp
    }

    private fun buildHelloJson(serverCertDer: ByteArray?): JSONObject {
        val (freeB, totalB) = settings.getStorageStats()
        return JSONObject().apply {
            put("protocol", KspConstants.PROTOCOL_LABEL)
            put("device_id", settings.deviceId)
            put("device_name", settings.deviceName)
            put("device_type", settings.getDeviceType())
            put("os", "android")
            put("os_version", Build.VERSION.RELEASE ?: "14")
            put("fingerprint", identity.fingerprint)
            put("capabilities", JSONArray(listOf("tcp", "tls13", "resume", "folder", "multidevice")))
            put("storage_free_bytes", freeB)
            put("storage_total_bytes", totalB)
            put("preferred_chunk_size", KspConstants.DEFAULT_CHUNK_SIZE_BYTES)
            put("port", tcpPortProvider())
            val selfAvatar = AvatarStore.getSelfAvatarBase64(appContext)
            if (selfAvatar.isNotBlank()) {
                put("avatar_b64", selfAvatar)
            }
            val selfCover = AvatarStore.getSelfCoverBase64(appContext)
            if (selfCover.isNotBlank()) {
                put("cover_b64", selfCover)
            }
            if (settings.userBio.isNotBlank()) {
                put("bio", settings.userBio)
            }
            if (serverCertDer != null && serverCertDer.isNotEmpty()) {
                val nonce = DeviceIdentity.generateNonce(32)
                put("cert_der_b64", identity.certDerBase64)
                put("client_nonce", nonce.joinToString("") { "%02x".format(it) })
                put("auth_signature_b64", identity.signClientAuth(serverCertDer, nonce))
            }
        }
    }

    private suspend fun emitProgress(
        entity: TransferEntity,
        status: TransferStatus,
        speed: Double,
        eta: Double,
    ) {
        val pct = if (entity.fileSize > 0L) {
            (entity.transferredBytes.toDouble() / entity.fileSize.toDouble() * 100.0).coerceIn(0.0, 100.0)
        } else if (status == TransferStatus.COMPLETED) 100.0 else 0.0
        val updated = entity.copy(
            status = status.wire,
            progress = pct,
            speed = speed,
            etaSeconds = eta,
        )
        repo.upsertTransfer(updated)
        val ev = TransferProgressEvent(
            transferId = updated.transferId,
            status = status,
            fileName = updated.fileName,
            fileSize = updated.fileSize,
            transferredBytes = updated.transferredBytes,
            progress = pct,
            speedBytesPerSec = speed,
            etaSeconds = eta,
            deviceId = if (updated.direction == "outgoing") updated.destinationDevice else updated.sourceDevice,
            direction = updated.direction,
            errorMessage = updated.errorMessage,
        )
        _progressEvents.tryEmit(ev)
        notifications.updateTransferProgress(ev, settings.notificationsEnabled)
    }

    private suspend fun finishTransfer(
        entity: TransferEntity,
        status: TransferStatus,
        errorMsg: String,
        finalSpeed: Double = 0.0,
        finalDurationOrEta: Double = 0.0,
    ) {
        val updated = entity.copy(errorMessage = errorMsg)
        emitProgress(updated, status, finalSpeed, finalDurationOrEta)
    }

    private fun scanUris(uris: List<Uri>, folderTree: Boolean): List<OutgoingSourceItem> {
        val out = mutableListOf<OutgoingSourceItem>()
        var idx = 0

        fun walkLocalDir(dir: File, prefix: String) {
            val children = dir.listFiles()?.sortedBy { it.name.lowercase() } ?: return
            for (child in children) {
                if (child.isDirectory) {
                    walkLocalDir(child, "$prefix/${child.name}")
                } else if (child.isFile && child.canRead()) {
                    val rel = PathSanitizer.sanitizeRelativePath("$prefix/${child.name}")
                    out.add(
                        OutgoingSourceItem(
                            index = idx++,
                            uri = Uri.fromFile(child),
                            relativePath = rel,
                            size = child.length(),
                            mtimeMs = child.lastModified(),
                            mimeType = "application/octet-stream",
                        ),
                    )
                }
            }
        }

        if (folderTree && uris.size == 1 && uris.first().scheme == "file") {
            val dir = File(uris.first().path ?: return emptyList())
            if (dir.isDirectory) {
                walkLocalDir(dir, dir.name.ifBlank { "folder" })
            } else if (dir.isFile && dir.canRead()) {
                val rel = PathSanitizer.sanitizeRelativePath(dir.name.ifBlank { "file_0" })
                out.add(OutgoingSourceItem(idx++, Uri.fromFile(dir), rel, dir.length(), dir.lastModified(), "application/octet-stream"))
            }
            return out
        }

        if (folderTree && uris.size == 1) {
            val tree = DocumentFile.fromTreeUri(appContext, uris.first()) ?: return emptyList()
            val rootName = tree.name ?: "folder"
            fun walk(dir: DocumentFile, prefix: String) {
                dir.listFiles().forEach { child ->
                    val name = child.name ?: return@forEach
                    if (child.isDirectory) {
                        walk(child, "$prefix/$name")
                    } else if (child.isFile) {
                        val rel = PathSanitizer.sanitizeRelativePath("$prefix/$name")
                        out.add(
                            OutgoingSourceItem(
                                index = idx++,
                                uri = child.uri,
                                relativePath = rel,
                                size = child.length(),
                                mtimeMs = child.lastModified(),
                                mimeType = child.type ?: "application/octet-stream",
                            ),
                        )
                    }
                }
            }
            walk(tree, rootName)
            return out
        }

        uris.forEach { uri ->
            if (uri.scheme == "file") {
                val f = File(uri.path ?: return@forEach)
                if (f.isDirectory) {
                    walkLocalDir(f, f.name.ifBlank { "folder" })
                } else if (f.isFile && f.canRead()) {
                    val rel = PathSanitizer.sanitizeRelativePath(f.name.ifBlank { "file_$idx" })
                    out.add(OutgoingSourceItem(idx++, uri, rel, f.length(), f.lastModified(), "application/octet-stream"))
                }
                return@forEach
            }
            val (name, size) = queryDisplayNameAndSize(uri)
            val rel = PathSanitizer.sanitizeRelativePath(name.ifBlank { "file_$idx" })
            val mime = appContext.contentResolver.getType(uri) ?: "application/octet-stream"
            out.add(OutgoingSourceItem(idx++, uri, rel, size, System.currentTimeMillis(), mime))
        }
        return out
    }

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String, Long> {
        var name = ""
        var size = 0L
        try {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni).orEmpty().trim()
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (_: Exception) {
        }
        if (size <= 0L) {
            try {
                appContext.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    if (afd.length > 0L) size = afd.length
                }
            } catch (_: Exception) {
            }
        }
        if (size <= 0L || name.isBlank() || name == "file") {
            try {
                @Suppress("DEPRECATION")
                val dataCol = MediaStore.MediaColumns.DATA
                appContext.contentResolver.query(uri, arrayOf(dataCol), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(dataCol)
                        if (idx >= 0 && !c.isNull(idx)) {
                            val f = File(c.getString(idx))
                            if (f.exists() && f.isFile) {
                                if (name.isBlank() || name == "file") name = f.name
                                if (size <= 0L && f.length() > 0L) size = f.length()
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        if (name.isBlank()) name = "file"
        if (!name.contains('.')) {
            val mime = try {
                appContext.contentResolver.getType(uri)
            } catch (_: Exception) {
                null
            }
            val ext = if (!mime.isNullOrBlank()) {
                try {
                    MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                } catch (_: Throwable) {
                    null
                }
            } else null
            if (!ext.isNullOrBlank()) {
                name = "$name.$ext"
            }
        }
        return name to size
    }

    private fun computeSha256(file: File, maxBytes: Long): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(256 * 1024)
        var remaining = maxBytes
        FileInputStream(file).use { fis ->
            while (remaining > 0L) {
                val n = fis.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n <= 0) break
                md.update(buf, 0, n)
                remaining -= n
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun hashPrefixInto(raf: RandomAccessFile, byteCount: Long, md: MessageDigest) {
        val buf = ByteArray(256 * 1024)
        var remaining = byteCount
        while (remaining > 0L) {
            val n = raf.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n <= 0) break
            md.update(buf, 0, n)
            remaining -= n
        }
    }

    companion object {
        private const val TAG = "KoyTransfer"
    }
}
