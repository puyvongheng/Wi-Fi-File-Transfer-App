package com.koyshare.app.ui.screens

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import com.koyshare.app.ui.components.DeviceProfileDialog
import com.koyshare.app.ui.components.ForwardPickerDialog
import com.koyshare.app.ui.components.InAppMediaGalleryDialog
import com.koyshare.app.ui.components.InlineAudioPlayerCard
import com.koyshare.app.ui.components.InlineVoiceNoteCard
import com.koyshare.app.ui.components.MediaGalleryItem
import com.koyshare.app.ui.components.TransferFolderBrowserDialog
import com.koyshare.app.ui.components.formatTransferStatsLine
import com.koyshare.app.ui.theme.ChatBubbleOutStart
import com.koyshare.app.ui.theme.KoyBlue
import com.koyshare.app.ui.theme.KoyCallGreen
import com.koyshare.app.ui.theme.KoyDanger
import com.koyshare.app.ui.theme.KoyFailedBg
import com.koyshare.app.ui.theme.KoyFailedText
import com.koyshare.app.ui.theme.KoyOnline
import com.koyshare.app.ui.theme.KoySuccessBg
import com.koyshare.app.ui.theme.KoySuccessText
import com.koyshare.app.util.MediaHelper
import com.koyshare.core.config.AvatarStore
import com.koyshare.core.model.FormatUtils
import com.koyshare.core.model.TrustStatus
import com.koyshare.database.DeviceEntity
import com.koyshare.database.MessageEntity
import com.koyshare.database.TransferEntity
import com.koyshare.database.TransferItemEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val dateDividerFormatTl = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("MMM d, yyyy", Locale.US)
}

private fun formatDateDivider(tsMs: Long): String {
    if (tsMs <= 0L) return ""
    val nowCal = Calendar.getInstance()
    val msgCal = Calendar.getInstance().apply { timeInMillis = tsMs }
    val sameDay = nowCal.get(Calendar.YEAR) == msgCal.get(Calendar.YEAR) &&
        nowCal.get(Calendar.DAY_OF_YEAR) == msgCal.get(Calendar.DAY_OF_YEAR)
    if (sameDay) return "Today"
    val yestCal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
    val isYesterday = yestCal.get(Calendar.YEAR) == msgCal.get(Calendar.YEAR) &&
        yestCal.get(Calendar.DAY_OF_YEAR) == msgCal.get(Calendar.DAY_OF_YEAR)
    if (isYesterday) return "Yesterday"
    return dateDividerFormatTl.get()?.format(Date(tsMs)).orEmpty()
}

private data class GalleryOpenRequest(val items: List<MediaGalleryItem>, val initialIndex: Int)

private val WAVE_BARS = floatArrayOf(
    0.20f, 0.45f, 0.25f, 0.70f, 0.55f, 0.92f, 0.40f, 0.85f, 0.60f, 1.0f,
    0.72f, 0.45f, 0.80f, 0.35f, 0.58f, 0.90f, 0.48f, 0.72f, 0.30f, 0.65f,
    0.42f, 0.88f, 0.52f, 0.34f, 0.75f, 0.40f, 0.26f, 0.50f, 0.22f, 0.30f,
)

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun DeviceChatScreen(
    device: DeviceEntity,
    viewModel: MainViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val messages by viewModel.observeMessages(device.id).collectAsState(initial = emptyList())
    val allDevices by viewModel.devices.collectAsState()
    val allGroups by viewModel.groups.collectAsState()
    val transfers by viewModel.transfers.collectAsState()
    var forwardTextTarget by remember { mutableStateOf<String?>(null) }
    var forwardTransferTarget by remember { mutableStateOf<TransferEntity?>(null) }
    val typingPeers by viewModel.typingPeers.collectAsState()
    val isPeerTyping = device.id in typingPeers
    val isRecordingVoice by viewModel.isRecordingVoice.collectAsState()
    val avatarRevision by viewModel.avatarRevision.collectAsState()
    val peerAvatarBmp by produceState<Bitmap?>(initialValue = null, device.id, avatarRevision) {
        value = withContext(Dispatchers.IO) {
            val f = AvatarStore.getPeerAvatarFile(context, device.id) ?: return@withContext null
            try { BitmapFactory.decodeFile(f.absolutePath) } catch (_: Exception) { null }
        }
    }
    val transfersMap = remember(transfers) { transfers.associateBy { it.transferId } }
    val listState = rememberLazyListState()
    val textFieldState = rememberTextFieldState()
    val text = textFieldState.text.toString()
    var hadComposerText by remember { mutableStateOf(false) }
    LaunchedEffect(text) {
        val hasText = text.isNotBlank()
        if (hasText || hadComposerText) {
            hadComposerText = hasText
            viewModel.sendTyping(device, hasText)
        }
    }
    val receiveContentListener = remember(device.id) {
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
                viewModel.sendFilesToDevice(device, copiedUris, isFolder = false)
                Toast.makeText(context, "Sending pasted image...", Toast.LENGTH_SHORT).show()
            }
            transferableContent.consume { item -> item.uri != null }
        }
    }
    var galleryRequest by remember { mutableStateOf<GalleryOpenRequest?>(null) }
    var browsingTransfer by remember { mutableStateOf<TransferEntity?>(null) }
    var browsingItems by remember { mutableStateOf<List<TransferItemEntity>>(emptyList()) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showProfileDialog by remember { mutableStateOf(false) }
    var showAttachmentSheet by remember { mutableStateOf(false) }
    var actionMsg by remember { mutableStateOf<MessageEntity?>(null) }
    var editMsgTarget by remember { mutableStateOf<MessageEntity?>(null) }
    var editMsgInput by remember { mutableStateOf("") }
    var deleteTransferTarget by remember { mutableStateOf<TransferEntity?>(null) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val filteredMessages = remember(messages, transfersMap, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            messages
        } else {
            messages.filter { msg ->
                val tr = if (msg.messageType == "transfer") transfersMap[msg.transferId] else null
                msg.body.contains(q, ignoreCase = true) ||
                    (tr != null && tr.fileName.contains(q, ignoreCase = true))
            }
        }
    }
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(browsingTransfer) {
        val bt = browsingTransfer
        browsingItems = if (bt != null) viewModel.getTransferItems(bt.transferId) else emptyList()
    }

    val voicePermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.startVoiceRecording()
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) viewModel.sendFilesToDevice(device, uris, isFolder = false)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) viewModel.sendFilesToDevice(device, listOf(uri), isFolder = true)
    }

    val coroutineScope = rememberCoroutineScope()
    val isNearBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount <= 1 || lastVisible >= info.totalItemsCount - 2
        }
    }
    val lastMsg = filteredMessages.lastOrNull()
    val lastTransferStatus = if (lastMsg?.messageType == "transfer") {
        transfersMap[lastMsg.transferId]?.status
    } else {
        null
    }

    LaunchedEffect(device.id, filteredMessages.isNotEmpty()) {
        if (searchQuery.isBlank() && filteredMessages.isNotEmpty()) {
            listState.scrollToItem(filteredMessages.lastIndex, Int.MAX_VALUE / 2)
        }
    }

    LaunchedEffect(filteredMessages.size, lastMsg?.id, lastTransferStatus) {
        if (searchQuery.isBlank() && filteredMessages.isNotEmpty()) {
            if (lastMsg?.direction == "outgoing" || isNearBottom) {
                listState.animateScrollToItem(filteredMessages.lastIndex, Int.MAX_VALUE / 2)
            }
        }
    }

    LaunchedEffect(device.id, messages.size, device.connectionStatus) {
        val hasUnseen = messages.any {
            it.direction == "incoming" && it.messageType == "text" && it.status != "seen"
        }
        if (hasUnseen) {
            viewModel.markChatSeen(device)
        }
    }

    val online = device.connectionStatus == "online"
    val isTrusted = device.trustStatus == "trusted"

    var pendingCallMode by remember { mutableStateOf<String?>(null) }
    val callPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val mode = pendingCallMode
        pendingCallMode = null
        val audioOk = grants[Manifest.permission.RECORD_AUDIO] == true
        if (mode != null && audioOk) {
            viewModel.startCall(device, mode)
        } else if (mode != null) {
            Toast.makeText(context, "Microphone permission is required for calls", Toast.LENGTH_SHORT).show()
        }
    }
    fun launchCall(mode: String) {
        if (!online) {
            Toast.makeText(context, "${device.deviceName} is offline", Toast.LENGTH_SHORT).show()
            return
        }
        pendingCallMode = mode
        val perms = if (mode == "video") {
            arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        } else {
            arrayOf(Manifest.permission.RECORD_AUDIO)
        }
        callPermLauncher.launch(perms)
    }

    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = cs.background,
        contentColor = cs.onBackground,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // Top bar matching Reference Image 1
            Surface(color = cs.surfaceContainerLow, shadowElevation = 2.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = cs.onSurface)
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { showProfileDialog = true }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (peerAvatarBmp != null) {
                            Image(
                                bitmap = peerAvatarBmp!!.asImageBitmap(),
                                contentDescription = device.deviceName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(34.dp).clip(CircleShape),
                            )
                        } else {
                            Icon(
                                imageVector = if (device.deviceType in listOf("phone", "tablet")) Icons.Default.PhoneAndroid else Icons.Default.Computer,
                                contentDescription = null,
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(Modifier.width(8.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = device.deviceName,
                                color = cs.onSurface,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(if (online) KoyOnline else cs.onSurfaceVariant),
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = if (isPeerTyping) "typing..." else "${if (online) "Online" else "Offline"} • ${device.trustStatus.replaceFirstChar { it.uppercase() }}",
                                    color = if (isPeerTyping) cs.primary else if (online) KoyOnline else cs.onSurfaceVariant,
                                    fontSize = 12.sp,
                                    fontWeight = if (isPeerTyping) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More", tint = cs.onSurface)
                    }
                }
            }

            // Real-time in-chat search bar
            if (searchOpen) {
                Surface(color = cs.surfaceContainerHigh) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Default.Search, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (searchQuery.isEmpty()) {
                                Text("Search messages & files...", color = cs.onSurfaceVariant, fontSize = 13.sp)
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                textStyle = TextStyle(color = cs.onSurface, fontSize = 13.sp),
                                cursorBrush = SolidColor(cs.primary),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (searchQuery.isNotBlank()) {
                            Text(
                                "${filteredMessages.size}",
                                color = cs.primary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        IconButton(
                            onClick = {
                                if (searchQuery.isNotEmpty()) {
                                    searchQuery = ""
                                } else {
                                    searchOpen = false
                                }
                            },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Close search", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            // Messages timeline
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                itemsIndexed(filteredMessages, key = { _, it -> it.id }) { index, msg ->
                    val dateLabel = formatDateDivider(msg.createdAt)
                    val prevDateLabel = if (index > 0) formatDateDivider(filteredMessages[index - 1].createdAt) else ""
                    if (searchQuery.isBlank() && dateLabel.isNotEmpty() && dateLabel != prevDateLabel) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = cs.surfaceContainerHigh,
                            ) {
                                Text(
                                    text = dateLabel,
                                    color = cs.onSurfaceVariant,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                    val isOut = msg.direction == "outgoing"
                    val tr = if (msg.messageType == "transfer") transfersMap[msg.transferId] else null

                    when {
                        msg.messageType == "call" -> {
                            CallHistoryPill(body = msg.body)
                        }
                        tr != null && !tr.isFolder && tr.itemCount == 1 && MediaHelper.isVoiceNoteFile(tr.fileName) -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = if (isOut) Arrangement.End else Arrangement.Start,
                            ) {
                                InlineVoiceNoteCard(
                                    transfer = tr,
                                    isOutgoing = isOut,
                                    timeLabel = MediaHelper.formatTime(msg.createdAt),
                                    onRetry = { viewModel.retryTransfer(tr.transferId) },
                                )
                            }
                        }
                        tr != null && !tr.isFolder && tr.itemCount == 1 && MediaHelper.isAudioFile(tr.fileName) -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = if (isOut) Arrangement.End else Arrangement.Start,
                            ) {
                                InlineAudioPlayerCard(
                                    transfer = tr,
                                    isOutgoing = isOut,
                                    timeLabel = MediaHelper.formatTime(msg.createdAt),
                                    onOpenExternal = {
                                        if (tr.localRootPath.isNotBlank()) {
                                            MediaHelper.openFileExternally(context, tr.localRootPath, tr.fileName)
                                        }
                                    },
                                    onRetry = { viewModel.retryTransfer(tr.transferId) },
                                )
                            }
                        }
                        tr != null -> {
                            val albumItems by produceState<List<TransferItemEntity>>(
                                initialValue = emptyList(),
                                tr.transferId,
                                tr.status,
                                tr.itemCount,
                            ) {
                                value = if ((tr.isFolder || tr.itemCount > 1) && (tr.status == "completed" || isOut)) {
                                    viewModel.getTransferItems(tr.transferId)
                                } else {
                                    emptyList()
                                }
                            }
                            val mediaGalleryItems = remember(tr.localRootPath, tr.fileName, tr.status, albumItems) {
                                val list = mutableListOf<MediaGalleryItem>()
                                if (tr.status == "completed" || isOut) {
                                    if (albumItems.isNotEmpty()) {
                                        albumItems.forEach { it ->
                                            val name = it.relativePath.substringAfterLast('/')
                                            if (it.localPath.isNotBlank() && MediaHelper.isMediaFile(name)) {
                                                list.add(
                                                    MediaGalleryItem(
                                                        pathOrUri = it.localPath,
                                                        fileName = name,
                                                        isVideo = MediaHelper.isVideoFile(name),
                                                    ),
                                                )
                                            }
                                        }
                                    } else if (!tr.isFolder && tr.localRootPath.isNotBlank() && MediaHelper.isMediaFile(tr.fileName)) {
                                        list.add(
                                            MediaGalleryItem(
                                                pathOrUri = tr.localRootPath,
                                                fileName = tr.fileName,
                                                isVideo = MediaHelper.isVideoFile(tr.fileName),
                                            ),
                                        )
                                    }
                                }
                                list
                            }

                            if (mediaGalleryItems.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = if (isOut) Arrangement.End else Arrangement.Start,
                                ) {
                                    TelegramMediaAlbumBubble(
                                        transfer = tr,
                                        mediaItems = mediaGalleryItems,
                                        isOutgoing = isOut,
                                        senderLabel = if (isOut) "↑ You" else "↓ ${device.deviceName}",
                                        hasExtraFiles = tr.isFolder || tr.itemCount > mediaGalleryItems.size || mediaGalleryItems.size > 5,
                                        onOpenMedia = { idx ->
                                            galleryRequest = GalleryOpenRequest(mediaGalleryItems, idx)
                                        },
                                        onBrowseAll = { browsingTransfer = tr },
                                        onRetry = { viewModel.retryTransfer(tr.transferId) },
                                        onPause = { viewModel.pauseTransfer(tr.transferId) },
                                        onResume = { viewModel.resumeTransfer(tr.transferId) },
                                        onCancel = { viewModel.cancelTransfer(tr.transferId) },
                                        onDelete = { viewModel.deleteTransfer(tr.transferId) },
                                        onLongClick = { deleteTransferTarget = tr },
                                    )
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = if (isOut) Arrangement.End else Arrangement.Start,
                                ) {
                                    SlateFileTransferCard(
                                        transfer = tr,
                                        isOutgoing = isOut,
                                        senderLabel = if (isOut) "↑ You" else "↓ ${device.deviceName}",
                                        onOpen = {
                                            when {
                                                tr.isFolder || tr.itemCount > 1 -> browsingTransfer = tr
                                                tr.localRootPath.isNotBlank() && MediaHelper.isMediaFile(tr.fileName) ->
                                                    galleryRequest = GalleryOpenRequest(
                                                        listOf(
                                                            MediaGalleryItem(
                                                                tr.localRootPath,
                                                                tr.fileName,
                                                                MediaHelper.isVideoFile(tr.fileName),
                                                            ),
                                                        ),
                                                        0,
                                                    )
                                                tr.localRootPath.isNotBlank() ->
                                                    MediaHelper.openFileExternally(context, tr.localRootPath, tr.fileName)
                                                else -> Toast.makeText(
                                                    context,
                                                    "Saved in ${viewModel.downloadLocation.value}",
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            }
                                        },
                                        onRetry = { viewModel.retryTransfer(tr.transferId) },
                                        onPause = { viewModel.pauseTransfer(tr.transferId) },
                                        onResume = { viewModel.resumeTransfer(tr.transferId) },
                                        onCancel = { viewModel.cancelTransfer(tr.transferId) },
                                        onDelete = { viewModel.deleteTransfer(tr.transferId) },
                                        onLongClick = { deleteTransferTarget = tr },
                                    )
                                }
                            }
                        }
                        else -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = if (isOut) Arrangement.End else Arrangement.Start,
                            ) {
                                SlateTextBubble(
                                    body = msg.body,
                                    isOutgoing = isOut,
                                    timeLabel = MediaHelper.formatTime(msg.createdAt),
                                    status = msg.status,
                                    onLongClick = { actionMsg = msg },
                                )
                            }
                        }
                    }
                }
                }
                if (!isNearBottom && filteredMessages.isNotEmpty()) {
                    SmallFloatingActionButton(
                        onClick = {
                            coroutineScope.launch {
                                listState.animateScrollToItem(filteredMessages.lastIndex, Int.MAX_VALUE / 2)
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

            // Minimal Telegram-style composer: Paperclip | Text Input | Voice / Send
            Surface(color = cs.surfaceContainerLow) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(onClick = { showAttachmentSheet = true }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.AttachFile, contentDescription = "Attach", tint = cs.onSurfaceVariant)
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(24.dp))
                            .background(cs.surfaceContainerHigh)
                            .border(1.dp, cs.outlineVariant, RoundedCornerShape(24.dp))
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (text.isEmpty()) {
                                Text(
                                    if (isRecordingVoice) "Recording voice..." else "Message...",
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
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(if (isRecordingVoice && text.isBlank()) KoyDanger else KoyBlue)
                            .clickable {
                                when {
                                    text.isNotBlank() -> {
                                        viewModel.sendText(device, text)
                                        textFieldState.clearText()
                                    }
                                    isRecordingVoice -> viewModel.stopAndSendVoiceToDevice(device)
                                    else -> voicePermLauncher.launch(Manifest.permission.RECORD_AUDIO)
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
                            contentDescription = when {
                                text.isNotBlank() -> "Send"
                                isRecordingVoice -> "Stop & Send Voice"
                                else -> "Voice Note"
                            },
                            tint = Color.White,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
            }
        }
    }

    browsingTransfer?.let { bt ->
        TransferFolderBrowserDialog(
            transferTitle = bt.fileName,
            items = browsingItems,
            onPreviewImage = { pathOrUri, name ->
                galleryRequest = GalleryOpenRequest(listOf(MediaGalleryItem(pathOrUri, name, false)), 0)
            },
            onPreviewVideo = { pathOrUri, name ->
                galleryRequest = GalleryOpenRequest(listOf(MediaGalleryItem(pathOrUri, name, true)), 0)
            },
            onDismiss = { browsingTransfer = null },
        )
    }

    actionMsg?.let { m ->
        AlertDialog(
            onDismissRequest = { actionMsg = null },
            containerColor = cs.surfaceContainerLow,
            titleContentColor = cs.onSurface,
            title = { Text("Message", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        "Copy Text",
                        color = cs.onSurface,
                        modifier = Modifier.fillMaxWidth().clickable {
                            clipboard.setText(AnnotatedString(m.body))
                            actionMsg = null
                        }.padding(vertical = 10.dp),
                    )
                    Text(
                        "Forward...",
                        color = cs.primary,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.fillMaxWidth().clickable {
                            forwardTextTarget = m.body
                            actionMsg = null
                        }.padding(vertical = 10.dp),
                    )
                    if (m.direction == "outgoing") {
                        Text(
                            "Edit Message",
                            color = cs.onSurface,
                            modifier = Modifier.fillMaxWidth().clickable {
                                editMsgInput = m.body
                                editMsgTarget = m
                                actionMsg = null
                            }.padding(vertical = 10.dp),
                        )
                    }
                    Text(
                        "Delete for me",
                        color = KoyDanger,
                        modifier = Modifier.fillMaxWidth().clickable {
                            viewModel.deleteMessage(m.id)
                            actionMsg = null
                        }.padding(vertical = 10.dp),
                    )
                    Text(
                        "Delete for me & ${device.deviceName}",
                        color = KoyDanger,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.fillMaxWidth().clickable {
                            viewModel.deleteMessageForEveryone(device, m.id)
                            actionMsg = null
                        }.padding(vertical = 10.dp),
                    )
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { actionMsg = null }) { Text("Close") } },
        )
    }

    editMsgTarget?.let { m ->
        AlertDialog(
            onDismissRequest = { editMsgTarget = null },
            containerColor = cs.surfaceContainerLow,
            titleContentColor = cs.onSurface,
            title = { Text("Edit Message", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = editMsgInput,
                    onValueChange = { editMsgInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 4,
                )
            },
            confirmButton = {
                Button(
                    enabled = editMsgInput.isNotBlank(),
                    onClick = {
                        viewModel.editMessage(m.id, editMsgInput.trim())
                        editMsgTarget = null
                    },
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editMsgTarget = null }) { Text("Cancel") } },
        )
    }

    if (menuExpanded) {
        val headerSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { menuExpanded = false },
            sheetState = headerSheetState,
            containerColor = cs.surfaceContainerLow,
            contentColor = cs.onSurface,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 14.dp),
            ) {
                Text(
                    device.deviceName,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
                HorizontalDivider(color = cs.outlineVariant)
                ListItem(
                    modifier = Modifier.fillMaxWidth().clickable {
                        menuExpanded = false
                        searchOpen = !searchOpen
                        if (!searchOpen) searchQuery = ""
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            tint = if (searchOpen) cs.primary else cs.onSurfaceVariant,
                        )
                    },
                    headlineContent = { Text(if (searchOpen) "Close Search" else "Search Chat") },
                )
                ListItem(
                    modifier = Modifier.fillMaxWidth().clickable(enabled = online) {
                        menuExpanded = false
                        launchCall("audio")
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(
                            Icons.Default.Call,
                            contentDescription = null,
                            tint = if (online) cs.primary else cs.onSurfaceVariant,
                        )
                    },
                    headlineContent = {
                        Text("Voice Call", color = if (online) cs.onSurface else cs.onSurfaceVariant)
                    },
                )
                ListItem(
                    modifier = Modifier.fillMaxWidth().clickable(enabled = online) {
                        menuExpanded = false
                        launchCall("video")
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(
                            Icons.Default.Videocam,
                            contentDescription = null,
                            tint = if (online) KoyCallGreen else cs.onSurfaceVariant,
                        )
                    },
                    headlineContent = {
                        Text("Video Call", color = if (online) cs.onSurface else cs.onSurfaceVariant)
                    },
                )
                if (online) {
                    ListItem(
                        modifier = Modifier.fillMaxWidth().clickable {
                            menuExpanded = false
                            launchCall("screen")
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = {
                            Icon(
                                Icons.AutoMirrored.Filled.ScreenShare,
                                contentDescription = null,
                                tint = cs.primary,
                            )
                        },
                        headlineContent = { Text("Share Screen") },
                    )
                }
                ListItem(
                    modifier = Modifier.fillMaxWidth().clickable {
                        menuExpanded = false
                        showProfileDialog = true
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = { Icon(Icons.Default.Person, contentDescription = null, tint = cs.onSurfaceVariant) },
                    headlineContent = { Text("View Profile / Info") },
                )
                ListItem(
                    modifier = Modifier.fillMaxWidth().clickable {
                        menuExpanded = false
                        viewModel.setTrust(device.id, if (isTrusted) TrustStatus.UNKNOWN else TrustStatus.TRUSTED)
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = { Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = cs.primary) },
                    headlineContent = { Text(if (isTrusted) "Untrust Device" else "Trust Device") },
                )
                HorizontalDivider(color = cs.outlineVariant, modifier = Modifier.padding(vertical = 4.dp))
                ListItem(
                    modifier = Modifier.fillMaxWidth().clickable {
                        menuExpanded = false
                        viewModel.setTrust(device.id, TrustStatus.BLOCKED)
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = { Icon(Icons.Default.Block, contentDescription = null, tint = KoyDanger) },
                    headlineContent = { Text("Block Device", color = KoyDanger) },
                )
            }
        }
    }

    deleteTransferTarget?.let { tr ->
        val canForward = tr.status == "completed" || tr.direction == "outgoing"
        val actionSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { deleteTransferTarget = null },
            sheetState = actionSheetState,
            containerColor = cs.surfaceContainerLow,
            contentColor = cs.onSurface,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 14.dp),
            ) {
                Text(
                    tr.fileName,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
                HorizontalDivider(color = cs.outlineVariant)
                if (canForward) {
                    ListItem(
                        modifier = Modifier.fillMaxWidth().clickable {
                            forwardTransferTarget = tr
                            deleteTransferTarget = null
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = {
                            Icon(Icons.AutoMirrored.Filled.Forward, contentDescription = null, tint = cs.primary)
                        },
                        headlineContent = { Text("Forward...", color = cs.primary, fontWeight = FontWeight.Medium) },
                    )
                }
                ListItem(
                    modifier = Modifier.fillMaxWidth().clickable {
                        viewModel.deleteTransfer(tr.transferId)
                        deleteTransferTarget = null
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = { Icon(Icons.Default.Delete, contentDescription = null, tint = KoyDanger) },
                    headlineContent = { Text("Delete from Chat", color = KoyDanger) },
                )
            }
        }
    }

    forwardTextTarget?.let { msgText ->
        ForwardPickerDialog(
            previewTitle = "Forward Message",
            previewSubtitle = msgText,
            devices = allDevices,
            groups = allGroups,
            onDismiss = { forwardTextTarget = null },
            onConfirm = { toAll, chosenGroups, chosenDevices ->
                viewModel.forwardTextToTargets(msgText, chosenDevices, chosenGroups, toAll)
                forwardTextTarget = null
                Toast.makeText(context, "Message forwarded", Toast.LENGTH_SHORT).show()
            },
        )
    }

    forwardTransferTarget?.let { tr ->
        val kind = if (tr.isFolder) "Folder" else if (tr.itemCount > 1) "Files" else "File"
        ForwardPickerDialog(
            previewTitle = "Forward $kind: ${tr.fileName}",
            previewSubtitle = "${tr.itemCount} item(s) • ${FormatUtils.formatBytes(tr.fileSize)}",
            devices = allDevices,
            groups = allGroups,
            onDismiss = { forwardTransferTarget = null },
            onConfirm = { toAll, chosenGroups, chosenDevices ->
                viewModel.forwardTransferToTargets(tr.transferId, chosenDevices, chosenGroups, toAll)
                forwardTransferTarget = null
                Toast.makeText(context, "Forwarding ${tr.fileName}...", Toast.LENGTH_SHORT).show()
            },
        )
    }

    if (showAttachmentSheet) {
        AttachmentBottomSheet(
            onDismiss = { showAttachmentSheet = false },
            onSendUris = { uris -> viewModel.sendFilesToDevice(device, uris, isFolder = false) },
            onSendFolderUri = { uri -> viewModel.sendFilesToDevice(device, listOf(uri), isFolder = true) },
            onSendText = { body -> viewModel.sendText(device, body) },
            onPickFiles = { filePicker.launch(arrayOf("*/*")) },
            onPickFolder = { folderPicker.launch(null) },
            onPickAudio = { filePicker.launch(arrayOf("audio/*")) },
            onPickSystemGallery = { filePicker.launch(arrayOf("image/*", "video/*")) },
        )
    }

    if (showProfileDialog) {
        DeviceProfileDialog(
            device = device,
            transfers = transfers,
            avatarRevision = avatarRevision,
            onDismiss = { showProfileDialog = false },
            onCall = { mode -> launchCall(mode) },
            onTrustToggle = {
                viewModel.setTrust(device.id, if (isTrusted) TrustStatus.UNKNOWN else TrustStatus.TRUSTED)
            },
            onBlockToggle = {
                val blocked = device.trustStatus == "blocked"
                viewModel.setTrust(device.id, if (blocked) TrustStatus.UNKNOWN else TrustStatus.BLOCKED)
            },
            onRename = { newName -> viewModel.renameDevice(device.id, newName) },
            onOpenTransfer = { tr ->
                showProfileDialog = false
                when {
                    tr.isFolder || tr.itemCount > 1 -> browsingTransfer = tr
                    tr.localRootPath.isNotBlank() && MediaHelper.isMediaFile(tr.fileName) ->
                        galleryRequest = GalleryOpenRequest(
                            listOf(MediaGalleryItem(tr.localRootPath, tr.fileName, MediaHelper.isVideoFile(tr.fileName))),
                            0,
                        )
                    tr.localRootPath.isNotBlank() ->
                        MediaHelper.openFileExternally(context, tr.localRootPath, tr.fileName)
                    else -> Toast.makeText(
                        context,
                        "Saved in ${viewModel.downloadLocation.value}",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            },
        )
    }

    galleryRequest?.let { req ->
        InAppMediaGalleryDialog(
            items = req.items,
            initialIndex = req.initialIndex,
            onDismiss = { galleryRequest = null },
            onOpenExternal = { item -> MediaHelper.openFileExternally(context, item.pathOrUri, item.fileName) },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TelegramMediaAlbumBubble(
    transfer: TransferEntity,
    mediaItems: List<MediaGalleryItem>,
    isOutgoing: Boolean,
    senderLabel: String = "",
    hasExtraFiles: Boolean,
    onOpenMedia: (Int) -> Unit,
    onBrowseAll: () -> Unit,
    onRetry: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit = {},
    onLongClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val count = mediaItems.size
    val gap = 2.dp
    val bubbleShape = RoundedCornerShape(16.dp, 16.dp, if (isOutgoing) 4.dp else 16.dp, if (isOutgoing) 16.dp else 4.dp)
    Surface(
        modifier = Modifier
            .fillMaxWidth(0.82f)
            .combinedClickable(
                onClick = { onOpenMedia(0) },
                onLongClick = onLongClick,
            ),
        shape = bubbleShape,
        color = if (isOutgoing) cs.primaryContainer.copy(alpha = 0.28f) else cs.surfaceContainer,
        border = null,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                when (count) {
                    1 -> {
                        MediaMosaicTile(
                            item = mediaItems[0],
                            modifier = Modifier.fillMaxWidth(),
                            fitAspectRatio = true,
                            onClick = { onOpenMedia(0) },
                        )
                    }
                    2 -> {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            MediaMosaicTile(mediaItems[0], Modifier.weight(1f).height(165.dp), onClick = { onOpenMedia(0) })
                            MediaMosaicTile(mediaItems[1], Modifier.weight(1f).height(165.dp), onClick = { onOpenMedia(1) })
                        }
                    }
                    3 -> {
                        MediaMosaicTile(mediaItems[0], Modifier.fillMaxWidth().height(165.dp), onClick = { onOpenMedia(0) })
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            MediaMosaicTile(mediaItems[1], Modifier.weight(1f).height(120.dp), onClick = { onOpenMedia(1) })
                            MediaMosaicTile(mediaItems[2], Modifier.weight(1f).height(120.dp), onClick = { onOpenMedia(2) })
                        }
                    }
                    4 -> {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            MediaMosaicTile(mediaItems[0], Modifier.weight(1f).height(130.dp), onClick = { onOpenMedia(0) })
                            MediaMosaicTile(mediaItems[1], Modifier.weight(1f).height(130.dp), onClick = { onOpenMedia(1) })
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            MediaMosaicTile(mediaItems[2], Modifier.weight(1f).height(130.dp), onClick = { onOpenMedia(2) })
                            MediaMosaicTile(mediaItems[3], Modifier.weight(1f).height(130.dp), onClick = { onOpenMedia(3) })
                        }
                    }
                    5 -> {
                        // Exact 2 + 3 Telegram album layout
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            MediaMosaicTile(mediaItems[0], Modifier.weight(1f).height(145.dp), onClick = { onOpenMedia(0) })
                            MediaMosaicTile(mediaItems[1], Modifier.weight(1f).height(145.dp), onClick = { onOpenMedia(1) })
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            MediaMosaicTile(mediaItems[2], Modifier.weight(1f).height(115.dp), onClick = { onOpenMedia(2) })
                            MediaMosaicTile(mediaItems[3], Modifier.weight(1f).height(115.dp), onClick = { onOpenMedia(3) })
                            MediaMosaicTile(mediaItems[4], Modifier.weight(1f).height(115.dp), onClick = { onOpenMedia(4) })
                        }
                    }
                    else -> {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            MediaMosaicTile(mediaItems[0], Modifier.weight(1f).height(132.dp), onClick = { onOpenMedia(0) })
                            MediaMosaicTile(mediaItems[1], Modifier.weight(1f).height(132.dp), onClick = { onOpenMedia(1) })
                            MediaMosaicTile(mediaItems[2], Modifier.weight(1f).height(132.dp), onClick = { onOpenMedia(2) })
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            MediaMosaicTile(mediaItems[3], Modifier.weight(1f).height(110.dp), onClick = { onOpenMedia(3) })
                            MediaMosaicTile(mediaItems[4], Modifier.weight(1f).height(110.dp), onClick = { onOpenMedia(4) })
                            MediaMosaicTile(
                                item = mediaItems[5],
                                modifier = Modifier.weight(1f).height(110.dp),
                                overflowCount = (count - 6).coerceAtLeast(0),
                                onClick = { onOpenMedia(5) },
                            )
                        }
                    }
                }
            }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.48f))
                        .clickable { onLongClick() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = "More",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (count == 1) transfer.fileName else "$count media items",
                        color = cs.onSurface,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = formatTransferStatsLine(transfer),
                        color = cs.onSurfaceVariant,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (hasExtraFiles) {
                    TextButton(onClick = onBrowseAll, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                        Text("Browse all", color = cs.primary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (transfer.status !in listOf("completed", "failed", "rejected", "cancelled")) {
                LinearProgressIndicator(
                    progress = { (transfer.progress / 100.0).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(4.dp).clip(RoundedCornerShape(2.dp)),
                    color = cs.primary,
                    trackColor = cs.surfaceContainerHighest,
                )
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (transfer.status in listOf("queued", "connecting", "awaiting_approval", "transferring")) {
                        TransferControlPill("Pause", Icons.Default.Pause, cs.surfaceContainerHighest, cs.onSurface, onPause)
                    } else if (transfer.status == "paused") {
                        TransferControlPill("Resume", Icons.Default.PlayArrow, cs.primary, Color.White, onResume)
                    }
                    TransferControlPill("Stop", Icons.Default.Stop, KoyFailedBg, KoyFailedText, onCancel)
                }
            } else if (transfer.status in listOf("failed", "rejected", "cancelled")) {
                if (transfer.errorMessage.isNotBlank()) {
                    Text(
                        text = transfer.errorMessage,
                        color = KoyFailedText,
                        fontSize = 11.sp,
                        maxLines = 3,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isOutgoing) {
                        TransferControlPill("Resume / Retry", Icons.Default.PlayArrow, cs.primary, Color.White, onRetry)
                    }
                    TransferControlPill("Delete", Icons.Default.Delete, KoyFailedBg, KoyFailedText, onDelete)
                }
            }
        }
    }
}

@Composable
private fun MediaMosaicTile(
    item: MediaGalleryItem,
    modifier: Modifier,
    overflowCount: Int = 0,
    fitAspectRatio: Boolean = false,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val thumb by produceState<Bitmap?>(initialValue = null, item.pathOrUri, fitAspectRatio) {
        value = MediaHelper.loadThumbnailBitmap(
            context,
            item.pathOrUri,
            item.fileName,
            if (fitAspectRatio) 720 else 480,
        )
    }
    val durationMs by produceState(initialValue = 0L, item.pathOrUri, item.isVideo) {
        value = if (item.isVideo) MediaHelper.loadVideoDurationMs(context, item.pathOrUri) else 0L
    }
    val isGif = MediaHelper.isGifFile(item.fileName)

    val cs = MaterialTheme.colorScheme
    val tileModifier = if (fitAspectRatio) {
        val ratio = if (thumb != null && thumb!!.height > 0) {
            (thumb!!.width.toFloat() / thumb!!.height.toFloat()).coerceIn(0.48f, 1.85f)
        } else {
            1.35f
        }
        modifier
            .heightIn(min = 140.dp, max = 440.dp)
            .aspectRatio(ratio)
    } else {
        modifier
    }
    Box(
        modifier = tileModifier
            .background(cs.surfaceContainerHighest)
            .clickable { onClick() },
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb!!.asImageBitmap(),
                contentDescription = item.fileName,
                contentScale = if (fitAspectRatio) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        val pill = when {
            isGif -> "GIF"
            item.isVideo && durationMs > 0L -> MediaHelper.formatVideoDuration(durationMs)
            item.isVideo -> "VIDEO"
            else -> ""
        }
        if (pill.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(pill, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (overflowCount > 0) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.56f)),
                contentAlignment = Alignment.Center,
            ) {
                Text("+$overflowCount", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
        } else if (item.isVideo) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.58f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Play video", tint = Color.White, modifier = Modifier.size(26.dp))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SlateFileTransferCard(
    transfer: TransferEntity,
    isOutgoing: Boolean,
    senderLabel: String = "",
    onOpen: () -> Unit,
    onRetry: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit = {},
    onLongClick: () -> Unit = {},
) {
    val context = LocalContext.current
    val canOpen = (transfer.localRootPath.isNotBlank() || transfer.isFolder || transfer.itemCount > 1) &&
        (transfer.status == "completed" || isOutgoing)
    val isImage = MediaHelper.isImageFile(transfer.fileName) && !transfer.isFolder
    val isApk = MediaHelper.isApkFile(transfer.fileName) && !transfer.isFolder
    val isPdf = MediaHelper.isPdfFile(transfer.fileName) && !transfer.isFolder
    val ext = if (transfer.isFolder) "DIR" else MediaHelper.extensionOf(transfer.fileName).uppercase().ifBlank { "FILE" }

    val thumb by produceState<Bitmap?>(null, transfer.localRootPath, transfer.status) {
        value = if (canOpen && (isImage || isApk || isPdf)) {
            MediaHelper.loadThumbnailBitmap(context, transfer.localRootPath, transfer.fileName, 256)
        } else null
    }

    val cs = MaterialTheme.colorScheme
    val bubbleShape = RoundedCornerShape(16.dp, 16.dp, if (isOutgoing) 4.dp else 16.dp, if (isOutgoing) 16.dp else 4.dp)
    Surface(
        modifier = Modifier
            .fillMaxWidth(0.82f)
            .combinedClickable(
                onClick = { if (canOpen) onOpen() },
                onLongClick = onLongClick,
            ),
        shape = bubbleShape,
        color = if (isOutgoing) cs.primaryContainer.copy(alpha = 0.42f) else cs.surfaceContainer,
        border = BorderStroke(1.dp, if (isOutgoing) cs.primary.copy(alpha = 0.45f) else cs.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            if (senderLabel.isNotBlank()) {
                Text(
                    text = senderLabel,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isOutgoing) cs.primary else cs.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
            // Left thumbnail or icon box
            if (thumb != null) {
                Image(
                    bitmap = thumb!!.asImageBitmap(),
                    contentDescription = transfer.fileName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(54.dp).clip(RoundedCornerShape(12.dp)),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(cs.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        transfer.isFolder -> Icon(Icons.Default.Folder, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(28.dp))
                        isImage -> Icon(Icons.Default.Image, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(28.dp))
                        ext == "APK" -> Text("APK", color = cs.onSurface, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                        else -> Icon(Icons.Default.Description, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(26.dp))
                    }
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = transfer.fileName,
                        color = cs.onSurface,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onLongClick,
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            Icons.Default.MoreVert,
                            contentDescription = "More",
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = formatTransferStatsLine(transfer),
                    color = cs.onSurfaceVariant,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(6.dp))

                when (transfer.status) {
                    "completed" -> {
                        StatusPill("Completed", KoySuccessBg, KoySuccessText)
                    }
                    "failed", "rejected", "cancelled" -> {
                        StatusPill(
                            transfer.status.replaceFirstChar { it.uppercase() },
                            KoyFailedBg,
                            KoyFailedText,
                        )
                        if (transfer.errorMessage.isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(transfer.errorMessage, color = KoyFailedText.copy(alpha = 0.85f), fontSize = 10.sp, maxLines = 2)
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (isOutgoing) {
                                TransferControlPill("Retry", Icons.Default.PlayArrow, cs.primary, Color.White, onRetry)
                            }
                            TransferControlPill("Delete", Icons.Default.Delete, KoyFailedBg, KoyFailedText, onDelete)
                        }
                    }
                    else -> {
                        LinearProgressIndicator(
                            progress = { (transfer.progress / 100.0).toFloat().coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                            color = cs.primary,
                            trackColor = cs.surfaceContainerHighest,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (transfer.status in listOf("queued", "connecting", "awaiting_approval", "transferring")) {
                                TransferControlPill("Pause", Icons.Default.Pause, cs.surfaceContainerHighest, cs.onSurface, onPause)
                            } else if (transfer.status == "paused") {
                                TransferControlPill("Resume", Icons.Default.PlayArrow, cs.primary, Color.White, onResume)
                            }
                            TransferControlPill("Stop", Icons.Default.Stop, KoyFailedBg, KoyFailedText, onCancel)
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun TransferControlPill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    bg: Color,
    fg: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, contentDescription = label, tint = fg, modifier = Modifier.size(14.dp))
        Text(label, color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun StatusPill(label: String, bg: Color, fg: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 3.dp),
    ) {
        Text(label, color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun CallHistoryPill(body: String) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, cs.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.AutoMirrored.Filled.CallReceived, contentDescription = null, tint = KoyOnline, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(body, color = cs.onSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun VoiceNoteWaveformCard(
    transfer: TransferEntity,
    onRetry: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    var playing by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(transfer.transferId) {
        onDispose {
            try {
                player?.release()
            } catch (_: Exception) {
            }
        }
    }

    val approxSec = ((transfer.fileSize - 44L).coerceAtLeast(0L) / 32000L).toInt()
    val durLabel = "%d:%02d".format(approxSec / 60, approxSec % 60)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, cs.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .widthIn(min = 240.dp, max = 300.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    if (transfer.status == "failed") {
                        onRetry()
                        return@IconButton
                    }
                    if (playing) {
                        player?.stop()
                        player?.release()
                        player = null
                        playing = false
                    } else {
                        val uri = MediaHelper.resolveViewUri(context, transfer.localRootPath) ?: return@IconButton
                        try {
                            player = MediaPlayer.create(context, uri)?.apply {
                                setOnCompletionListener {
                                    it.release()
                                    player = null
                                    playing = false
                                }
                                start()
                            }
                            playing = player != null
                        } catch (_: Exception) {
                        }
                    }
                },
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = if (playing) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = if (playing) "Stop" else "Play",
                    tint = cs.onSurface,
                )
            }
            Spacer(Modifier.width(6.dp))
            Canvas(modifier = Modifier.weight(1f).height(26.dp)) {
                val barCount = WAVE_BARS.size
                val slot = size.width / barCount
                val barW = (slot * 0.55f).coerceAtLeast(2f)
                WAVE_BARS.forEachIndexed { idx, amp ->
                    val bh = (size.height * amp).coerceAtLeast(4f)
                    val x = idx * slot
                    val y = (size.height - bh) / 2f
                    drawRoundRect(
                        color = if (idx < barCount / 2) cs.onSurface.copy(alpha = 0.85f) else cs.onSurface.copy(alpha = 0.35f),
                        topLeft = Offset(x, y),
                        size = Size(barW, bh),
                        cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(durLabel, color = cs.onSurfaceVariant, fontSize = 12.sp)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SlateTextBubble(
    body: String,
    isOutgoing: Boolean,
    timeLabel: String,
    status: String = "delivered",
    onLongClick: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp, 14.dp, if (isOutgoing) 4.dp else 14.dp, if (isOutgoing) 14.dp else 4.dp)
    val textColor = if (isOutgoing) Color.White else cs.onSurface
    val metaColor = if (isOutgoing) Color.White.copy(alpha = 0.72f) else cs.onSurfaceVariant
    Surface(
        modifier = Modifier
            .widthIn(max = 280.dp)
            .combinedClickable(onClick = {}, onLongClick = onLongClick),
        shape = shape,
        color = if (isOutgoing) ChatBubbleOutStart else cs.surfaceContainerHigh,
        border = if (isOutgoing) null else BorderStroke(1.dp, cs.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(body, color = textColor, fontSize = 14.sp)
            Row(modifier = Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(timeLabel, color = metaColor, fontSize = 10.sp)
                if (isOutgoing) {
                    when (status) {
                        "pending" -> {
                            Icon(
                                Icons.Default.Schedule,
                                contentDescription = "Pending",
                                tint = Color.White.copy(alpha = 0.72f),
                                modifier = Modifier.size(12.dp),
                            )
                            Text("Pending", color = Color.White.copy(alpha = 0.72f), fontSize = 9.sp)
                        }
                        "seen" -> {
                            Icon(
                                Icons.Default.DoneAll,
                                contentDescription = "Seen",
                                tint = Color(0xFF7DD3FC),
                                modifier = Modifier.size(13.dp),
                            )
                            Text("Seen", color = Color(0xFF7DD3FC), fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
                        }
                        else -> {
                            Icon(
                                Icons.Default.Done,
                                contentDescription = "Delivered",
                                tint = Color.White.copy(alpha = 0.88f),
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
