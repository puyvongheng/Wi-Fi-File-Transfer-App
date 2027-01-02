package com.koyshare.app.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.koyshare.app.ui.theme.ChatBubbleOutEnd
import com.koyshare.app.ui.theme.ChatBubbleOutStart
import com.koyshare.app.ui.theme.KoyBlue
import com.koyshare.app.ui.theme.KoyCallGreen
import com.koyshare.app.ui.theme.KoyDanger
import com.koyshare.app.ui.theme.KoyOnline
import com.koyshare.app.util.MediaHelper
import com.koyshare.app.util.appStrings
import com.koyshare.core.config.AvatarStore
import com.koyshare.core.model.FormatUtils
import com.koyshare.core.security.PathSanitizer
import com.koyshare.database.DeviceEntity
import com.koyshare.database.TransferEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceProfileDialog(
    device: DeviceEntity,
    transfers: List<TransferEntity>,
    avatarRevision: Long,
    onDismiss: () -> Unit,
    onPing: (((Boolean, String) -> Unit) -> Unit)? = null,
    onCall: (mode: String) -> Unit,
    onTrustToggle: () -> Unit,
    onBlockToggle: () -> Unit,
    onRename: ((String) -> Unit)? = null,
    onOpenTransfer: (TransferEntity) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val online = device.connectionStatus == "online"
    val isTrusted = device.trustStatus == "trusted"
    val isBlocked = device.trustStatus == "blocked"

    var showAvatarZoom by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameInput by remember(device.deviceName) { mutableStateOf(device.deviceName) }
    var pingStatus by remember(device.id) { mutableStateOf("") }

    val avatarBmp by produceState<Bitmap?>(initialValue = null, device.id, avatarRevision) {
        value = withContext(Dispatchers.IO) {
            val f = AvatarStore.getPeerAvatarFile(context, device.id) ?: return@withContext null
            try {
                BitmapFactory.decodeFile(f.absolutePath)
            } catch (_: Exception) {
                null
            }
        }
    }
    val coverBmp by produceState<Bitmap?>(initialValue = null, device.id, avatarRevision) {
        value = withContext(Dispatchers.IO) {
            val f = AvatarStore.getPeerCoverFile(context, device.id) ?: return@withContext null
            try {
                BitmapFactory.decodeFile(f.absolutePath)
            } catch (_: Exception) {
                null
            }
        }
    }
    val peerBio by produceState(initialValue = "", device.id, avatarRevision) {
        value = withContext(Dispatchers.IO) {
            AvatarStore.getPeerBio(context, device.id)
        }
    }

    val lastSeenLabel = remember(device.lastSeen, online) {
        when {
            online -> "Online now"
            device.lastSeen > 0L -> "Last seen ${SimpleDateFormat("MMM d, yyyy • h:mm a", Locale.US).format(Date(device.lastSeen))}"
            else -> "Offline"
        }
    }

    val endpoint = if (device.networkAddress.isNotBlank()) "${device.networkAddress}:${device.port}" else "Unavailable"
    val keyId = if (device.publicIdentity.isNotBlank()) {
        PathSanitizer.formatFingerprintShort(device.publicIdentity)
    } else {
        "Pending TLS handshake"
    }

    val sharedFiles = remember(transfers, device.id) {
        transfers
            .filter { it.sourceDevice == device.id || it.destinationDevice == device.id }
            .sortedByDescending { it.createdAt }
            .take(100)
    }
    var selectedSharedTab by remember(device.id) { mutableStateOf("all") }
    val strings = appStrings()

    fun categoryOf(tr: TransferEntity): String = when {
        tr.isFolder -> "folders"
        MediaHelper.isImageFile(tr.fileName) -> "photos"
        MediaHelper.isVideoFile(tr.fileName) -> "videos"
        MediaHelper.isApkFile(tr.fileName) -> "apks"
        MediaHelper.extensionOf(tr.fileName).lowercase() in setOf("mp3", "m4a", "wav", "ogg", "flac", "aac", "opus") -> "audio"
        else -> "docs"
    }

    val filteredSharedFiles = remember(sharedFiles, selectedSharedTab) {
        if (selectedSharedTab == "all") sharedFiles
        else sharedFiles.filter { categoryOf(it) == selectedSharedTab }
    }

    val cs = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    BackHandler(onBack = onDismiss)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surfaceContainerLow,
        contentColor = cs.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .navigationBarsPadding()
                .padding(bottom = 12.dp),
        ) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 6.dp, top = 0.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = strings.deviceProfile,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = cs.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = strings.close, tint = cs.onSurfaceVariant)
                    }
                }

                // Scrollable body
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Cover Photo Banner + Overlapping Hero Avatar
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .clip(RoundedCornerShape(16.dp)),
                    ) {
                        if (coverBmp != null) {
                            Image(
                                bitmap = coverBmp!!.asImageBitmap(),
                                contentDescription = "Cover",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                                        ),
                                    ),
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.linearGradient(
                                            listOf(ChatBubbleOutStart.copy(alpha = 0.75f), ChatBubbleOutEnd.copy(alpha = 0.75f), KoyBlue.copy(alpha = 0.55f)),
                                        ),
                                    ),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 8.dp)
                                .size(92.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (avatarBmp != null) {
                                Image(
                                    bitmap = avatarBmp!!.asImageBitmap(),
                                    contentDescription = device.deviceName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(86.dp)
                                        .clip(CircleShape)
                                        .border(3.dp, if (online) KoyOnline else cs.surfaceContainerLow, CircleShape)
                                        .clickable { showAvatarZoom = true },
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(86.dp)
                                        .clip(CircleShape)
                                        .background(Brush.linearGradient(listOf(ChatBubbleOutStart, ChatBubbleOutEnd)))
                                        .border(3.dp, if (online) KoyOnline else cs.surfaceContainerLow, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (device.deviceType in listOf("phone", "tablet")) {
                                            Icons.Default.PhoneAndroid
                                        } else {
                                            Icons.Default.Computer
                                        },
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(38.dp),
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(4.dp)
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(cs.surfaceContainerLow)
                                    .padding(2.dp)
                                    .clip(CircleShape)
                                    .background(if (online) KoyOnline else cs.onSurfaceVariant),
                            )
                        }
                    }

                    // Name + edit button
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = device.deviceName,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = cs.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (onRename != null) {
                            IconButton(
                                onClick = {
                                    renameInput = device.deviceName
                                    showRenameDialog = true
                                },
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(
                                    Icons.Default.Edit,
                                    contentDescription = "Rename device",
                                    tint = cs.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }

                    // Highlighted Bio Card (when peer has set a Bio)
                    if (peerBio.isNotBlank()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = cs.primary.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.35f)),
                        ) {
                            Text(
                                text = "✨ $peerBio",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = cs.onSurface,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            )
                        }
                    }

                    // Status + Trust pill
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = lastSeenLabel,
                            fontSize = 12.sp,
                            color = if (online) KoyOnline else cs.onSurfaceVariant,
                        )
                        val (pillLabel, pillColor) = when {
                            isTrusted -> "Trusted" to KoyOnline
                            isBlocked -> "Blocked" to KoyDanger
                            else -> "Unverified" to cs.onSurfaceVariant
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = pillColor.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, pillColor.copy(alpha = 0.4f)),
                        ) {
                            Text(
                                text = pillLabel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = pillColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }

                    // Quick actions row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ProfileActionTile(
                            label = "Call",
                            icon = Icons.Default.Call,
                            accent = if (online) cs.primary else cs.onSurfaceVariant,
                            enabled = online,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                onDismiss()
                                onCall("audio")
                            },
                        )
                        ProfileActionTile(
                            label = "Video",
                            icon = Icons.Default.Videocam,
                            accent = if (online) KoyCallGreen else cs.onSurfaceVariant,
                            enabled = online,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                onDismiss()
                                onCall("video")
                            },
                        )
                        ProfileActionTile(
                            label = "Screen",
                            icon = Icons.AutoMirrored.Filled.ScreenShare,
                            accent = if (online) cs.primary else cs.onSurfaceVariant,
                            enabled = online,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                onDismiss()
                                onCall("screen")
                            },
                        )
                        ProfileActionTile(
                            label = if (isTrusted) "Untrust" else "Trust",
                            icon = Icons.Default.VerifiedUser,
                            accent = if (isTrusted) KoyOnline else cs.onSurface,
                            enabled = true,
                            modifier = Modifier.weight(1f),
                            onClick = onTrustToggle,
                        )
                        if (onPing != null) {
                            ProfileActionTile(
                                label = "Ping",
                                icon = Icons.Default.NetworkPing,
                                accent = KoyOnline,
                                enabled = true,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    pingStatus = "Pinging..."
                                    onPing { _, msg -> pingStatus = msg }
                                },
                            )
                        }
                    }
                    if (pingStatus.isNotBlank()) {
                        Text(
                            text = pingStatus,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (pingStatus.startsWith("Ping failed")) KoyDanger else KoyOnline,
                        )
                    }

                    // Details card
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = cs.surfaceContainer,
                        border = BorderStroke(1.dp, cs.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "DEVICE DETAILS",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = cs.onSurfaceVariant,
                            )
                            ProfileInfoRow(
                                label = "Operating System",
                                value = "${device.operatingSystem.replaceFirstChar { it.uppercase() }} ${device.osVersion}".trim()
                                    .ifBlank { "Unknown" },
                            )
                            ProfileInfoRow(
                                label = "Device Type",
                                value = device.deviceType.replaceFirstChar { it.uppercase() }.ifBlank { "Unknown" },
                            )
                            ProfileInfoRow(
                                label = "Network Endpoint",
                                value = endpoint,
                                copyable = device.networkAddress.isNotBlank(),
                                onCopy = {
                                    clipboard.setText(AnnotatedString(endpoint))
                                    Toast.makeText(context, "Copied endpoint", Toast.LENGTH_SHORT).show()
                                },
                            )
                            ProfileInfoRow(
                                label = "Security Key ID",
                                value = keyId,
                                copyable = device.publicIdentity.isNotBlank(),
                                onCopy = {
                                    clipboard.setText(AnnotatedString(device.publicIdentity))
                                    Toast.makeText(context, "Copied key fingerprint", Toast.LENGTH_SHORT).show()
                                },
                            )
                            ProfileInfoRow(
                                label = "Device ID",
                                value = device.id,
                                copyable = true,
                                onCopy = {
                                    clipboard.setText(AnnotatedString(device.id))
                                    Toast.makeText(context, "Copied device ID", Toast.LENGTH_SHORT).show()
                                },
                            )
                            if (device.lastSeen > 0L) {
                                ProfileInfoRow(
                                    label = "Last Seen",
                                    value = SimpleDateFormat("MMM d, yyyy • h:mm a", Locale.US).format(Date(device.lastSeen)),
                                )
                            }
                        }
                    }

                    // Storage card
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = cs.surfaceContainer,
                        border = BorderStroke(1.dp, cs.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "STORAGE",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = cs.onSurfaceVariant,
                            )
                            if (device.storageTotalBytes > 0L) {
                                val used = (device.storageTotalBytes - device.storageFreeBytes).coerceAtLeast(0L)
                                val ratio = (used.toFloat() / device.storageTotalBytes.toFloat()).coerceIn(0f, 1f)
                                LinearProgressIndicator(
                                    progress = { ratio },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp)),
                                    color = cs.primary,
                                    trackColor = cs.surfaceContainerHighest,
                                )
                                Text(
                                    text = "${FormatUtils.formatBytes(device.storageFreeBytes)} free of ${FormatUtils.formatBytes(device.storageTotalBytes)}",
                                    fontSize = 12.sp,
                                    color = cs.onSurfaceVariant,
                                )
                            } else {
                                Text(
                                    text = "Storage information unavailable",
                                    fontSize = 12.sp,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    // Shared files card with swipeable HorizontalPager category tabs
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = cs.surfaceContainer,
                        border = BorderStroke(1.dp, cs.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val tabs = remember(strings.langCode) {
                                listOf(
                                    "all" to strings.filterAll,
                                    "photos" to strings.filterPhotos,
                                    "videos" to strings.filterVideos,
                                    "apks" to strings.filterApks,
                                    "audio" to strings.filterAudio,
                                    "folders" to strings.filterFolders,
                                    "docs" to strings.filterDocs,
                                )
                            }
                            val pagerState = rememberPagerState(initialPage = 0, pageCount = { tabs.size })
                            val pagerScope = rememberCoroutineScope()
                            val chipScroll = rememberScrollState()
                            LaunchedEffect(pagerState.currentPage) {
                                selectedSharedTab = tabs[pagerState.currentPage].first
                                val approxTarget = (pagerState.currentPage * 140 - 100).coerceAtLeast(0)
                                chipScroll.animateScrollTo(approxTarget)
                            }
                            Text(
                                text = "SHARED FILES (${filteredSharedFiles.size})",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = cs.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(chipScroll),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                tabs.forEachIndexed { idx, (key, label) ->
                                    val count = if (key == "all") sharedFiles.size else sharedFiles.count { categoryOf(it) == key }
                                    FilterChip(
                                        selected = pagerState.currentPage == idx,
                                        onClick = {
                                            selectedSharedTab = key
                                            pagerScope.launch { pagerState.animateScrollToPage(idx) }
                                        },
                                        label = {
                                            Text(
                                                if (count > 0) "$label ($count)" else label,
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                            )
                                        },
                                    )
                                }
                            }
                            HorizontalPager(
                                state = pagerState,
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                            ) { page ->
                                val pageKey = tabs[page].first
                                val pageItems = remember(sharedFiles, pageKey) {
                                    if (pageKey == "all") sharedFiles
                                    else sharedFiles.filter { categoryOf(it) == pageKey }
                                }
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    if (pageItems.isEmpty()) {
                                        Text(
                                            text = if (sharedFiles.isEmpty()) {
                                                "No files shared with this device yet."
                                            } else {
                                                "No items in this category."
                                            },
                                            fontSize = 12.sp,
                                            color = cs.onSurfaceVariant,
                                            modifier = Modifier.padding(vertical = 10.dp),
                                        )
                                    } else {
                                        pageItems.forEach { tr ->
                                            val canOpen = (tr.localRootPath.isNotBlank() || tr.isFolder || tr.itemCount > 1) &&
                                                (tr.status == "completed" || tr.direction == "outgoing")
                                            val cat = categoryOf(tr)
                                            val rowIcon = when (cat) {
                                                "folders" -> Icons.Default.Folder
                                                "photos" -> Icons.Default.Image
                                                "videos" -> Icons.Default.Videocam
                                                "apks" -> Icons.Default.Android
                                                "audio" -> Icons.Default.MusicNote
                                                else -> Icons.AutoMirrored.Filled.InsertDriveFile
                                            }
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .clickable(enabled = canOpen) { onOpenTransfer(tr) }
                                                    .padding(vertical = 6.dp, horizontal = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Icon(
                                                    imageVector = rowIcon,
                                                    contentDescription = null,
                                                    tint = if (canOpen) cs.primary else cs.onSurfaceVariant,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                                Spacer(Modifier.width(8.dp))
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = "${if (tr.direction == "outgoing") "↑" else "↓"} ${tr.fileName}",
                                                        fontSize = 13.sp,
                                                        color = cs.onSurface,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Text(
                                                        text = "${FormatUtils.formatBytes(tr.fileSize)} • ${tr.status.replaceFirstChar { it.uppercase() }}",
                                                        fontSize = 11.sp,
                                                        color = cs.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Footer buttons
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onBlockToggle,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isBlocked) cs.surfaceContainer else KoyDanger.copy(alpha = 0.2f),
                            contentColor = if (isBlocked) cs.onSurface else KoyDanger,
                        ),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (isBlocked) "Unblock Device" else "Block Device")
                    }
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(0.6f),
                    ) {
                        Text(strings.close, color = cs.onSurface)
                    }
                }
        }
    }

    if (showAvatarZoom && avatarBmp != null) {
        Dialog(
            onDismissRequest = { showAvatarZoom = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.92f))
                    .clickable { showAvatarZoom = false },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = avatarBmp!!.asImageBitmap(),
                    contentDescription = device.deviceName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth(0.9f)
                        .clip(RoundedCornerShape(16.dp)),
                )
            }
        }
    }

    if (showRenameDialog && onRename != null) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = cs.surfaceContainerLow,
            titleContentColor = cs.onSurface,
            title = { Text("Edit Device Name", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = renameInput.isNotBlank(),
                    onClick = {
                        onRename(renameInput.trim())
                        showRenameDialog = false
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun ProfileActionTile(
    label: String,
    icon: ImageVector,
    accent: Color,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, cs.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(icon, contentDescription = label, tint = accent, modifier = Modifier.size(20.dp))
            Text(label, fontSize = 11.sp, color = if (enabled) cs.onSurface else cs.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
private fun ProfileInfoRow(
    label: String,
    value: String,
    copyable: Boolean = false,
    onCopy: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = copyable, onClick = onCopy)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, fontSize = 11.sp, color = cs.onSurfaceVariant)
            Text(
                value,
                fontSize = 13.sp,
                color = cs.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (copyable) {
            Icon(
                Icons.Default.ContentCopy,
                contentDescription = "Copy $label",
                tint = cs.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
