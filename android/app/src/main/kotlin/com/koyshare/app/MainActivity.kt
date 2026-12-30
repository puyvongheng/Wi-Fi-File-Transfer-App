package com.koyshare.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import com.koyshare.app.util.LocalAppStrings
import com.koyshare.app.util.stringsForLanguage
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.koyshare.app.ui.components.InAppMediaGalleryDialog
import com.koyshare.app.ui.components.MediaGalleryItem
import com.koyshare.app.ui.components.TransferFolderBrowserDialog
import com.koyshare.app.ui.screens.CallOverlayScreen
import com.koyshare.app.ui.screens.DeviceChatScreen
import com.koyshare.app.ui.screens.DevicesScreen
import com.koyshare.app.ui.screens.FilesScreen
import com.koyshare.app.ui.screens.GroupChatScreen
import com.koyshare.app.ui.screens.GroupEditorDialog
import com.koyshare.app.ui.screens.SettingsScreen
import com.koyshare.app.ui.screens.TransfersScreen
import com.koyshare.app.ui.theme.ChatCardBorderDark
import com.koyshare.app.ui.theme.ChatCardDark
import com.koyshare.app.ui.theme.ChatMutedDark
import com.koyshare.app.ui.theme.ChatTopPillDark
import com.koyshare.app.ui.theme.KoyBlue
import com.koyshare.app.ui.theme.KoyOnline
import com.koyshare.app.ui.theme.KoyShareTheme
import com.koyshare.app.util.MediaHelper
import com.koyshare.core.model.FormatUtils
import com.koyshare.core.security.PathSanitizer
import com.koyshare.database.DeviceEntity
import com.koyshare.database.DeviceGroupEntity
import com.koyshare.database.TransferEntity
import com.koyshare.database.TransferItemEntity
import com.koyshare.transfer.CallPhase

data class PendingExternalShare(
    val uris: List<Uri> = emptyList(),
    val sharedText: String = "",
    val syncSource: String = "",
    val syncRelativePaths: List<String> = emptyList(),
)

class MainActivity : ComponentActivity() {
    private val pendingShareState = mutableStateOf<PendingExternalShare?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        extractShareIntent(intent)?.let { pendingShareState.value = it }

        setContent {
            val vm: MainViewModel = viewModel()
            val themeMode by vm.themeMode.collectAsState()
            val language by vm.language.collectAsState()
            val devices by vm.devices.collectAsState()
            val groups by vm.groups.collectAsState()
            val transfers by vm.transfers.collectAsState()
            val completedReceivedItems by vm.completedReceivedItems.collectAsState()
            val latestDeviceMessages by vm.latestDeviceMessages.collectAsState()
            val unreadDeviceCounts by vm.unreadDeviceCounts.collectAsState()
            val unreadGroupCounts by vm.unreadGroupCounts.collectAsState()
            val avatarRevision by vm.avatarRevision.collectAsState()
            val networkMode by vm.networkMode.collectAsState()
            val callQualityMode by vm.callQualityMode.collectAsState()
            val preferUdpMedia by vm.preferUdpMedia.collectAsState()
            val remotePeers by vm.remotePeers.collectAsState()
            val downloadLocation by vm.downloadLocation.collectAsState()
            val isCustomDownloadFolder by vm.isCustomDownloadFolder.collectAsState()
            val searchQuery by vm.searchQuery.collectAsState()
            val deviceName by vm.deviceName.collectAsState()
            val userBio by vm.userBio.collectAsState()
            val approval by vm.pendingApproval.collectAsState()
            val callState by vm.callState.collectAsState()
            val isScanning by vm.isScanning.collectAsState()
            val scanStatus by vm.scanStatus.collectAsState()
            val pendingShare by pendingShareState

            val context = LocalContext.current
            var selectedTab by remember { mutableIntStateOf(0) }
            val reachableAddresses = remember(devices, selectedTab) { vm.getReachableAddresses() }
            var activeChatDevice by remember { mutableStateOf<DeviceEntity?>(null) }
            var activeGroup by remember { mutableStateOf<DeviceGroupEntity?>(null) }
            var showCreateGroupDialog by remember { mutableStateOf(false) }
            var editingGroup by remember { mutableStateOf<DeviceGroupEntity?>(null) }
            var preselectedGroupMembers by remember { mutableStateOf<List<String>?>(null) }
            var tabBrowsingTransfer by remember { mutableStateOf<TransferEntity?>(null) }
            var tabBrowsingItems by remember { mutableStateOf<List<TransferItemEntity>>(emptyList()) }
            var tabGalleryState by remember { mutableStateOf<Pair<List<MediaGalleryItem>, Int>?>(null) }

            LaunchedEffect(tabBrowsingTransfer?.transferId) {
                val tr = tabBrowsingTransfer
                tabBrowsingItems = if (tr != null) vm.getTransferItems(tr.transferId) else emptyList()
            }

            fun openTransferFromTab(tr: TransferEntity) {
                if (tr.isFolder || tr.itemCount > 1) {
                    tabBrowsingTransfer = tr
                } else if (tr.localRootPath.isNotBlank() && MediaHelper.isMediaFile(tr.fileName)) {
                    tabGalleryState = listOf(
                        MediaGalleryItem(
                            pathOrUri = tr.localRootPath,
                            fileName = tr.fileName,
                            isVideo = MediaHelper.isVideoFile(tr.fileName),
                        ),
                    ) to 0
                } else if (tr.localRootPath.isNotBlank()) {
                    MediaHelper.openFileExternally(context, tr.localRootPath, tr.fileName)
                } else {
                    tabBrowsingTransfer = tr
                }
            }

            val screenCaptureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
                if (res.resultCode == Activity.RESULT_OK && res.data != null) {
                    vm.startScreenShare(res.resultCode, res.data!!)
                }
            }
            val callAcceptPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                vm.acceptCall()
            }

            val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            val broadcastPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
                if (uris.isNotEmpty()) vm.sendFilesToAllOnline(uris, isFolder = false)
            }
            val customFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
                if (uri != null) vm.setCustomDownloadFolder(uri)
            }
            val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
                if (uri != null) vm.updateSelfAvatar(uri)
            }
            val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
                if (uri != null) vm.updateSelfCover(uri)
            }

            KoyShareTheme(mode = themeMode) {
                val strings = remember(language) { stringsForLanguage(language) }
                CompositionLocalProvider(LocalAppStrings provides strings) {
                val chatDev = activeChatDevice
                val curGroup = activeGroup
                LaunchedEffect(chatDev?.id) { vm.setActiveDeviceChat(chatDev?.id) }
                LaunchedEffect(curGroup?.id) { vm.setActiveGroupChat(curGroup?.id) }
                if (callState.phase != CallPhase.IDLE) {
                    CallOverlayScreen(
                        state = callState,
                        onAccept = {
                            val perms = if (callState.mode == "video") {
                                arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
                            } else {
                                arrayOf(Manifest.permission.RECORD_AUDIO)
                            }
                            callAcceptPermLauncher.launch(perms)
                        },
                        onReject = vm::rejectCall,
                        onEnd = vm::endCall,
                        onToggleMute = vm::toggleCallMute,
                        onToggleCamera = vm::toggleCallCamera,
                        onFlipCamera = vm::flipCallCamera,
                        onToggleScreenShare = {
                            if (callState.videoSource == "screen") {
                                vm.stopScreenShare()
                            } else {
                                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                                screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
                            }
                        },
                        onQualitySelected = vm::setCallQualityMode,
                    )
                } else if (chatDev != null) {
                    val fresh = devices.firstOrNull { it.id == chatDev.id } ?: chatDev
                    DeviceChatScreen(
                        device = fresh,
                        viewModel = vm,
                        onBack = { activeChatDevice = null },
                    )
                } else if (curGroup != null) {
                    val freshGrp = groups.firstOrNull { it.id == curGroup.id } ?: curGroup
                    GroupChatScreen(
                        group = freshGrp,
                        devices = devices,
                        viewModel = vm,
                        onBack = { activeGroup = null },
                        onDeleted = { activeGroup = null },
                    )
                } else {
                    Scaffold(
                        containerColor = MaterialTheme.colorScheme.background,
                        bottomBar = {
                            // 2027 Floating Frosted Glass Navigation Bar — adapts cleanly to both Light & Dark mode
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .widthIn(max = 560.dp),
                                    shape = RoundedCornerShape(26.dp),
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                                    tonalElevation = 6.dp,
                                    shadowElevation = 10.dp,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
                                ) {
                                    NavigationBar(
                                        containerColor = Color.Transparent,
                                        tonalElevation = 0.dp,
                                    ) {
                                        val navColors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = MaterialTheme.colorScheme.primary,
                                            selectedTextColor = MaterialTheme.colorScheme.primary,
                                            indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        NavigationBarItem(
                                            selected = selectedTab == 0,
                                            onClick = { selectedTab = 0 },
                                            icon = { Icon(Icons.Default.Devices, contentDescription = null) },
                                            label = { Text(strings.tabDevices) },
                                            colors = navColors,
                                        )
                                        NavigationBarItem(
                                            selected = selectedTab == 1,
                                            onClick = { selectedTab = 1 },
                                            icon = { Icon(Icons.Default.Folder, contentDescription = null) },
                                            label = { Text(strings.tabFiles) },
                                            colors = navColors,
                                        )
                                        NavigationBarItem(
                                            selected = selectedTab == 2,
                                            onClick = { selectedTab = 2 },
                                            icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                                            label = { Text(strings.tabSettings) },
                                            colors = navColors,
                                        )
                                    }
                                }
                            }
                        },
                    ) { innerPadding ->
                        BoxWithConstraints(
                            modifier = Modifier.fillMaxSize().padding(innerPadding),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = if (maxWidth >= 680.dp) 760.dp else maxWidth),
                        ) {
                            when (selectedTab) {
                                0 -> DevicesScreen(
                                    devices = devices,
                                    groups = groups,
                                    searchQuery = searchQuery,
                                    onSearchChange = vm::setSearchQuery,
                                    onRefresh = vm::refreshDiscovery,
                                    onDeviceClick = { activeChatDevice = it },
                                    onGroupClick = { activeGroup = it },
                                    onCreateGroupClick = {
                                        editingGroup = null
                                        preselectedGroupMembers = null
                                        showCreateGroupDialog = true
                                    },
                                    onBroadcastClick = { broadcastPicker.launch(arrayOf("*/*")) },
                                    onRenameDevice = vm::renameDevice,
                                    onDeleteDevices = vm::deleteDevices,
                                    onSetTrust = vm::setTrust,
                                    onClearChat = vm::clearDeviceMessages,
                                    onEditGroup = { grp ->
                                        editingGroup = grp
                                        preselectedGroupMembers = null
                                        showCreateGroupDialog = true
                                    },
                                    onDeleteGroup = vm::deleteGroup,
                                    onCreateGroupFromDevices = { ids ->
                                        editingGroup = null
                                        preselectedGroupMembers = ids
                                        showCreateGroupDialog = true
                                    },
                                    avatarRevision = avatarRevision,
                                    latestMessages = latestDeviceMessages,
                                    unreadDeviceCounts = unreadDeviceCounts,
                                    unreadGroupCounts = unreadGroupCounts,
                                    transfers = transfers,
                                    reachableAddresses = reachableAddresses,
                                    onConnectRemotePeer = vm::connectRemotePeer,
                                    isScanning = isScanning,
                                    scanStatus = scanStatus,
                                    onScanMissing = vm::scanForMissingDevices,
                                    onPingDevice = vm::pingDevice,
                                )
                                1 -> FilesScreen(
                                    transfers = transfers,
                                    receivedItems = completedReceivedItems,
                                    downloadLocation = downloadLocation,
                                    isCustomFolder = isCustomDownloadFolder,
                                    onChangeFolder = { customFolderPicker.launch(null) },
                                    onResetFolder = vm::resetDownloadFolderToPublic,
                                    onOpenTransfer = ::openTransferFromTab,
                                    onOpenMediaItem = { pathOrUri, fileName, isVideo ->
                                        tabGalleryState = listOf(
                                            MediaGalleryItem(pathOrUri, fileName, isVideo),
                                        ) to 0
                                    },
                                    onPause = vm::pauseTransfer,
                                    onResume = vm::resumeTransfer,
                                    onCancel = vm::cancelTransfer,
                                    onRetry = vm::retryTransfer,
                                )
                                2 -> SettingsScreen(
                                    settings = vm.settings,
                                    fingerprint = vm.identity.fingerprint,
                                    themeMode = themeMode,
                                    language = language,
                                    deviceName = deviceName,
                                    userBio = userBio,
                                    avatarRevision = avatarRevision,
                                    downloadLocation = downloadLocation,
                                    isCustomFolder = isCustomDownloadFolder,
                                    onThemeChange = vm::updateTheme,
                                    onLanguageChange = vm::updateLanguage,
                                    onProfileSave = vm::updateProfile,
                                    onChooseAvatar = { avatarPicker.launch("image/*") },
                                    onClearAvatar = vm::clearSelfAvatar,
                                    onChooseCover = { coverPicker.launch("image/*") },
                                    onClearCover = vm::clearSelfCover,
                                    onChooseCustomFolder = { customFolderPicker.launch(null) },
                                    onResetToPublicDownloads = vm::resetDownloadFolderToPublic,
                                    networkMode = networkMode,
                                    callQualityMode = callQualityMode,
                                    preferUdpMedia = preferUdpMedia,
                                    reachableAddresses = reachableAddresses,
                                    remotePeers = remotePeers,
                                    onNetworkModeChange = vm::updateNetworkMode,
                                    onCallQualityChange = vm::updateCallQualityMode,
                                    onPreferUdpChange = vm::updatePreferUdpMedia,
                                    onConnectRemotePeer = vm::connectRemotePeer,
                                    onRemoveRemotePeer = vm::removeRemotePeer,
                                )
                            }
                        }
                        }
                    }
                }

                // "Share to KOY SHARE" System Share Sheet Recipient Picker
                pendingShare?.let { share ->
                    ShareToKoyPickerDialog(
                        share = share,
                        devices = devices,
                        groups = groups,
                        onDismiss = { pendingShareState.value = null },
                        onSendToAll = { skipDup ->
                            if (share.uris.isNotEmpty()) {
                                vm.sendFilesToAllOnline(share.uris, isFolder = false, skipDuplicates = skipDup)
                            } else if (share.sharedText.isNotBlank()) {
                                devices.filter { it.connectionStatus == "online" }.forEach {
                                    vm.sendText(it, share.sharedText)
                                }
                            }
                            pendingShareState.value = null
                        },
                        onSendToGroup = { grp, skipDup ->
                            if (share.uris.isNotEmpty()) {
                                vm.sendFilesToGroup(grp, share.uris, isFolder = false, skipDuplicates = skipDup)
                            } else if (share.sharedText.isNotBlank()) {
                                vm.sendTextToGroup(grp, share.sharedText)
                            }
                            pendingShareState.value = null
                            activeGroup = grp
                        },
                        onSendToDevice = { dev, skipDup ->
                            if (share.uris.isNotEmpty()) {
                                vm.sendFilesToDevice(dev, share.uris, isFolder = false, skipDuplicates = skipDup)
                            } else if (share.sharedText.isNotBlank()) {
                                vm.sendText(dev, share.sharedText)
                            }
                            pendingShareState.value = null
                            activeChatDevice = dev
                        },
                    )
                }

                if (showCreateGroupDialog) {
                    val eg = editingGroup
                    GroupEditorDialog(
                        devices = devices,
                        existingGroup = eg,
                        initialMemberIds = preselectedGroupMembers,
                        onDismiss = {
                            showCreateGroupDialog = false
                            editingGroup = null
                            preselectedGroupMembers = null
                        },
                        onSave = { name, ids ->
                            vm.saveGroup(name, ids, existingId = eg?.id)
                            showCreateGroupDialog = false
                            editingGroup = null
                            preselectedGroupMembers = null
                        },
                        onDelete = if (eg != null) {
                            {
                                vm.deleteGroup(eg.id)
                                showCreateGroupDialog = false
                                editingGroup = null
                                preselectedGroupMembers = null
                            }
                        } else null,
                    )
                }

                tabBrowsingTransfer?.let { tr ->
                    TransferFolderBrowserDialog(
                        transferTitle = tr.fileName,
                        items = tabBrowsingItems,
                        onPreviewImage = { path, name ->
                            tabGalleryState = listOf(MediaGalleryItem(path, name, isVideo = false)) to 0
                        },
                        onPreviewVideo = { path, name ->
                            tabGalleryState = listOf(MediaGalleryItem(path, name, isVideo = true)) to 0
                        },
                        onDismiss = { tabBrowsingTransfer = null },
                    )
                }

                tabGalleryState?.let { (galleryItems, startIdx) ->
                    InAppMediaGalleryDialog(
                        items = galleryItems,
                        initialIndex = startIdx,
                        onDismiss = { tabGalleryState = null },
                        onOpenExternal = { item ->
                            MediaHelper.openFileExternally(context, item.pathOrUri, item.fileName)
                        },
                    )
                }

                approval?.let { req ->
                    AlertDialog(
                        onDismissRequest = { req.onDecision(false, false, false) },
                        containerColor = ChatTopPillDark,
                        titleContentColor = Color.White,
                        textContentColor = Color.White,
                        title = { Text("Incoming from ${req.senderName}") },
                        text = {
                            Text(
                                "${req.displayName}\n${req.itemCount} item(s) • ${FormatUtils.formatBytes(req.totalSize)}\n" +
                                    "Key ID: ${PathSanitizer.formatFingerprintShort(req.senderFingerprint)}",
                            )
                        },
                        confirmButton = {
                            Button(onClick = { req.onDecision(true, true, false) }) { Text("Trust & Accept") }
                        },
                        dismissButton = {
                            TextButton(onClick = { req.onDecision(false, false, false) }) { Text("Decline") }
                        },
                    )
                }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val app = application as KoyShareApplication
        app.ensureNetworkRunning()
        if (app.settings.keepAliveInBackground) {
            KoyBackgroundService.start(this)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractShareIntent(intent)?.let { pendingShareState.value = it }
    }

    @Suppress("DEPRECATION")
    private fun extractShareIntent(intent: Intent?): PendingExternalShare? {
        if (intent == null) return null
        val syncSource = intent.getStringExtra("koy_sync_source").orEmpty()
        val syncRelPaths = intent.getStringArrayListExtra("koy_sync_relative_paths").orEmpty()
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                if (streamUri != null) {
                    PendingExternalShare(
                        uris = listOf(streamUri),
                        sharedText = text,
                        syncSource = syncSource,
                        syncRelativePaths = syncRelPaths,
                    )
                } else if (text.isNotBlank()) {
                    PendingExternalShare(sharedText = text)
                } else null
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (!uris.isNullOrEmpty()) {
                    PendingExternalShare(
                        uris = uris,
                        syncSource = syncSource,
                        syncRelativePaths = syncRelPaths,
                    )
                } else null
            }
            else -> null
        }
    }
}

@Composable
private fun ShareToKoyPickerDialog(
    share: PendingExternalShare,
    devices: List<DeviceEntity>,
    groups: List<DeviceGroupEntity>,
    onDismiss: () -> Unit,
    onSendToAll: (skipDuplicates: Boolean) -> Unit,
    onSendToGroup: (DeviceGroupEntity, skipDuplicates: Boolean) -> Unit,
    onSendToDevice: (DeviceEntity, skipDuplicates: Boolean) -> Unit,
) {
    val onlineCount = devices.count { it.connectionStatus == "online" }
    var skipDuplicates by remember(share) { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ChatTopPillDark,
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = { Text("Share / Sync to KOY SHARE", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = ChatCardDark,
                    border = BorderStroke(1.dp, ChatCardBorderDark),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val isKoyVideoSync = share.syncSource == "koy_video_downloader"
                    val summary = when {
                        isKoyVideoSync && share.uris.size == 1 -> "Koy Video Sync · 1 download ready"
                        isKoyVideoSync && share.uris.size > 1 -> "Koy Video Sync · ${share.uris.size} downloads ready"
                        share.uris.size == 1 -> "1 file ready to send"
                        share.uris.size > 1 -> "${share.uris.size} files ready to send"
                        else -> share.sharedText.take(120)
                    }
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            summary,
                            color = if (isKoyVideoSync) KoyBlue else Color.White,
                            fontWeight = if (isKoyVideoSync) FontWeight.Bold else FontWeight.Normal,
                            fontSize = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (isKoyVideoSync) {
                            Text(
                                "Duplicates skipped automatically so both devices stay synced.",
                                color = ChatMutedDark,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }

                if (share.uris.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { skipDuplicates = !skipDuplicates },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.Checkbox(
                            checked = skipDuplicates,
                            onCheckedChange = { skipDuplicates = it },
                        )
                        Text(
                            "Sync mode: skip exact duplicates (មិនស្ទួន)",
                            color = Color.White,
                            fontSize = 12.sp,
                        )
                    }
                }

                // All Online Devices 1-tap option
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = KoyBlue.copy(alpha = 0.22f),
                    border = BorderStroke(1.dp, KoyBlue),
                    modifier = Modifier.fillMaxWidth().clickable(enabled = onlineCount > 0) { onSendToAll(skipDuplicates) },
                ) {
                    Row(modifier = Modifier.padding(11.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Devices, contentDescription = null, tint = KoyBlue, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text("All Online Devices", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text("$onlineCount online now", color = ChatMutedDark, fontSize = 11.sp)
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier.heightIn(max = 220.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(groups, key = { "sg:${it.id}" }) { grp ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = ChatCardDark,
                            border = BorderStroke(1.dp, ChatCardBorderDark),
                            modifier = Modifier.fillMaxWidth().clickable { onSendToGroup(grp, skipDuplicates) },
                        ) {
                            Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Groups, contentDescription = null, tint = KoyBlue, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(10.dp))
                                Text(grp.name, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            }
                        }
                    }
                    items(devices, key = { "sd:${it.id}" }) { dev ->
                        val online = dev.connectionStatus == "online"
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = ChatCardDark,
                            border = BorderStroke(1.dp, ChatCardBorderDark),
                            modifier = Modifier.fillMaxWidth().clickable { onSendToDevice(dev, skipDuplicates) },
                        ) {
                            Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.PhoneAndroid, contentDescription = null, tint = if (online) KoyOnline else ChatMutedDark, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(dev.deviceName, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                    Text(if (online) "Online" else "Offline", color = if (online) KoyOnline else ChatMutedDark, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
