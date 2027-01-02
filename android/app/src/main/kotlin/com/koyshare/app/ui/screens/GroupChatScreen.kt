package com.koyshare.app.ui.screens

import android.Manifest
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.koyshare.app.MainViewModel
import com.koyshare.app.ui.components.AttachmentBottomSheet
import com.koyshare.app.ui.components.ForwardPickerDialog
import com.koyshare.app.ui.components.InlineAudioPlayerCard
import com.koyshare.app.ui.components.InlineVoiceNoteCard
import com.koyshare.app.ui.components.TransferFolderBrowserDialog
import com.koyshare.app.ui.components.formatTransferStatsLine
import com.koyshare.app.ui.theme.ChatBubbleOutEnd
import com.koyshare.app.ui.theme.ChatBubbleOutStart
import com.koyshare.app.ui.theme.KoyBlue
import com.koyshare.app.ui.theme.KoyDanger
import com.koyshare.app.ui.theme.KoyOnline
import com.koyshare.app.util.MediaHelper
import com.koyshare.core.model.FormatUtils
import com.koyshare.database.DeviceEntity
import com.koyshare.database.DeviceGroupEntity
import com.koyshare.database.GroupMessageEntity
import com.koyshare.database.KoyShareRepository
import com.koyshare.database.TransferEntity
import com.koyshare.database.TransferItemEntity
import kotlinx.coroutines.launch

private sealed interface GroupTimelineEntry {
    val key: String
    val createdAt: Long

    data class TextEntry(val msg: GroupMessageEntity) : GroupTimelineEntry {
        override val key: String = "gmsg:${msg.id}"
        override val createdAt: Long = msg.createdAt
    }

    data class TransferEntry(val transfer: TransferEntity) : GroupTimelineEntry {
        override val key: String = "gtr:${transfer.transferId}"
        override val createdAt: Long = transfer.createdAt
    }
}

@Composable
fun GroupEditorDialog(
    devices: List<DeviceEntity>,
    existingGroup: DeviceGroupEntity? = null,
    initialMemberIds: List<String>? = null,
    onDismiss: () -> Unit,
    onSave: (name: String, memberIds: List<String>) -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    var name by remember(existingGroup) { mutableStateOf(existingGroup?.name.orEmpty()) }
    val initialSelected = remember(existingGroup, initialMemberIds, devices) {
        when {
            existingGroup != null -> KoyShareRepository.parseMemberIds(existingGroup.memberIdsJson)
            initialMemberIds != null -> initialMemberIds
            else -> devices.filter { it.connectionStatus == "online" }.map { it.id }
        }
    }
    val selectedIds = remember(existingGroup) {
        mutableStateListOf<String>().apply { addAll(initialSelected) }
    }

    val cs = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = cs.surfaceContainerLow,
        titleContentColor = cs.onSurface,
        textContentColor = cs.onSurface,
        title = { Text(if (existingGroup != null) "Edit Group" else "Create Device Group", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = { Text("Group name (e.g. My PCs)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            selectedIds.clear()
                            selectedIds.addAll(devices.filter { it.connectionStatus == "online" }.map { it.id })
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) { Text("All Online") }
                    TextButton(
                        onClick = { selectedIds.clear() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) { Text("Clear") }
                }
                if (devices.isEmpty()) {
                    Text("No devices discovered yet.", color = cs.onSurfaceVariant, fontSize = 13.sp)
                } else {
                    LazyColumn(modifier = Modifier.height(210.dp)) {
                        items(devices, key = { it.id }) { dev ->
                            val checked = dev.id in selectedIds
                            val online = dev.connectionStatus == "online"
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        if (checked) selectedIds.remove(dev.id) else selectedIds.add(dev.id)
                                    }
                                    .padding(vertical = 4.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        if (isChecked && dev.id !in selectedIds) selectedIds.add(dev.id)
                                        if (!isChecked) selectedIds.remove(dev.id)
                                    },
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(dev.deviceName, color = cs.onSurface, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                    Text(
                                        "${if (online) "Online" else "Offline"} • ${dev.operatingSystem.replaceFirstChar { it.uppercase() }}",
                                        color = if (online) KoyOnline else cs.onSurfaceVariant,
                                        fontSize = 12.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            Row {
                if (existingGroup != null && onDelete != null) {
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete Group", tint = KoyDanger)
                    }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (name.isNotBlank() && selectedIds.isNotEmpty()) {
                        onSave(name.trim(), selectedIds.toList())
                    }
                },
                enabled = name.isNotBlank() && selectedIds.isNotEmpty(),
            ) {
                Text(if (existingGroup != null) "Save" else "Create")
            }
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GroupChatScreen(
    group: DeviceGroupEntity,
    devices: List<DeviceEntity>,
    viewModel: MainViewModel,
    onBack: () -> Unit,
    onDeleted: () -> Unit,
) {
    val context = LocalContext.current
    val groupMessages by viewModel.observeGroupMessages(group.id).collectAsState(initial = emptyList())
    val allGroups by viewModel.groups.collectAsState()
    val allTransfers by viewModel.transfers.collectAsState()
    var forwardTextTarget by remember { mutableStateOf<String?>(null) }
    var forwardTransferTarget by remember { mutableStateOf<TransferEntity?>(null) }
    val isRecordingVoice by viewModel.isRecordingVoice.collectAsState()
    val voicePermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.startVoiceRecording()
    }
    val groupTransfers = remember(allTransfers, group.id) { allTransfers.filter { it.groupId == group.id } }
    val memberIds = remember(group.memberIdsJson) { KoyShareRepository.parseMemberIds(group.memberIdsJson).toSet() }
    val members = remember(devices, memberIds) { devices.filter { it.id in memberIds } }
    val onlineCount = members.count { it.connectionStatus == "online" }
    val namesMap = remember(devices) { devices.associate { it.id to it.deviceName } }

    val timeline = remember(groupMessages, groupTransfers) {
        (groupMessages.map { GroupTimelineEntry.TextEntry(it) } +
            groupTransfers.map { GroupTimelineEntry.TransferEntry(it) })
            .sortedBy { it.createdAt }
    }

    val listState = rememberLazyListState()
    val textFieldState = rememberTextFieldState()
    val text = textFieldState.text.toString()
    val receiveContentListener = remember(group.id) {
        ReceiveContentListener { transferableContent ->
            if (!transferableContent.hasMediaType(MediaType.Image)) {
                return@ReceiveContentListener transferableContent
            }
            val clipData = transferableContent.clipEntry.clipData
            val copiedUris = mutableListOf<Uri>()
            for (i in 0 until clipData.itemCount) {
                val uri = clipData.getItemAt(i).uri ?: continue
                MediaHelper.copyContentUriToCacheFile(context, uri)?.let { copiedUris.add(it) }
            }
            if (copiedUris.isNotEmpty()) {
                viewModel.sendFilesToGroup(group, copiedUris, isFolder = false)
                Toast.makeText(context, "Sending pasted image...", Toast.LENGTH_SHORT).show()
            }
            transferableContent.consume { item -> item.uri != null }
        }
    }
    var showEditDialog by remember { mutableStateOf(false) }
    var groupCallPickerMode by remember { mutableStateOf<String?>(null) }
    var pendingGroupCallTarget by remember { mutableStateOf<Pair<DeviceEntity, String>?>(null) }
    val groupCallPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val req = pendingGroupCallTarget
        pendingGroupCallTarget = null
        if (req != null && grants[Manifest.permission.RECORD_AUDIO] == true) {
            viewModel.startCall(req.first, req.second)
        }
    }
    fun startGroupMemberCall(target: DeviceEntity, mode: String) {
        pendingGroupCallTarget = target to mode
        val perms = if (mode == "video") arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        else arrayOf(Manifest.permission.RECORD_AUDIO)
        groupCallPermLauncher.launch(perms)
    }
    fun launchGroupCall(mode: String) {
        val onlineMembers = members.filter { it.connectionStatus == "online" }
        when {
            onlineMembers.isEmpty() -> Unit
            onlineMembers.size == 1 -> startGroupMemberCall(onlineMembers.first(), mode)
            else -> groupCallPickerMode = mode
        }
    }
    var previewPair by remember { mutableStateOf<Pair<String, String>?>(null) }
    var browsingTransfer by remember { mutableStateOf<TransferEntity?>(null) }
    var browsingItems by remember { mutableStateOf<List<TransferItemEntity>>(emptyList()) }
    var actionGroupMsg by remember { mutableStateOf<GroupMessageEntity?>(null) }
    var editGroupMsgTarget by remember { mutableStateOf<GroupMessageEntity?>(null) }
    var editGroupMsgInput by remember { mutableStateOf("") }
    var deleteGroupTransferTarget by remember { mutableStateOf<TransferEntity?>(null) }
    var showAttachmentSheet by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(browsingTransfer) {
        val bt = browsingTransfer
        browsingItems = if (bt != null) viewModel.getTransferItems(bt.transferId) else emptyList()
    }

    val galleryPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) viewModel.sendFilesToGroup(group, uris, isFolder = false)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) viewModel.sendFilesToGroup(group, uris, isFolder = false)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) viewModel.sendFilesToGroup(group, listOf(uri), isFolder = true)
    }

    val coroutineScope = rememberCoroutineScope()
    val isNearBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount <= 1 || lastVisible >= info.totalItemsCount - 2
        }
    }
    val lastEntry = timeline.lastOrNull()
    val lastEntryIsOutgoing = when (lastEntry) {
        is GroupTimelineEntry.TextEntry -> lastEntry.msg.sentCount >= 0
        is GroupTimelineEntry.TransferEntry -> lastEntry.transfer.direction == "outgoing"
        null -> false
    }
    val lastTransferStatus = (lastEntry as? GroupTimelineEntry.TransferEntry)?.transfer?.status

    LaunchedEffect(group.id, timeline.isNotEmpty()) {
        if (timeline.isNotEmpty()) {
            listState.scrollToItem(timeline.lastIndex, Int.MAX_VALUE / 2)
        }
    }

    LaunchedEffect(timeline.size, lastEntry?.key, lastTransferStatus) {
        if (timeline.isNotEmpty() && (lastEntryIsOutgoing || isNearBottom)) {
            listState.animateScrollToItem(timeline.lastIndex, Int.MAX_VALUE / 2)
        }
    }

    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = cs.background,
        contentColor = cs.onBackground,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val step = 64.dp.toPx()
                val dotColor = cs.onBackground.copy(alpha = 0.04f)
                var y = 24f
                var row = 0
                while (y < size.height) {
                    var x = if (row % 2 == 0) 24f else 56f
                    while (x < size.width) {
                        drawCircle(color = dotColor, radius = 3.dp.toPx(), center = Offset(x, y))
                        x += step
                    }
                    y += step
                    row++
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                // Floating pill top bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(cs.surfaceContainerLow.copy(alpha = 0.94f))
                            .clickable { onBack() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = cs.onSurface)
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(26.dp))
                            .background(cs.surfaceContainerLow.copy(alpha = 0.94f))
                            .clickable { showEditDialog = true }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Brush.linearGradient(listOf(ChatBubbleOutStart, ChatBubbleOutEnd))),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Default.Groups, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(group.name, color = cs.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${members.size} members • $onlineCount online",
                                color = if (onlineCount > 0) KoyOnline else cs.onSurfaceVariant,
                                fontSize = 12.sp,
                                maxLines = 1,
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(cs.surfaceContainerLow.copy(alpha = 0.94f))
                            .clickable(enabled = onlineCount > 0) { launchGroupCall("audio") },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.Call, contentDescription = "Group Voice Call", tint = if (onlineCount > 0) cs.primary else cs.onSurfaceVariant, modifier = Modifier.size(19.dp))
                    }

                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(cs.surfaceContainerLow.copy(alpha = 0.94f))
                            .clickable(enabled = onlineCount > 0) { launchGroupCall("video") },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.Videocam, contentDescription = "Group Video Call", tint = if (onlineCount > 0) KoyOnline else cs.onSurfaceVariant, modifier = Modifier.size(19.dp))
                    }

                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(cs.surfaceContainerLow.copy(alpha = 0.94f))
                            .clickable { showEditDialog = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = "Edit Group", tint = cs.onSurface, modifier = Modifier.size(19.dp))
                    }
                }

                // Timeline
                if (timeline.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Surface(shape = RoundedCornerShape(16.dp), color = cs.surfaceContainerLow.copy(alpha = 0.9f)) {
                            Text(
                                "Send once to all ${members.size} member(s) in \"${group.name}\"!",
                                color = cs.onSurfaceVariant,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                            )
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                        items(timeline, key = { it.key }) { entry ->
                            val isIncomingEntry = when (entry) {
                                is GroupTimelineEntry.TextEntry -> entry.msg.sentCount < 0
                                is GroupTimelineEntry.TransferEntry -> entry.transfer.direction == "incoming"
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = if (isIncomingEntry) Arrangement.Start else Arrangement.End,
                            ) {
                                when (entry) {
                                    is GroupTimelineEntry.TextEntry -> {
                                        if (entry.msg.sentCount < 0) {
                                            val lines = entry.msg.body.split('\n', limit = 2)
                                            val senderLabel = if (lines.size == 2) lines[0] else ""
                                            val msgText = if (lines.size == 2) lines[1] else entry.msg.body
                                            val shape = RoundedCornerShape(18.dp, 18.dp, 18.dp, 5.dp)
                                            Surface(
                                                shape = shape,
                                                color = cs.surfaceContainerHigh,
                                                border = BorderStroke(1.dp, cs.outlineVariant),
                                                modifier = Modifier
                                                    .widthIn(max = 290.dp)
                                                    .combinedClickable(onClick = {}, onLongClick = { actionGroupMsg = entry.msg }),
                                            ) {
                                                Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp)) {
                                                    if (senderLabel.isNotBlank()) {
                                                        Text(senderLabel, color = cs.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                        Spacer(Modifier.height(2.dp))
                                                    }
                                                    Text(msgText, color = cs.onSurface, fontSize = 15.sp)
                                                    Spacer(Modifier.height(3.dp))
                                                    Text(
                                                        MediaHelper.formatTime(entry.msg.createdAt),
                                                        color = cs.onSurfaceVariant,
                                                        fontSize = 10.sp,
                                                        modifier = Modifier.align(Alignment.End),
                                                    )
                                                }
                                            }
                                        } else {
                                            val shape = RoundedCornerShape(18.dp, 18.dp, 5.dp, 18.dp)
                                            Column(
                                                modifier = Modifier
                                                    .widthIn(max = 290.dp)
                                                    .clip(shape)
                                                    .background(Brush.horizontalGradient(listOf(ChatBubbleOutStart, ChatBubbleOutEnd)), shape)
                                                    .combinedClickable(onClick = {}, onLongClick = { actionGroupMsg = entry.msg })
                                                    .padding(horizontal = 13.dp, vertical = 9.dp),
                                            ) {
                                                Text(entry.msg.body, color = Color.White, fontSize = 15.sp)
                                                Spacer(Modifier.height(3.dp))
                                                Row(
                                                    modifier = Modifier.align(Alignment.End),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                ) {
                                                    Text(
                                                        "Sent to ${entry.msg.sentCount} • ${MediaHelper.formatTime(entry.msg.createdAt)}",
                                                        color = Color.White.copy(alpha = 0.78f),
                                                        fontSize = 10.sp,
                                                    )
                                                    Icon(Icons.Default.DoneAll, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                                                }
                                            }
                                        }
                                    }
                                    is GroupTimelineEntry.TransferEntry -> {
                                        val tr = entry.transfer
                                        val isIn = tr.direction == "incoming"
                                        val peerId = if (isIn) tr.sourceDevice else tr.destinationDevice
                                        val peerLabel = namesMap[peerId] ?: peerId.take(8)
                                        val badgeText = if (isIn) "From: $peerLabel" else "To: $peerLabel"
                                        if (!tr.isFolder && tr.itemCount == 1 && MediaHelper.isVoiceNoteFile(tr.fileName)) {
                                            InlineVoiceNoteCard(
                                                transfer = tr,
                                                isOutgoing = !isIn,
                                                timeLabel = MediaHelper.formatTime(tr.createdAt),
                                                headerBadge = badgeText,
                                                onRetry = { viewModel.retryTransfer(tr.transferId) },
                                            )
                                        } else if (!tr.isFolder && tr.itemCount == 1 && MediaHelper.isAudioFile(tr.fileName)) {
                                            InlineAudioPlayerCard(
                                                transfer = tr,
                                                isOutgoing = !isIn,
                                                timeLabel = MediaHelper.formatTime(tr.createdAt),
                                                headerBadge = badgeText,
                                                onOpenExternal = {
                                                    if (tr.localRootPath.isNotBlank()) {
                                                        MediaHelper.openFileExternally(context, tr.localRootPath, tr.fileName)
                                                    }
                                                },
                                                onRetry = { viewModel.retryTransfer(tr.transferId) },
                                            )
                                        } else {
                                            val canOpen = (tr.localRootPath.isNotBlank() || tr.isFolder || tr.itemCount > 1)
                                            val isImage = MediaHelper.isImageFile(tr.fileName) && !tr.isFolder
                                            val isPdf = MediaHelper.isPdfFile(tr.fileName) && !tr.isFolder
                                            val extLabel = if (tr.isFolder) "DIR" else MediaHelper.extensionOf(tr.fileName).uppercase().ifBlank { "FILE" }
                                            val thumb by produceState<Bitmap?>(null, tr.localRootPath) {
                                                value = if (tr.localRootPath.isNotBlank() && (isImage || isPdf)) {
                                                    MediaHelper.loadThumbnailBitmap(context, tr.localRootPath, tr.fileName, 400)
                                                } else null
                                            }

                                            val shape = if (isIn) {
                                                RoundedCornerShape(18.dp, 18.dp, 18.dp, 5.dp)
                                            } else {
                                                RoundedCornerShape(18.dp, 18.dp, 5.dp, 18.dp)
                                            }
                                            val cardBg = if (isIn) {
                                                Brush.horizontalGradient(listOf(cs.surfaceContainer, cs.surfaceContainer))
                                            } else {
                                                Brush.horizontalGradient(listOf(Color(0xFF284B7A), Color(0xFF425299)))
                                            }
                                            val cardFg = if (isIn) cs.onSurface else Color.White
                                            val cardMuted = if (isIn) cs.onSurfaceVariant else Color.White.copy(alpha = 0.78f)
                                            Column(
                                                modifier = Modifier
                                                    .widthIn(min = 240.dp, max = 300.dp)
                                                    .clip(shape)
                                                    .background(cardBg)
                                                    .combinedClickable(
                                                        onClick = {
                                                            if (canOpen) {
                                                                when {
                                                                    tr.isFolder || tr.itemCount > 1 -> browsingTransfer = tr
                                                                    isImage -> previewPair = tr.localRootPath to tr.fileName
                                                                    else -> MediaHelper.openFileExternally(context, tr.localRootPath, tr.fileName)
                                                                }
                                                            }
                                                        },
                                                        onLongClick = { deleteGroupTransferTarget = tr },
                                                    )
                                                    .padding(10.dp),
                                            ) {
                                                Text(
                                                    badgeText,
                                                    color = if (isIn) cs.primary else Color(0xFFE0D7FF),
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(cardFg.copy(alpha = 0.12f))
                                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                                )
                                                Spacer(Modifier.height(6.dp))
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    if (thumb != null) {
                                                        Image(
                                                            bitmap = thumb!!.asImageBitmap(),
                                                            contentDescription = tr.fileName,
                                                            contentScale = ContentScale.Crop,
                                                            modifier = Modifier.size(46.dp).clip(RoundedCornerShape(9.dp)),
                                                        )
                                                    } else {
                                                        Box(
                                                            modifier = Modifier.size(46.dp).clip(RoundedCornerShape(9.dp)).background(cardFg.copy(alpha = 0.12f)),
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            Text(extLabel.take(4), color = cardFg, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                                        }
                                                    }
                                                    Spacer(Modifier.width(10.dp))
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(tr.fileName, color = cardFg, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                                        Text(formatTransferStatsLine(tr), color = cardMuted, fontSize = 11.sp)
                                                    }
                                                }
                                                if (tr.status in listOf("queued", "connecting", "awaiting_approval", "transferring", "paused")) {
                                                    Spacer(Modifier.height(6.dp))
                                                    LinearProgressIndicator(
                                                        progress = { (tr.progress / 100.0).toFloat().coerceIn(0f, 1f) },
                                                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                                                        color = cs.primary,
                                                        trackColor = cardFg.copy(alpha = 0.2f),
                                                    )
                                                } else if (tr.status in listOf("failed", "rejected", "cancelled")) {
                                                    Spacer(Modifier.height(4.dp))
                                                    Text(tr.errorMessage.ifBlank { tr.status }, color = KoyDanger, fontSize = 11.sp)
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                                                    ) {
                                                        if (tr.direction == "outgoing") {
                                                            TextButton(onClick = { viewModel.retryTransfer(tr.transferId) }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) {
                                                                Icon(Icons.Default.Refresh, contentDescription = null, tint = cardFg, modifier = Modifier.size(14.dp))
                                                                Spacer(Modifier.width(3.dp))
                                                                Text("Retry", color = cardFg, fontSize = 11.sp)
                                                            }
                                                        }
                                                        TextButton(onClick = { viewModel.deleteTransfer(tr.transferId) }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) {
                                                            Icon(Icons.Default.Delete, contentDescription = null, tint = KoyDanger, modifier = Modifier.size(14.dp))
                                                            Spacer(Modifier.width(3.dp))
                                                            Text("Delete", color = KoyDanger, fontSize = 11.sp)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        }
                        if (!isNearBottom && timeline.isNotEmpty()) {
                            SmallFloatingActionButton(
                                onClick = {
                                    coroutineScope.launch {
                                        listState.animateScrollToItem(timeline.lastIndex, Int.MAX_VALUE / 2)
                                    }
                                },
                                shape = CircleShape,
                                containerColor = cs.surfaceContainerHigh,
                                contentColor = cs.onSurface,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(end = 14.dp, bottom = 12.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = "Jump to latest",
                                )
                            }
                        }
                    }
                }

                // Minimal Telegram-style composer: Paperclip | Text Input | Voice / Send
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(onClick = { showAttachmentSheet = true }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.AttachFile, contentDescription = "Attach", tint = cs.onSurfaceVariant)
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(28.dp))
                            .background(cs.surfaceContainerHigh)
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(modifier = Modifier.weight(1f).padding(vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                            if (text.isEmpty()) {
                                Text(
                                    if (isRecordingVoice) "Recording voice..." else "Send to group...",
                                    color = if (isRecordingVoice) KoyDanger else cs.onSurfaceVariant,
                                    fontSize = 15.sp,
                                )
                            }
                            BasicTextField(
                                state = textFieldState,
                                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                                textStyle = TextStyle(color = cs.onSurface, fontSize = 15.sp),
                                cursorBrush = SolidColor(cs.primary),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .contentReceiver(receiveContentListener),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(
                                if (isRecordingVoice) Brush.linearGradient(listOf(Color(0xFFE53935), Color(0xFFFF6B6B)))
                                else Brush.linearGradient(listOf(ChatBubbleOutStart, KoyBlue)),
                            )
                            .clickable {
                                if (text.isNotBlank()) {
                                    viewModel.sendTextToGroup(group, text)
                                    textFieldState.clearText()
                                } else if (isRecordingVoice) {
                                    viewModel.stopAndSendVoiceToGroup(group)
                                } else {
                                    voicePermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = when {
                                text.isNotBlank() -> Icons.AutoMirrored.Filled.Send
                                isRecordingVoice -> Icons.Default.Stop
                                else -> Icons.Default.Mic
                            },
                            contentDescription = "Send",
                            tint = Color.White,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
            }
        }
    }

    groupCallPickerMode?.let { mode ->
        val onlineMembers = members.filter { it.connectionStatus == "online" }
        AlertDialog(
            onDismissRequest = { groupCallPickerMode = null },
            containerColor = cs.surfaceContainerLow,
            titleContentColor = cs.onSurface,
            title = { Text("Choose Member to Call", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    onlineMembers.forEach { m ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = cs.surfaceContainer,
                            modifier = Modifier.fillMaxWidth().clickable {
                                groupCallPickerMode = null
                                startGroupMemberCall(m, mode)
                            },
                        ) {
                            Text(
                                m.deviceName,
                                color = cs.onSurface,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { groupCallPickerMode = null }) { Text("Cancel") } },
        )
    }

    if (showAttachmentSheet) {
        AttachmentBottomSheet(
            onDismiss = { showAttachmentSheet = false },
            onSendUris = { uris -> viewModel.sendFilesToGroup(group, uris, isFolder = false) },
            onSendFolderUri = { uri -> viewModel.sendFilesToGroup(group, listOf(uri), isFolder = true) },
            onSendText = { body -> viewModel.sendTextToGroup(group, body) },
            onPickFiles = { filePicker.launch(arrayOf("*/*")) },
            onPickFolder = { folderPicker.launch(null) },
            onPickAudio = { filePicker.launch(arrayOf("audio/*")) },
            onPickSystemGallery = { galleryPicker.launch(arrayOf("image/*", "video/*")) },
        )
    }

    if (showEditDialog) {
        GroupEditorDialog(
            devices = devices,
            existingGroup = group,
            onDismiss = { showEditDialog = false },
            onSave = { name, ids ->
                viewModel.saveGroup(name, ids, existingId = group.id)
                showEditDialog = false
            },
            onDelete = {
                viewModel.deleteGroup(group.id)
                showEditDialog = false
                onDeleted()
            },
        )
    }

    browsingTransfer?.let { bt ->
        TransferFolderBrowserDialog(
            transferTitle = bt.fileName,
            items = browsingItems,
            onPreviewImage = { pathOrUri, name -> previewPair = pathOrUri to name },
            onDismiss = { browsingTransfer = null },
        )
    }

    actionGroupMsg?.let { m ->
        val rawBody = if (m.sentCount < 0) m.body.substringAfter('\n', m.body) else m.body
        AlertDialog(
            onDismissRequest = { actionGroupMsg = null },
            containerColor = cs.surfaceContainerLow,
            titleContentColor = cs.onSurface,
            title = { Text("Group Message", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        "Copy Text",
                        color = cs.onSurface,
                        modifier = Modifier.fillMaxWidth().clickable {
                            clipboard.setText(AnnotatedString(rawBody))
                            actionGroupMsg = null
                        }.padding(vertical = 10.dp),
                    )
                    Text(
                        "Forward...",
                        color = cs.primary,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.fillMaxWidth().clickable {
                            forwardTextTarget = rawBody
                            actionGroupMsg = null
                        }.padding(vertical = 10.dp),
                    )
                    if (m.sentCount >= 0) {
                        Text(
                            "Edit Message",
                            color = cs.onSurface,
                            modifier = Modifier.fillMaxWidth().clickable {
                                editGroupMsgInput = m.body
                                editGroupMsgTarget = m
                                actionGroupMsg = null
                            }.padding(vertical = 10.dp),
                        )
                    }
                    Text(
                        "Delete Message",
                        color = KoyDanger,
                        modifier = Modifier.fillMaxWidth().clickable {
                            viewModel.deleteGroupMessage(m.id)
                            actionGroupMsg = null
                        }.padding(vertical = 10.dp),
                    )
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { actionGroupMsg = null }) { Text("Close") } },
        )
    }

    editGroupMsgTarget?.let { m ->
        AlertDialog(
            onDismissRequest = { editGroupMsgTarget = null },
            containerColor = cs.surfaceContainerLow,
            titleContentColor = cs.onSurface,
            title = { Text("Edit Message", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = editGroupMsgInput,
                    onValueChange = { editGroupMsgInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 4,
                )
            },
            confirmButton = {
                Button(
                    enabled = editGroupMsgInput.isNotBlank(),
                    onClick = {
                        viewModel.editGroupMessage(m.id, editGroupMsgInput.trim())
                        editGroupMsgTarget = null
                    },
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editGroupMsgTarget = null }) { Text("Cancel") } },
        )
    }

    deleteGroupTransferTarget?.let { tr ->
        val canForward = tr.status == "completed" || tr.direction == "outgoing"
        AlertDialog(
            onDismissRequest = { deleteGroupTransferTarget = null },
            containerColor = cs.surfaceContainerLow,
            titleContentColor = cs.onSurface,
            textContentColor = cs.onSurface,
            title = { Text(tr.fileName, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    if (canForward) {
                        Text(
                            "Forward...",
                            color = cs.primary,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.fillMaxWidth().clickable {
                                forwardTransferTarget = tr
                                deleteGroupTransferTarget = null
                            }.padding(vertical = 10.dp),
                        )
                    }
                    Text(
                        "Delete from Group",
                        color = KoyDanger,
                        modifier = Modifier.fillMaxWidth().clickable {
                            viewModel.deleteTransfer(tr.transferId)
                            deleteGroupTransferTarget = null
                        }.padding(vertical = 10.dp),
                    )
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { deleteGroupTransferTarget = null }) { Text("Close") } },
        )
    }

    forwardTextTarget?.let { msgText ->
        ForwardPickerDialog(
            previewTitle = "Forward Message",
            previewSubtitle = msgText,
            devices = devices,
            groups = allGroups,
            onDismiss = { forwardTextTarget = null },
            onConfirm = { toAll, chosenGroups, chosenDevices ->
                viewModel.forwardTextToTargets(msgText, chosenDevices, chosenGroups, toAll)
                forwardTextTarget = null
                android.widget.Toast.makeText(context, "Message forwarded", android.widget.Toast.LENGTH_SHORT).show()
            },
        )
    }

    forwardTransferTarget?.let { tr ->
        val kind = if (tr.isFolder) "Folder" else if (tr.itemCount > 1) "Files" else "File"
        ForwardPickerDialog(
            previewTitle = "Forward $kind: ${tr.fileName}",
            previewSubtitle = "${tr.itemCount} item(s) • ${FormatUtils.formatBytes(tr.fileSize)}",
            devices = devices,
            groups = allGroups,
            onDismiss = { forwardTransferTarget = null },
            onConfirm = { toAll, chosenGroups, chosenDevices ->
                viewModel.forwardTransferToTargets(tr.transferId, chosenDevices, chosenGroups, toAll)
                forwardTransferTarget = null
                android.widget.Toast.makeText(context, "Forwarding ${tr.fileName}...", android.widget.Toast.LENGTH_SHORT).show()
            },
        )
    }

    previewPair?.let { (pathOrUri, fileName) ->
        val bmp by produceState<Bitmap?>(null, pathOrUri) {
            value = MediaHelper.loadFullBitmap(context, pathOrUri, 2048)
        }
        Dialog(onDismissRequest = { previewPair = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.96f))) {
                if (bmp != null) {
                    Image(bitmap = bmp!!.asImageBitmap(), contentDescription = fileName, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(vertical = 64.dp))
                }
                Row(modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { previewPair = null }) { Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White) }
                    Text(fileName, color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = { MediaHelper.openFileExternally(context, pathOrUri, fileName) }) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open", tint = Color.White)
                    }
                }
            }
        }
    }
}
