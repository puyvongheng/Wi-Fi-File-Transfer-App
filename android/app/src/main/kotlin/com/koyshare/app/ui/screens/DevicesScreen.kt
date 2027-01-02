package com.koyshare.app.ui.screens

import android.Manifest
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import com.koyshare.app.util.WifiStatusHelper
import com.koyshare.app.util.appStrings
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Laptop
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Tablet
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.koyshare.app.ui.components.AttachmentBottomSheet
import com.koyshare.app.ui.components.DeviceProfileDialog
import com.koyshare.app.ui.theme.ChatBubbleOutEnd
import com.koyshare.app.ui.theme.ChatBubbleOutStart
import com.koyshare.app.ui.theme.KoyBlue
import com.koyshare.app.ui.theme.KoyDanger
import com.koyshare.app.ui.theme.KoyOnline
import com.koyshare.app.util.MediaHelper
import com.koyshare.core.config.AvatarStore
import com.koyshare.core.model.TrustStatus
import com.koyshare.database.DeviceEntity
import com.koyshare.database.DeviceGroupEntity
import com.koyshare.database.DeviceLastMessage
import com.koyshare.database.KoyShareRepository
import com.koyshare.database.TransferEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun DevicesScreen(
    devices: List<DeviceEntity>,
    groups: List<DeviceGroupEntity>,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onDeviceClick: (DeviceEntity) -> Unit,
    onGroupClick: (DeviceGroupEntity) -> Unit,
    onCreateGroupClick: () -> Unit,
    onBroadcastClick: () -> Unit,
    onRenameDevice: (deviceId: String, newName: String) -> Unit = { _, _ -> },
    onDeleteDevices: (deviceIds: List<String>) -> Unit = {},
    onSetTrust: (deviceId: String, trust: TrustStatus) -> Unit = { _, _ -> },
    onClearChat: (deviceId: String) -> Unit = {},
    onEditGroup: (DeviceGroupEntity) -> Unit = {},
    onDeleteGroup: (String) -> Unit = {},
    onCreateGroupFromDevices: (List<String>) -> Unit = {},
    onSendFilesToDevices: (deviceIds: List<String>, uris: List<Uri>, isFolder: Boolean) -> Unit = { _, _, _ -> },
    onSendTextToDevices: (deviceIds: List<String>, text: String) -> Unit = { _, _ -> },
    avatarRevision: Long = 0L,
    latestMessages: Map<String, DeviceLastMessage> = emptyMap(),
    unreadDeviceCounts: Map<String, Int> = emptyMap(),
    unreadGroupCounts: Map<String, Int> = emptyMap(),
    transfers: List<TransferEntity> = emptyList(),
    reachableAddresses: List<Pair<String, String>> = emptyList(),
    onConnectRemotePeer: (String, Int, (Boolean, String) -> Unit) -> Unit = { _, _, _ -> },
    isScanning: Boolean = false,
    scanStatus: String = "",
    onScanMissing: () -> Unit = onRefresh,
    onPingDevice: (DeviceEntity, (Boolean, String) -> Unit) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val strings = appStrings()
    var wifiInfo by remember { mutableStateOf(WifiStatusHelper.readCurrentWifiInfo(context)) }
    var txMBps by remember { mutableStateOf(0.0) }
    var rxMBps by remember { mutableStateOf(0.0) }
    val locationPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        wifiInfo = WifiStatusHelper.readCurrentWifiInfo(context)
    }
    LaunchedEffect(Unit) {
        var (prevTx, prevRx) = WifiStatusHelper.readTotalNetworkBytes()
        var prevNs = System.nanoTime()
        var tick = 0
        while (true) {
            delay(1_000L)
            tick++
            val nowNs = System.nanoTime()
            val dtSec = ((nowNs - prevNs) / 1e9).coerceAtLeast(0.1)
            val (curTx, curRx) = WifiStatusHelper.readTotalNetworkBytes()
            txMBps = if (curTx >= prevTx) ((curTx - prevTx) / dtSec) / (1024.0 * 1024.0) else 0.0
            rxMBps = if (curRx >= prevRx) ((curRx - prevRx) / dtSec) / (1024.0 * 1024.0) else 0.0
            prevTx = curTx
            prevRx = curRx
            prevNs = nowNs
            if (tick % 3 == 0) {
                wifiInfo = WifiStatusHelper.readCurrentWifiInfo(context)
            }
        }
    }
    val selfAvatarBmp by produceState<Bitmap?>(initialValue = null, avatarRevision) {
        value = withContext(Dispatchers.IO) {
            val f = AvatarStore.getSelfAvatarFile(context) ?: return@withContext null
            try { BitmapFactory.decodeFile(f.absolutePath) } catch (_: Exception) { null }
        }
    }
    val filtered = devices.filter {
        searchQuery.isBlank() ||
            it.deviceName.contains(searchQuery, ignoreCase = true) ||
            it.operatingSystem.contains(searchQuery, ignoreCase = true)
    }
    val onlineCount = devices.count { it.connectionStatus == "online" }

    var selectMode by remember { mutableStateOf(false) }
    var navMenuExpanded by remember { mutableStateOf(false) }
    val selectedIds = remember { mutableStateListOf<String>() }
    var actionDevice by remember { mutableStateOf<DeviceEntity?>(null) }
    var profileDeviceId by remember { mutableStateOf<String?>(null) }
    var showConnectOnlineDialog by remember { mutableStateOf(false) }
    var onlineHostInput by remember { mutableStateOf("") }
    var onlinePortInput by remember { mutableStateOf("47890") }
    var renameTarget by remember { mutableStateOf<DeviceEntity?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var actionGroup by remember { mutableStateOf<DeviceGroupEntity?>(null) }
    var showMultiAttachSheet by remember { mutableStateOf(false) }
    var pendingSendDeviceIds by remember { mutableStateOf<List<String>>(emptyList()) }

    val multiFilePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty() && pendingSendDeviceIds.isNotEmpty()) {
            onSendFilesToDevices(pendingSendDeviceIds, uris, false)
            Toast.makeText(context, "Sending ${uris.size} file(s) to ${pendingSendDeviceIds.size} device(s)", Toast.LENGTH_SHORT).show()
            selectMode = false
            selectedIds.clear()
        }
    }
    val multiFolderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri != null && pendingSendDeviceIds.isNotEmpty()) {
            onSendFilesToDevices(pendingSendDeviceIds, listOf(treeUri), true)
            Toast.makeText(context, "Sending folder to ${pendingSendDeviceIds.size} device(s)", Toast.LENGTH_SHORT).show()
            selectMode = false
            selectedIds.clear()
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
        if (selectMode) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = {
                    selectMode = false
                    selectedIds.clear()
                }) {
                    Icon(Icons.Default.Close, contentDescription = "Cancel")
                }
                Text(
                    "${selectedIds.size} selected",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = {
                    selectedIds.clear()
                    selectedIds.addAll(filtered.map { it.id })
                }) {
                    Icon(Icons.Default.SelectAll, contentDescription = "Select All")
                }
                IconButton(
                    enabled = selectedIds.isNotEmpty(),
                    onClick = {
                        pendingSendDeviceIds = selectedIds.toList()
                        showMultiAttachSheet = true
                    },
                ) {
                    Icon(
                        Icons.Default.AttachFile,
                        contentDescription = if (strings.langCode == "km") "ផ្ញើឯកសារទៅឧបករណ៍ដែលបានជ្រើស" else "Send files to selected devices",
                        tint = if (selectedIds.isNotEmpty()) KoyBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    enabled = selectedIds.isNotEmpty(),
                    onClick = {
                        val ids = selectedIds.toList()
                        selectMode = false
                        selectedIds.clear()
                        onCreateGroupFromDevices(ids)
                    },
                ) {
                    Icon(Icons.Default.GroupAdd, contentDescription = "Create Group")
                }
                IconButton(
                    enabled = selectedIds.isNotEmpty(),
                    onClick = {
                        val ids = selectedIds.toList()
                        selectMode = false
                        selectedIds.clear()
                        onDeleteDevices(ids)
                    },
                ) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete Selected", tint = KoyDanger)
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (selfAvatarBmp != null) {
                    Image(
                        bitmap = selfAvatarBmp!!.asImageBitmap(),
                        contentDescription = "My Profile",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(36.dp).clip(CircleShape),
                    )
                }
                Surface(
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = if (isScanning) strings.scanningLan else strings.searchDevices,
                                    color = if (isScanning) KoyBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = onSearchChange,
                                singleLine = true,
                                textStyle = TextStyle(
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 14.sp,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { onSearchChange("") },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Clear search",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
                Box {
                    IconButton(onClick = { navMenuExpanded = true }) {
                        if (isScanning) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = KoyBlue)
                        } else {
                            Icon(Icons.Default.MoreVert, contentDescription = "More options")
                        }
                    }
                    DropdownMenu(
                        expanded = navMenuExpanded,
                        onDismissRequest = { navMenuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(if (isScanning) strings.scanningLan else "Scan / Refresh") },
                            leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null, tint = KoyBlue) },
                            enabled = !isScanning,
                            onClick = {
                                navMenuExpanded = false
                                onScanMissing()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(strings.addContactByIp) },
                            leadingIcon = { Icon(Icons.Default.PersonAdd, contentDescription = null, tint = KoyBlue) },
                            onClick = {
                                navMenuExpanded = false
                                showConnectOnlineDialog = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Create Group") },
                            leadingIcon = { Icon(Icons.Default.GroupAdd, contentDescription = null) },
                            onClick = {
                                navMenuExpanded = false
                                onCreateGroupClick()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Select Devices") },
                            leadingIcon = { Icon(Icons.Default.SelectAll, contentDescription = null) },
                            onClick = {
                                navMenuExpanded = false
                                selectMode = true
                            },
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // 2027 Glass Live Wi-Fi Name, Standard, GHz & Runtime MB/s Telemetry Pill
        val needsSsidPerm = wifiInfo.isWifi && wifiInfo.ssid.isBlank()
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (needsSsidPerm) {
                        Modifier.clickable {
                            locationPermLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                        }
                    } else {
                        Modifier
                    },
                ),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(
                            if (wifiInfo.isWifi) KoyOnline.copy(alpha = 0.16f)
                            else KoyBlue.copy(alpha = 0.16f),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.Wifi,
                        contentDescription = null,
                        tint = if (wifiInfo.isWifi) KoyOnline else KoyBlue,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        wifiInfo.summaryLine(),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val speedLine = "↑ %.1f MB/s  ↓ %.1f MB/s".format(txMBps, rxMBps)
                    val ipSuffix = reachableAddresses.firstOrNull()?.second?.let { " • $it" }.orEmpty()
                    Text(
                        speedLine + ipSuffix,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (needsSsidPerm) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = KoyBlue.copy(alpha = 0.14f),
                    ) {
                        Text(
                            "Wi-Fi Name",
                            color = KoyBlue,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                } else if (wifiInfo.standardLabel.contains("6") || wifiInfo.standardLabel.contains("7")) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = KoyOnline.copy(alpha = 0.18f),
                    ) {
                        Text(
                            "ULTRA",
                            color = KoyOnline,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Broadcast "All Devices" card
        Card(
            modifier = Modifier.fillMaxWidth().combinedClickable(onClick = { onBroadcastClick() }),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
        ) {
            Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.Devices, contentDescription = null, tint = Color.White)
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Send to All Online Devices", fontWeight = FontWeight.Bold)
                    Text("$onlineCount device(s) ready", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        if (filtered.isEmpty() && groups.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "Scanning local Wi-Fi for KOY SHARE devices...",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (groups.isNotEmpty()) {
                    item(key = "hdr_groups") {
                        Text(
                            "GROUPS  •  long-press to edit / delete",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 4.dp, top = 2.dp),
                        )
                    }
                    items(groups, key = { "grp:${it.id}" }) { grp ->
                        val memberIds = KoyShareRepository.parseMemberIds(grp.memberIdsJson).toSet()
                        val onlineMembers = devices.count { it.id in memberIds && it.connectionStatus == "online" }
                        val grpUnread = unreadGroupCounts[grp.id] ?: 0
                        Card(
                            modifier = Modifier.fillMaxWidth().combinedClickable(
                                onClick = { onGroupClick(grp) },
                                onLongClick = { actionGroup = grp },
                            ),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        ) {
                            Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(Brush.linearGradient(listOf(ChatBubbleOutStart, ChatBubbleOutEnd))),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Default.Groups, contentDescription = null, tint = Color.White)
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(grp.name, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${memberIds.size} members • $onlineMembers online",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (onlineMembers > 0) KoyOnline else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (grpUnread > 0) {
                                    UnreadCountPill(grpUnread)
                                }
                            }
                        }
                    }
                }
                if (filtered.isNotEmpty()) {
                    item(key = "hdr_devices") {
                        Text(
                            "DEVICES  •  long-press for options",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 4.dp, top = 6.dp),
                        )
                    }
                    items(filtered, key = { it.id }) { dev ->
                        val checked = dev.id in selectedIds
                        DeviceRowCard(
                            dev = dev,
                            selectMode = selectMode,
                            checked = checked,
                            avatarRevision = avatarRevision,
                            lastMsg = latestMessages[dev.id],
                            unreadCount = unreadDeviceCounts[dev.id] ?: 0,
                            onClick = {
                                if (selectMode) {
                                    if (checked) selectedIds.remove(dev.id) else selectedIds.add(dev.id)
                                } else {
                                    onDeviceClick(dev)
                                }
                            },
                            onLongClick = { actionDevice = dev },
                        )
                    }
                }
            }
        }
    }

    // Material 3 Modal Bottom Sheet for Long-press Device Actions
    actionDevice?.let { dev ->
        val trusted = dev.trustStatus == "trusted"
        val blocked = dev.trustStatus == "blocked"
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { actionDevice = null },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 14.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
                    Text(dev.deviceName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        "${if (dev.connectionStatus == "online") "Online" else "Offline"} • ${dev.operatingSystem.replaceFirstChar { it.uppercase() }} ${dev.osVersion}".trim(),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (dev.connectionStatus == "online") KoyOnline else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SheetActionItem(Icons.Default.Person, "View Profile / Info", MaterialTheme.colorScheme.primary) {
                    profileDeviceId = dev.id
                    actionDevice = null
                }
                SheetActionItem(Icons.Default.NetworkPing, "Ping Device (Test Latency)", KoyOnline) {
                    actionDevice = null
                    android.widget.Toast.makeText(context, "${strings.pinging} ${dev.deviceName}", android.widget.Toast.LENGTH_SHORT).show()
                    onPingDevice(dev) { _, msg ->
                        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
                SheetActionItem(Icons.Default.SelectAll, "Select Multiple", MaterialTheme.colorScheme.secondary) {
                    selectMode = true
                    if (dev.id !in selectedIds) selectedIds.add(dev.id)
                    actionDevice = null
                }
                SheetActionItem(Icons.Default.Edit, "Edit Name", MaterialTheme.colorScheme.onSurfaceVariant) {
                    renameInput = dev.deviceName
                    renameTarget = dev
                    actionDevice = null
                }
                SheetActionItem(
                    Icons.Default.VerifiedUser,
                    if (trusted) "Untrust Device" else "Trust Device",
                    if (trusted) KoyOnline else MaterialTheme.colorScheme.primary,
                ) {
                    onSetTrust(dev.id, if (trusted) TrustStatus.UNKNOWN else TrustStatus.TRUSTED)
                    actionDevice = null
                }
                SheetActionItem(
                    Icons.Default.Block,
                    if (blocked) "Unblock Device" else "Block Device",
                    MaterialTheme.colorScheme.error,
                ) {
                    onSetTrust(dev.id, if (blocked) TrustStatus.UNKNOWN else TrustStatus.BLOCKED)
                    actionDevice = null
                }
                SheetActionItem(Icons.Default.DeleteSweep, "Clear Chat History", MaterialTheme.colorScheme.onSurfaceVariant) {
                    onClearChat(dev.id)
                    actionDevice = null
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 4.dp))
                SheetActionItem(Icons.Default.Delete, "Delete Device", MaterialTheme.colorScheme.error) {
                    onDeleteDevices(listOf(dev.id))
                    actionDevice = null
                }
            }
        }
    }

    profileDeviceId?.let { pid ->
        val pDev = devices.firstOrNull { it.id == pid }
        if (pDev != null) {
            val trusted = pDev.trustStatus == "trusted"
            val blocked = pDev.trustStatus == "blocked"
            DeviceProfileDialog(
                device = pDev,
                transfers = transfers,
                avatarRevision = avatarRevision,
                onDismiss = { profileDeviceId = null },
                onPing = { cb -> onPingDevice(pDev, cb) },
                onCall = { _ ->
                    profileDeviceId = null
                    onDeviceClick(pDev)
                },
                onTrustToggle = {
                    onSetTrust(pDev.id, if (trusted) TrustStatus.UNKNOWN else TrustStatus.TRUSTED)
                },
                onBlockToggle = {
                    onSetTrust(pDev.id, if (blocked) TrustStatus.UNKNOWN else TrustStatus.BLOCKED)
                },
                onRename = { newName -> onRenameDevice(pDev.id, newName) },
                onOpenTransfer = { tr ->
                    if (tr.localRootPath.isNotBlank()) {
                        MediaHelper.openFileExternally(context, tr.localRootPath, tr.fileName)
                    } else {
                        profileDeviceId = null
                        onDeviceClick(pDev)
                    }
                },
            )
        } else {
            profileDeviceId = null
        }
    }

    if (showConnectOnlineDialog) {
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showConnectOnlineDialog = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        modifier = Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.PersonAdd, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    }
                    Column {
                        Text(strings.addContactByIp, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            "Wi-Fi / LAN IP or Virtual VPN IP",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (reachableAddresses.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("THIS PHONE'S IP", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            reachableAddresses.take(3).forEach { (lbl, ep) ->
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(lbl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(ep, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                    }
                                    IconButton(onClick = {
                                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(ep))
                                        android.widget.Toast.makeText(context, "Copied $ep", android.widget.Toast.LENGTH_SHORT).show()
                                    }) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = strings.copy, tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = onlineHostInput,
                    onValueChange = { onlineHostInput = it },
                    label = { Text("Device IP Address") },
                    placeholder = { Text("e.g. 192.168.1.50 or 10.x.x.x") },
                    shape = RoundedCornerShape(16.dp),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = onlinePortInput,
                    onValueChange = { onlinePortInput = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Port (default 47890)") },
                    shape = RoundedCornerShape(16.dp),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { showConnectOnlineDialog = false },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(0.45f).height(48.dp),
                    ) { Text(strings.cancel) }
                    Button(
                        enabled = onlineHostInput.isNotBlank(),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f).height(48.dp),
                        onClick = {
                            val raw = onlineHostInput.trim()
                            val port = if (raw.contains(":") && raw.count { it == ':' } == 1) {
                                raw.substringAfterLast(":").toIntOrNull() ?: 47890
                            } else {
                                onlinePortInput.toIntOrNull() ?: 47890
                            }
                            val host = if (raw.contains(":") && raw.count { it == ':' } == 1) {
                                raw.substringBeforeLast(":").trim()
                            } else raw
                            showConnectOnlineDialog = false
                            onConnectRemotePeer(host, port.coerceIn(1, 65535)) { ok, msg ->
                                val toastMsg = if (ok) msg else "$msg — make sure both devices are on the same Wi-Fi"
                                android.widget.Toast.makeText(context, toastMsg, android.widget.Toast.LENGTH_LONG).show()
                            }
                        },
                    ) { Text(strings.connectAndAdd) }
                }
            }
        }
    }

    // Rename Device Dialog (Material 3 adaptive)
    renameTarget?.let { dev ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Edit Device Name", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    shape = RoundedCornerShape(16.dp),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = renameInput.isNotBlank(),
                    onClick = {
                        onRenameDevice(dev.id, renameInput.trim())
                        renameTarget = null
                    },
                ) { Text(strings.save) }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text(strings.cancel) } },
        )
    }

    // Material 3 Modal Bottom Sheet for Long-press Group Actions
    actionGroup?.let { grp ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { actionGroup = null },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 14.dp),
            ) {
                Text(
                    grp.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SheetActionItem(Icons.Default.Groups, "Open Group", MaterialTheme.colorScheme.primary) {
                    onGroupClick(grp)
                    actionGroup = null
                }
                SheetActionItem(Icons.Default.Edit, "Edit Group", MaterialTheme.colorScheme.secondary) {
                    onEditGroup(grp)
                    actionGroup = null
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 4.dp))
                SheetActionItem(Icons.Default.Delete, "Delete Group", MaterialTheme.colorScheme.error) {
                    onDeleteGroup(grp.id)
                    actionGroup = null
                }
            }
        }
    }

    if (showMultiAttachSheet && pendingSendDeviceIds.isNotEmpty()) {
        AttachmentBottomSheet(
            onDismiss = { showMultiAttachSheet = false },
            onSendUris = { uris ->
                onSendFilesToDevices(pendingSendDeviceIds, uris, false)
                Toast.makeText(context, "Sending ${uris.size} item(s) to ${pendingSendDeviceIds.size} device(s)", Toast.LENGTH_SHORT).show()
                selectMode = false
                selectedIds.clear()
            },
            onSendFolderUri = { uri ->
                onSendFilesToDevices(pendingSendDeviceIds, listOf(uri), true)
                Toast.makeText(context, "Sending folder to ${pendingSendDeviceIds.size} device(s)", Toast.LENGTH_SHORT).show()
                selectMode = false
                selectedIds.clear()
            },
            onSendText = { body ->
                onSendTextToDevices(pendingSendDeviceIds, body)
                Toast.makeText(context, "Sent to ${pendingSendDeviceIds.size} device(s)", Toast.LENGTH_SHORT).show()
                selectMode = false
                selectedIds.clear()
            },
            onPickFiles = { multiFilePicker.launch(arrayOf("*/*")) },
            onPickFolder = { multiFolderPicker.launch(null) },
            onPickAudio = { multiFilePicker.launch(arrayOf("audio/*")) },
            onPickSystemGallery = { multiFilePicker.launch(arrayOf("image/*", "video/*")) },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SheetActionItem(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    ListItem(
        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = {
            Box(
                modifier = Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(tint.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
            }
        },
        headlineContent = {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = if (tint == MaterialTheme.colorScheme.error) tint else MaterialTheme.colorScheme.onSurface,
            )
        },
    )
}

@Composable
private fun UnreadCountPill(count: Int) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(KoyBlue)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(count.toString(), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeviceRowCard(
    dev: DeviceEntity,
    selectMode: Boolean,
    checked: Boolean,
    avatarRevision: Long,
    lastMsg: DeviceLastMessage?,
    unreadCount: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val context = LocalContext.current
    val online = dev.connectionStatus == "online"
    val icon = when (dev.deviceType) {
        "phone" -> Icons.Default.PhoneAndroid
        "tablet" -> Icons.Default.Tablet
        "laptop" -> Icons.Default.Laptop
        else -> Icons.Default.Computer
    }
    val peerAvatarBmp by produceState<Bitmap?>(initialValue = null, dev.id, avatarRevision) {
        value = withContext(Dispatchers.IO) {
            val f = AvatarStore.getPeerAvatarFile(context, dev.id) ?: return@withContext null
            try { BitmapFactory.decodeFile(f.absolutePath) } catch (_: Exception) { null }
        }
    }
    val subtitle = if (lastMsg != null) {
        when (lastMsg.messageType) {
            "transfer" -> "📎 ${lastMsg.body}"
            "call" -> "📞 ${lastMsg.body}"
            else -> lastMsg.body.replace('\n', ' ')
        }
    } else {
        "${if (online) "Online" else "Offline"} • ${dev.operatingSystem.replaceFirstChar { it.uppercase() }} ${dev.osVersion}".trim()
    }

    Card(
        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selectMode) {
                Checkbox(checked = checked, onCheckedChange = { onClick() })
                Spacer(Modifier.width(4.dp))
            }
            Box {
                Box(
                    modifier = Modifier.size(46.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    if (peerAvatarBmp != null) {
                        Image(
                            bitmap = peerAvatarBmp!!.asImageBitmap(),
                            contentDescription = dev.deviceName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    }
                }
                if (online) {
                    Box(
                        modifier = Modifier
                            .size(13.dp)
                            .align(Alignment.BottomEnd)
                            .clip(CircleShape)
                            .background(KoyOnline),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(dev.deviceName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (dev.trustStatus == "trusted") {
                        Text("TRUSTED", color = KoyOnline, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    }
                    if (lastMsg != null && lastMsg.createdAt > 0L) {
                        Text(MediaHelper.formatTime(lastMsg.createdAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (unreadCount > 0) {
                        UnreadCountPill(unreadCount)
                    }
                }
            }
        }
    }
}
