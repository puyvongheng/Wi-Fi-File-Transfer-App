package com.koyshare.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.koyshare.core.config.AvatarStore
import com.koyshare.core.model.DiscoveredDevice
import com.koyshare.core.model.IncomingTransferRequest
import com.koyshare.core.model.TrustStatus
import com.koyshare.database.DeviceEntity
import com.koyshare.database.DeviceGroupEntity
import com.koyshare.database.DeviceLastMessage
import com.koyshare.database.GroupMessageEntity
import com.koyshare.database.KoyShareRepository
import com.koyshare.database.MessageEntity
import com.koyshare.database.TransferEntity
import com.koyshare.database.TransferItemEntity
import com.koyshare.transfer.CallUiState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as KoyShareApplication
    val settings = app.settings
    val identity = app.identity

    val devices: StateFlow<List<DeviceEntity>> = app.repository.observeDevices()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val transfers: StateFlow<List<TransferEntity>> = app.repository.observeTransfers()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val groups: StateFlow<List<DeviceGroupEntity>> = app.repository.observeGroups()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val completedReceivedItems: StateFlow<List<TransferItemEntity>> = app.repository.observeCompletedReceivedItems()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val latestDeviceMessages: StateFlow<Map<String, DeviceLastMessage>> = app.repository.observeLatestMessagesPerDevice()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
        .let { flow ->
            kotlinx.coroutines.flow.MutableStateFlow<Map<String, DeviceLastMessage>>(emptyMap()).also { out ->
                viewModelScope.launch {
                    flow.collect { list -> out.value = list.associateBy { it.deviceId } }
                }
            }
        }

    val unreadDeviceCounts: StateFlow<Map<String, Int>> = app.repository.unreadDeviceCounts
    val unreadGroupCounts: StateFlow<Map<String, Int>> = app.repository.unreadGroupCounts
    val typingPeers: StateFlow<Set<String>> = app.transferEngine.typingPeers
    val avatarRevision: StateFlow<Long> = AvatarStore.revision

    init {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            com.koyshare.app.util.ChatBackupStore.restoreIfEmpty(app, app.repository)
            var lastBackupTs = 0L
            kotlinx.coroutines.flow.combine(
                app.repository.observeTransfers(),
                app.repository.observeLatestMessagesPerDevice(),
            ) { trs, msgs -> trs.size to msgs.map { it.createdAt }.maxOrNull() }.collect {
                val now = System.currentTimeMillis()
                if (now - lastBackupTs >= 4_000L) {
                    lastBackupTs = now
                    com.koyshare.app.util.ChatBackupStore.exportBackup(app, app.repository)
                }
            }
        }
    }

    fun setActiveDeviceChat(deviceId: String?) = app.repository.setActiveDeviceChat(deviceId)
    fun setActiveGroupChat(groupId: String?) = app.repository.setActiveGroupChat(groupId)

    fun updateSelfAvatar(uri: Uri) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (AvatarStore.saveSelfAvatarFromUri(app, uri)) {
                AvatarStore.backupSelfProfileToPublicStorage(app, settings.deviceName, settings.userBio)
                val online = devices.value.filter { it.connectionStatus == "online" }.map { it.toDiscovered() }
                app.transferEngine.syncProfileToPeers(online)
            }
        }
    }

    fun clearSelfAvatar() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            AvatarStore.clearSelfAvatar(app)
            AvatarStore.backupSelfProfileToPublicStorage(app, settings.deviceName, settings.userBio)
            val online = devices.value.filter { it.connectionStatus == "online" }.map { it.toDiscovered() }
            app.transferEngine.syncProfileToPeers(online)
        }
    }

    fun updateSelfCover(uri: Uri) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (AvatarStore.saveSelfCoverFromUri(app, uri)) {
                AvatarStore.backupSelfProfileToPublicStorage(app, settings.deviceName, settings.userBio)
                val online = devices.value.filter { it.connectionStatus == "online" }.map { it.toDiscovered() }
                app.transferEngine.syncProfileToPeers(online)
            }
        }
    }

    fun clearSelfCover() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            AvatarStore.clearSelfCover(app)
            AvatarStore.backupSelfProfileToPublicStorage(app, settings.deviceName, settings.userBio)
            val online = devices.value.filter { it.connectionStatus == "online" }.map { it.toDiscovered() }
            app.transferEngine.syncProfileToPeers(online)
        }
    }

    val pendingApproval: StateFlow<IncomingTransferRequest?> = app.transferEngine.pendingApproval
    val callState: StateFlow<CallUiState> = app.callEngine.state

    private val _downloadLocation = MutableStateFlow(app.transferEngine.getDownloadLocationLabel())
    val downloadLocation: StateFlow<String> = _downloadLocation.asStateFlow()

    private val _isCustomDownloadFolder = MutableStateFlow(app.transferEngine.isCustomDownloadFolder())
    val isCustomDownloadFolder: StateFlow<Boolean> = _isCustomDownloadFolder.asStateFlow()

    private val _isRecordingVoice = MutableStateFlow(false)
    val isRecordingVoice: StateFlow<Boolean> = _isRecordingVoice.asStateFlow()

    private val _themeMode = MutableStateFlow(settings.themeMode)
    val themeMode: StateFlow<String> = _themeMode.asStateFlow()

    private val _language = MutableStateFlow(settings.language)
    val language: StateFlow<String> = _language.asStateFlow()

    private val _deviceName = MutableStateFlow(settings.deviceName)
    val deviceName: StateFlow<String> = _deviceName.asStateFlow()

    private val _userBio = MutableStateFlow(settings.userBio)
    val userBio: StateFlow<String> = _userBio.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    fun setSearchQuery(q: String) {
        _searchQuery.value = q
    }

    fun observeMessages(deviceId: String): Flow<List<MessageEntity>> =
        app.repository.observeMessages(deviceId)

    fun observeGroupMessages(groupId: String): Flow<List<GroupMessageEntity>> =
        app.repository.observeGroupMessages(groupId)

    fun saveGroup(name: String, memberIds: List<String>, existingId: String? = null) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val distinctMembers = memberIds.filter { it.isNotBlank() }.distinct()
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val prev = existingId?.let { app.repository.getGroup(it) }
            val grp = DeviceGroupEntity(
                id = prev?.id ?: UUID.randomUUID().toString(),
                name = clean,
                memberIdsJson = KoyShareRepository.encodeMemberIds(distinctMembers),
                createdAt = prev?.createdAt ?: now,
                updatedAt = now,
            )
            app.repository.saveGroup(grp)
            val targetIds = distinctMembers.toSet()
            val online = devices.value
                .filter { it.id in targetIds && it.connectionStatus == "online" }
                .map { it.toDiscovered() }
            app.transferEngine.syncGroupToPeers(online, grp.id, grp.name, distinctMembers, action = "upsert")
        }
    }

    fun deleteGroup(groupId: String) {
        viewModelScope.launch {
            val grp = app.repository.getGroup(groupId)
            if (grp != null) {
                val memberIds = KoyShareRepository.parseMemberIds(grp.memberIdsJson)
                val targetIds = memberIds.toSet()
                val online = devices.value
                    .filter { it.id in targetIds && it.connectionStatus == "online" }
                    .map { it.toDiscovered() }
                app.transferEngine.syncGroupToPeers(online, grp.id, grp.name, memberIds, action = "delete")
            }
            app.repository.deleteGroup(groupId)
        }
    }

    fun sendFilesToGroup(group: DeviceGroupEntity, uris: List<Uri>, isFolder: Boolean = false, skipDuplicates: Boolean = false) {
        val memberIds = KoyShareRepository.parseMemberIds(group.memberIdsJson)
        val memberIdSet = memberIds.toSet()
        val online = devices.value
            .filter { it.id in memberIdSet && it.connectionStatus == "online" }
            .map { it.toDiscovered() }
        if (online.isNotEmpty()) {
            val allMembers = (listOf(settings.deviceId) + memberIds).distinct()
            app.transferEngine.sendUrisToMultiple(
                online,
                uris,
                isFolder,
                groupId = group.id,
                groupName = group.name,
                groupMemberIds = allMembers,
                skipDuplicates = skipDuplicates,
            )
        }
    }

    fun sendTextToGroup(group: DeviceGroupEntity, text: String) {
        val memberIds = KoyShareRepository.parseMemberIds(group.memberIdsJson)
        val memberIdSet = memberIds.toSet()
        val online = devices.value
            .filter { it.id in memberIdSet && it.connectionStatus == "online" }
            .map { it.toDiscovered() }
        if (online.isNotEmpty()) {
            val allMembers = (listOf(settings.deviceId) + memberIds).distinct()
            app.transferEngine.sendTextToMultiple(
                online,
                text,
                group.id,
                groupName = group.name,
                allMemberIds = allMembers,
            )
        }
    }

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _scanStatus = MutableStateFlow("")
    val scanStatus: StateFlow<String> = _scanStatus.asStateFlow()

    fun refreshDiscovery() {
        scanForMissingDevices()
    }

    fun scanForMissingDevices() {
        if (_isScanning.value) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _isScanning.value = true
            _scanStatus.value = "Scanning Wi-Fi / LAN..."
            try {
                app.discoveryManager.refreshNow()
                app.transferEngine.probeSavedRemotePeers()

                val gossipPairs = app.discoveryManager.getGossipCandidates()
                val savedHosts = buildList {
                    gossipPairs.forEach { add(it.first) }
                    devices.value.mapNotNullTo(this) { it.networkAddress.takeIf(String::isNotBlank) }
                }
                val savedPorts = buildMap {
                    devices.value.forEach { dev ->
                        if (dev.networkAddress.isNotBlank()) {
                            put(dev.networkAddress, dev.port.takeIf { p -> p > 0 } ?: 47890)
                        }
                    }
                    gossipPairs.forEach { (h, p) -> if (p > 0) put(h, p) }
                }
                val candidates = app.discoveryManager.collectSubnetCandidates(savedHosts)

                // 1. Blast direct unicast UDP PROBE to all .1..254 hosts + saved IPs
                app.discoveryManager.sendUnicastProbes(candidates)

                // 2. Bounded parallel TCP port probe + TLS HELLO (works even if router blocks ALL UDP)
                val sem = kotlinx.coroutines.sync.Semaphore(48)
                val openTcp = java.util.Collections.synchronizedList(ArrayList<Pair<String, Int>>())
                coroutineScope {
                    candidates.map { host ->
                        async(Dispatchers.IO) {
                            sem.acquire()
                            try {
                                val port = savedPorts[host] ?: 47890
                                java.net.Socket().use { s ->
                                    s.connect(java.net.InetSocketAddress(host, port), 350)
                                }
                                openTcp.add(host to port)
                            } catch (_: Exception) {
                            } finally {
                                sem.release()
                            }
                        }
                    }.awaitAll()
                }

                for ((host, port) in openTcp) {
                    try {
                        app.transferEngine.connectRemotePeer(host, port)
                    } catch (_: Exception) {
                    }
                }

                val onlineNow = devices.value.count { it.connectionStatus == "online" }
                _scanStatus.value = "Scan complete • $onlineNow device(s) online"
            } catch (_: Exception) {
                _scanStatus.value = "Scan finished"
            } finally {
                _isScanning.value = false
            }
        }
    }

    fun setCallQualityMode(mode: String) = app.callEngine.setCallQualityMode(mode)

    private val _networkMode = MutableStateFlow(settings.networkMode)
    val networkMode: StateFlow<String> = _networkMode.asStateFlow()

    private val _callQualityMode = MutableStateFlow(settings.callQualityMode)
    val callQualityMode: StateFlow<String> = _callQualityMode.asStateFlow()

    private val _preferUdpMedia = MutableStateFlow(settings.preferUdpMedia)
    val preferUdpMedia: StateFlow<Boolean> = _preferUdpMedia.asStateFlow()

    private val _remotePeers = MutableStateFlow(settings.getRemotePeers())
    val remotePeers: StateFlow<List<com.koyshare.core.config.AppSettings.RemotePeerEntry>> = _remotePeers.asStateFlow()

    fun updateNetworkMode(mode: String) {
        settings.networkMode = mode
        _networkMode.value = settings.networkMode
    }

    fun updateCallQualityMode(mode: String) {
        settings.callQualityMode = mode
        _callQualityMode.value = settings.callQualityMode
        app.callEngine.setCallQualityMode(mode)
    }

    fun updatePreferUdpMedia(enabled: Boolean) {
        settings.preferUdpMedia = enabled
        _preferUdpMedia.value = enabled
    }

    fun updateKeepAliveInBackground(enabled: Boolean) {
        settings.keepAliveInBackground = enabled
        if (enabled) {
            app.ensureNetworkRunning()
            KoyBackgroundService.start(app)
        } else {
            KoyBackgroundService.stop(app)
        }
    }

    fun connectRemotePeer(host: String, port: Int, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val res = app.transferEngine.connectRemotePeer(host, port)
            res.onSuccess { (dev, rttMs) ->
                _remotePeers.value = settings.getRemotePeers()
                onResult(true, "Connected: ${dev.deviceName} (${rttMs}ms)")
            }.onFailure { err ->
                onResult(false, err.message ?: "Connection failed")
            }
        }
    }

    fun removeRemotePeer(host: String, port: Int) {
        settings.removeRemotePeer(host, port)
        _remotePeers.value = settings.getRemotePeers()
    }

    fun getReachableAddresses(): List<Pair<String, String>> =
        settings.getReachableAddresses(app.server.boundPort)

    fun sendFilesToDevice(entity: DeviceEntity, uris: List<Uri>, isFolder: Boolean = false, skipDuplicates: Boolean = false) {
        app.transferEngine.sendUrisToDevice(entity.toDiscovered(), uris, isFolder, skipDuplicates = skipDuplicates)
    }

    fun sendFilesToAllOnline(uris: List<Uri>, isFolder: Boolean = false, skipDuplicates: Boolean = false) {
        val online = devices.value.filter { it.connectionStatus == "online" }.map { it.toDiscovered() }
        app.transferEngine.sendUrisToMultiple(online, uris, isFolder, skipDuplicates = skipDuplicates)
    }

    fun sendText(entity: DeviceEntity, text: String) {
        app.transferEngine.sendTextMessage(entity.toDiscovered(), text)
    }

    fun forwardTextToTargets(
        text: String,
        targetDevices: List<DeviceEntity>,
        targetGroups: List<DeviceGroupEntity>,
        toAllOnline: Boolean,
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (toAllOnline) {
            devices.value.filter { it.connectionStatus == "online" }.forEach { dev ->
                sendText(dev, clean)
            }
        }
        targetGroups.forEach { grp -> sendTextToGroup(grp, clean) }
        targetDevices.forEach { dev -> sendText(dev, clean) }
    }

    fun forwardTransferToTargets(
        transferId: String,
        targetDevices: List<DeviceEntity>,
        targetGroups: List<DeviceGroupEntity>,
        toAllOnline: Boolean,
    ) {
        if (transferId.isBlank()) return
        if (toAllOnline) {
            val online = devices.value.filter { it.connectionStatus == "online" }.map { it.toDiscovered() }
            if (online.isNotEmpty()) {
                app.transferEngine.forwardTransferToPeers(transferId, online)
            }
        }
        targetGroups.forEach { grp ->
            val memberIds = KoyShareRepository.parseMemberIds(grp.memberIdsJson)
            val memberSet = memberIds.toSet()
            val online = devices.value
                .filter { it.id in memberSet && it.connectionStatus == "online" }
                .map { it.toDiscovered() }
            if (online.isNotEmpty()) {
                val allMembers = (listOf(settings.deviceId) + memberIds).distinct()
                app.transferEngine.forwardTransferToPeers(
                    transferId = transferId,
                    peers = online,
                    groupId = grp.id,
                    groupName = grp.name,
                    groupMemberIds = allMembers,
                )
            }
        }
        targetDevices.forEach { dev ->
            app.transferEngine.forwardTransferToPeers(transferId, listOf(dev.toDiscovered()))
        }
    }

    fun markChatSeen(entity: DeviceEntity) {
        app.transferEngine.markChatSeen(entity.toDiscovered())
    }

    fun sendTyping(entity: DeviceEntity, isTyping: Boolean) {
        if (entity.connectionStatus == "online") {
            app.transferEngine.sendTypingIndicator(entity.toDiscovered(), isTyping)
        }
    }

    fun deleteMessageForEveryone(entity: DeviceEntity, messageId: String) {
        viewModelScope.launch { app.repository.deleteMessage(messageId) }
        app.transferEngine.sendMessageDelete(entity.toDiscovered(), listOf(messageId))
    }

    fun pauseTransfer(transferId: String) = app.transferEngine.pause(transferId)
    fun resumeTransfer(transferId: String) = app.transferEngine.resume(transferId)
    fun cancelTransfer(transferId: String) = app.transferEngine.cancel(transferId)
    fun retryTransfer(transferId: String) = app.transferEngine.retry(transferId)

    suspend fun getTransferItems(transferId: String): List<TransferItemEntity> =
        app.repository.getTransferItems(transferId)

    // Calls & Screen Sharing
    fun startCall(entity: DeviceEntity, mode: String) = app.callEngine.startCall(entity.toDiscovered(), mode)
    fun acceptCall() = app.callEngine.acceptIncoming()
    fun rejectCall() = app.callEngine.rejectIncoming()
    fun endCall() = app.callEngine.endCall()
    fun toggleCallMute() = app.callEngine.toggleMute()
    fun toggleCallCamera() = app.callEngine.toggleCamera()
    fun flipCallCamera() = app.callEngine.flipCamera()
    fun startScreenShare(resultCode: Int, data: Intent) = app.callEngine.startScreenShare(resultCode, data)
    fun stopScreenShare() = app.callEngine.stopScreenShare()

    // Voice Notes
    fun startVoiceRecording(): Boolean {
        val ok = app.voiceRecorder.start()
        _isRecordingVoice.value = ok
        return ok
    }

    fun stopAndSendVoiceToDevice(entity: DeviceEntity) {
        val file = app.voiceRecorder.stopAndSave()
        _isRecordingVoice.value = false
        if (file != null) {
            app.transferEngine.sendUrisToDevice(entity.toDiscovered(), listOf(Uri.fromFile(file)), false)
        }
    }

    fun stopAndSendVoiceToGroup(group: DeviceGroupEntity) {
        val file = app.voiceRecorder.stopAndSave()
        _isRecordingVoice.value = false
        if (file != null) {
            sendFilesToGroup(group, listOf(Uri.fromFile(file)), false)
        }
    }

    fun setTrust(deviceId: String, trust: TrustStatus) {
        viewModelScope.launch { app.repository.setTrust(deviceId, trust) }
    }

    fun clearCompletedHistory() {
        viewModelScope.launch { app.repository.clearCompletedTransfers() }
    }

    fun renameDevice(deviceId: String, newName: String) {
        viewModelScope.launch { app.repository.renameDevice(deviceId, newName) }
    }

    fun deleteDevices(deviceIds: List<String>) {
        viewModelScope.launch { app.repository.deleteDevices(deviceIds) }
    }

    fun clearDeviceMessages(deviceId: String) {
        viewModelScope.launch { app.repository.clearDeviceMessages(deviceId) }
    }

    fun editMessage(messageId: String, newBody: String) {
        viewModelScope.launch { app.repository.editMessage(messageId, newBody) }
    }

    fun deleteMessage(messageId: String) {
        viewModelScope.launch { app.repository.deleteMessage(messageId) }
    }

    fun editGroupMessage(messageId: String, newBody: String) {
        viewModelScope.launch { app.repository.editGroupMessage(messageId, newBody) }
    }

    fun deleteGroupMessage(messageId: String) {
        viewModelScope.launch { app.repository.deleteGroupMessage(messageId) }
    }

    fun deleteTransfer(transferId: String) {
        viewModelScope.launch { app.repository.deleteTransfer(transferId) }
    }

    fun sendFilesToSelectedDevices(deviceIds: List<String>, uris: List<Uri>, isFolder: Boolean = false) {
        val targetSet = deviceIds.toSet()
        val peers = devices.value.filter { it.id in targetSet }.map { it.toDiscovered() }
        if (peers.isNotEmpty() && uris.isNotEmpty()) {
            app.transferEngine.sendUrisToMultiple(peers, uris, isFolder)
        }
    }

    fun sendTextToSelectedDevices(deviceIds: List<String>, text: String) {
        val body = text.trim()
        if (body.isEmpty()) return
        val targetSet = deviceIds.toSet()
        val peers = devices.value.filter { it.id in targetSet }.map { it.toDiscovered() }
        peers.forEach { peer ->
            app.transferEngine.sendTextMessage(peer, body)
        }
    }

    fun updateTheme(mode: String) {
        settings.themeMode = mode
        _themeMode.value = mode
    }

    fun updateLanguage(code: String) {
        val clean = if (code == "km") "km" else "en"
        settings.language = clean
        _language.value = clean
    }

    fun pingDevice(device: DeviceEntity, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val res = app.transferEngine.pingPeer(device.toDiscovered())
            res.onSuccess { (rttMs, viaRelay) ->
                val route = if (viaRelay) "Bridge Relay" else "Direct LAN"
                onResult(true, "Ping ${device.deviceName}: ${rttMs} ms ($route)")
            }.onFailure { err ->
                onResult(false, "Ping failed: ${err.message ?: "Unreachable"}")
            }
        }
    }

    fun updateDeviceName(name: String) {
        updateProfile(name, settings.userBio)
    }

    fun updateProfile(name: String, bio: String) {
        settings.deviceName = name
        settings.userBio = bio
        _deviceName.value = settings.deviceName
        _userBio.value = settings.userBio
        app.discoveryManager.refreshNow()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            AvatarStore.backupSelfProfileToPublicStorage(app, settings.deviceName, settings.userBio)
            val online = devices.value.filter { it.connectionStatus == "online" }.map { it.toDiscovered() }
            app.transferEngine.syncProfileToPeers(online)
        }
    }

    fun setCustomDownloadFolder(treeUri: Uri) {
        try {
            app.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (_: Exception) {
        }
        settings.downloadTreeUri = treeUri.toString()
        _downloadLocation.value = app.transferEngine.getDownloadLocationLabel()
        _isCustomDownloadFolder.value = app.transferEngine.isCustomDownloadFolder()
    }

    fun resetDownloadFolderToPublic() {
        settings.downloadTreeUri = ""
        _downloadLocation.value = app.transferEngine.getDownloadLocationLabel()
        _isCustomDownloadFolder.value = app.transferEngine.isCustomDownloadFolder()
    }

    fun listReceivedFiles(): List<File> {
        val dir = app.transferEngine.getDownloadDirectory()
        return dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".koypart") }.sortedByDescending { it.lastModified() }.toList()
    }

    fun getDownloadPath(): String = app.transferEngine.getDownloadLocationLabel()

    private fun DeviceEntity.toDiscovered() = DiscoveredDevice(
        id = id,
        name = deviceName,
        deviceType = deviceType,
        os = operatingSystem,
        osVersion = osVersion,
        host = networkAddress,
        port = port,
        fingerprintPreview = publicIdentity,
        lastSeenMs = lastSeen,
        online = connectionStatus == "online",
        trustStatus = TrustStatus.fromWire(trustStatus),
        storageFreeBytes = storageFreeBytes,
        storageTotalBytes = storageTotalBytes,
    )
}
