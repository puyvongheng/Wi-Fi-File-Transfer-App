package com.koyshare.app.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.koyshare.app.ui.theme.ChatBubbleOutEnd
import com.koyshare.app.ui.theme.ChatBubbleOutStart
import com.koyshare.app.ui.theme.KoyBlue
import com.koyshare.app.ui.theme.KoyIndigo
import com.koyshare.app.ui.theme.KoyOnline
import com.koyshare.app.util.appStrings
import com.koyshare.core.config.AppSettings
import com.koyshare.core.config.AvatarStore
import com.koyshare.core.model.FormatUtils
import com.koyshare.core.security.PathSanitizer
import com.koyshare.database.TransferEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    fingerprint: String,
    themeMode: String,
    language: String = "en",
    deviceName: String,
    userBio: String = "",
    avatarRevision: Long,
    downloadLocation: String,
    isCustomFolder: Boolean,
    onThemeChange: (String) -> Unit,
    onLanguageChange: (String) -> Unit = {},
    onProfileSave: (String, String) -> Unit,
    onChooseAvatar: () -> Unit,
    onClearAvatar: () -> Unit,
    onChooseCover: () -> Unit = {},
    onClearCover: () -> Unit = {},
    onChooseCustomFolder: () -> Unit,
    onResetToPublicDownloads: () -> Unit,
    networkMode: String = "local",
    callQualityMode: String = "auto",
    preferUdpMedia: Boolean = true,
    reachableAddresses: List<Pair<String, String>> = emptyList(),
    remotePeers: List<AppSettings.RemotePeerEntry> = emptyList(),
    onNetworkModeChange: (String) -> Unit = {},
    onCallQualityChange: (String) -> Unit = {},
    onPreferUdpChange: (Boolean) -> Unit = {},
    onConnectRemotePeer: (String, Int, (Boolean, String) -> Unit) -> Unit = { _, _, _ -> },
    onRemoveRemotePeer: (String, Int) -> Unit = { _, _ -> },
    transfers: List<TransferEntity> = emptyList(),
) {
    val context = LocalContext.current
    val strings = appStrings()
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var nameInput by remember(deviceName) { mutableStateOf(deviceName) }
    var bioInput by remember(userBio) { mutableStateOf(userBio) }
    var showEditProfileSheet by remember { mutableStateOf(false) }
    var autoDiscovery by remember { mutableStateOf(settings.autoDiscovery) }
    var autoAcceptTrusted by remember { mutableStateOf(settings.autoAcceptTrusted) }
    var askBefore by remember { mutableStateOf(settings.askBeforeReceiving) }
    var verifySha256 by remember { mutableStateOf(settings.verifySha256) }
    var notifications by remember { mutableStateOf(settings.notificationsEnabled) }
    var keepAliveBg by remember { mutableStateOf(settings.keepAliveInBackground) }
    var remoteHostInput by remember { mutableStateOf("") }
    var remotePortInput by remember { mutableStateOf("47890") }

    val selfAvatarBmp by produceState<Bitmap?>(initialValue = null, avatarRevision) {
        value = withContext(Dispatchers.IO) {
            val f = AvatarStore.getSelfAvatarFile(context) ?: return@withContext null
            try {
                BitmapFactory.decodeFile(f.absolutePath)
            } catch (_: Exception) {
                null
            }
        }
    }
    val selfCoverBmp by produceState<Bitmap?>(initialValue = null, avatarRevision) {
        value = withContext(Dispatchers.IO) {
            val f = AvatarStore.getSelfCoverFile(context) ?: return@withContext null
            try {
                BitmapFactory.decodeFile(f.absolutePath)
            } catch (_: Exception) {
                null
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            strings.settingsTitle,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.ExtraBold,
        )

        // Modern 1-Device User Profile Card (Cover Banner + Overlapping Avatar + Nickname + Bio Highlight)
        Card(
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Cover Photo Banner
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(142.dp)
                        .clickable { onChooseCover() },
                ) {
                    if (selfCoverBmp != null) {
                        Image(
                            bitmap = selfCoverBmp!!.asImageBitmap(),
                            contentDescription = "Profile Cover",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Black.copy(alpha = 0.15f), Color.Black.copy(alpha = 0.65f)),
                                    ),
                                ),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.linearGradient(
                                        listOf(ChatBubbleOutStart, ChatBubbleOutEnd, KoyBlue.copy(alpha = 0.85f)),
                                    ),
                                ),
                        )
                    }

                    // Edit / Remove Cover pills
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (selfCoverBmp != null) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color.Black.copy(alpha = 0.55f))
                                    .clickable { onClearCover() }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            ) {
                                Text(strings.remove, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.Black.copy(alpha = 0.58f))
                                .clickable { onChooseCover() }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Default.CameraAlt, contentDescription = strings.editCover, tint = Color.White, modifier = Modifier.size(13.dp))
                            Text(strings.editCover, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                // Overlapping Avatar + Nickname + Bio Highlight
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier.offset(y = (-36).dp).padding(bottom = 0.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(82.dp)
                                .clickable { onChooseAvatar() },
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .border(3.dp, MaterialTheme.colorScheme.surface, CircleShape)
                                    .background(Brush.linearGradient(listOf(ChatBubbleOutStart, ChatBubbleOutEnd))),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selfAvatarBmp != null) {
                                    Image(
                                        bitmap = selfAvatarBmp!!.asImageBitmap(),
                                        contentDescription = "My Avatar",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else {
                                    val initials = deviceName.split(" ", "-").filter { it.isNotBlank() }.take(2)
                                        .joinToString("") { it.first().uppercase() }.ifBlank { "K" }
                                    Text(initials, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 28.sp)
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .align(Alignment.BottomEnd)
                                    .clip(CircleShape)
                                    .background(KoyBlue),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Default.CameraAlt, contentDescription = "Edit Avatar", tint = Color(0xFF061320), modifier = Modifier.size(15.dp))
                            }
                        }
                        Column(
                            modifier = Modifier.weight(1f).padding(top = 28.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(deviceName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                            Text(
                                strings.autoBackedUp,
                                style = MaterialTheme.typography.labelSmall,
                                color = KoyOnline,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        if (selfAvatarBmp != null) {
                            OutlinedButton(
                                onClick = onClearAvatar,
                                modifier = Modifier.padding(top = 24.dp),
                                shape = RoundedCornerShape(12.dp),
                            ) { Text(strings.clearLabel, fontSize = 11.sp) }
                        }
                        IconButton(
                            onClick = {
                                nameInput = deviceName
                                bioInput = userBio
                                showEditProfileSheet = true
                            },
                            modifier = Modifier
                                .padding(top = 24.dp)
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(KoyBlue.copy(alpha = 0.14f)),
                        ) {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = if (strings.langCode == "km") "កែប្រែប្រវត្តិរូប" else "Edit Profile",
                                tint = KoyBlue,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }

                    // Highlighted Bio Banner (read-only; edit via Edit icon Bottom Sheet)
                    if (userBio.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .offset(y = (-20).dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(KoyBlue.copy(alpha = 0.14f), KoyIndigo.copy(alpha = 0.14f)),
                                    ),
                                )
                                .border(1.dp, KoyBlue.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = "✨ $userBio",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }

        // Appearance Section (Material 3 Segmented Button style matching reference)
        ModernSettingsSection(
            title = strings.secAppearance,
            icon = Icons.Default.Palette,
            tint = KoyBlue,
        ) {
            Text(
                strings.themeModeLabel,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleMedium,
            )
            val themeOptions = listOf(
                "system" to strings.themeSystem,
                "dark" to strings.themeDark,
                "light" to strings.themeLight,
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                themeOptions.forEachIndexed { index, (key, label) ->
                    SegmentedButton(
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index,
                            count = themeOptions.size,
                        ),
                        onClick = { onThemeChange(key) },
                        selected = themeMode == key,
                        label = { Text(label, maxLines = 1) },
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

            Text(
                strings.languageLabel,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleMedium,
            )
            val langOptions = listOf(
                "en" to "English",
                "km" to "ភាសាខ្មែរ",
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                langOptions.forEachIndexed { index, (key, label) ->
                    SegmentedButton(
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index,
                            count = langOptions.size,
                        ),
                        onClick = { onLanguageChange(key) },
                        selected = language == key,
                        label = { Text(label, maxLines = 1) },
                    )
                }
            }
        }

        // Transfer & Speed Section
        ModernSettingsSection(title = strings.secTransferSpeed, icon = Icons.Default.Speed, tint = KoyBlue) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingIconBadge(Icons.Default.Folder, KoyBlue)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(strings.downloadFolder, fontWeight = FontWeight.SemiBold)
                        Text(downloadLocation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onChooseCustomFolder, shape = RoundedCornerShape(12.dp)) { Text(strings.changeFolder) }
                    if (isCustomFolder) {
                        OutlinedButton(onClick = onResetToPublicDownloads, shape = RoundedCornerShape(12.dp)) { Text(strings.reset) }
                    }
                }
                if (!isCustomFolder) {
                    Spacer(Modifier.height(4.dp))
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onChooseCustomFolder() },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, KoyBlue.copy(alpha = 0.45f)),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                Icons.Default.FolderOpen,
                                contentDescription = null,
                                tint = KoyBlue,
                                modifier = Modifier.size(22.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(strings.restoreOldFiles, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                Text(
                                    strings.restoreOldFilesHint,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

            ModernSettingToggle(
                icon = Icons.Default.Speed,
                tint = KoyOnline,
                title = strings.verifySha256Title,
                subtitle = strings.verifySha256Sub,
                checked = verifySha256,
            ) { verifySha256 = it; settings.verifySha256 = it }

            ModernSettingToggle(
                icon = Icons.Default.Security,
                tint = KoyIndigo,
                title = strings.autoAcceptTitle,
                subtitle = strings.autoAcceptSub,
                checked = autoAcceptTrusted,
            ) { autoAcceptTrusted = it; settings.autoAcceptTrusted = it }

            ModernSettingToggle(
                icon = Icons.Default.Security,
                tint = Color(0xFFF59E0B),
                title = strings.askBeforeTitle,
                subtitle = strings.askBeforeSub,
                checked = askBefore,
            ) { askBefore = it; settings.askBeforeReceiving = it }
        }

        // Discovery & Background Section
        ModernSettingsSection(title = strings.secDiscoveryBg, icon = Icons.Default.Wifi, tint = KoyOnline) {
            ModernSettingToggle(
                icon = Icons.Default.Wifi,
                tint = KoyOnline,
                title = strings.autoDiscoveryTitle,
                subtitle = strings.autoDiscoverySub,
                checked = autoDiscovery,
            ) { autoDiscovery = it; settings.autoDiscovery = it }

            ModernSettingToggle(
                icon = Icons.Default.Notifications,
                tint = KoyBlue,
                title = strings.notificationsTitle,
                subtitle = strings.notificationsSub,
                checked = notifications,
            ) { notifications = it; settings.notificationsEnabled = it }

            ModernSettingToggle(
                icon = Icons.Default.BatteryChargingFull,
                tint = KoyIndigo,
                title = strings.keepBgTitle,
                subtitle = strings.keepBgSub,
                checked = keepAliveBg,
            ) {
                keepAliveBg = it
                settings.keepAliveInBackground = it
                if (it) {
                    com.koyshare.app.KoyBackgroundService.start(context)
                } else {
                    com.koyshare.app.KoyBackgroundService.stop(context)
                }
            }

            OutlinedButton(
                onClick = {
                    try {
                        val i = android.content.Intent(
                            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            android.net.Uri.parse("package:${context.packageName}"),
                        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(i)
                    } catch (_: Exception) {
                        try {
                            context.startActivity(
                                android.content.Intent(
                                    android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
                                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        } catch (_: Exception) {
                            Toast.makeText(context, strings.batteryToast, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(strings.allowBatteryBtn) }
        }

        // Online / WAN & Video Calls Section
        ModernSettingsSection(title = strings.secNetworkCalls, icon = Icons.Default.Public, tint = KoyIndigo) {
            Text(strings.networkMode, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
            val netOptions = listOf(
                "local" to strings.networkLocal,
                "online" to strings.networkOnline,
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                netOptions.forEachIndexed { index, (key, label) ->
                    SegmentedButton(
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index,
                            count = netOptions.size,
                        ),
                        onClick = { onNetworkModeChange(key) },
                        selected = networkMode == key,
                        label = { Text(label, maxLines = 1, fontSize = 12.sp) },
                    )
                }
            }

            Text(strings.videoCallQuality, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
            val qualityOptions = listOf(
                "auto" to strings.qualityAuto,
                "720p30" to "720p",
                "480p20" to "480p",
                "360p12" to "360p",
                "audio_only" to if (strings.langCode == "km") "សំឡេង" else "Audio",
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                qualityOptions.forEachIndexed { index, (key, label) ->
                    SegmentedButton(
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index,
                            count = qualityOptions.size,
                        ),
                        onClick = { onCallQualityChange(key) },
                        selected = callQualityMode == key,
                        label = { Text(label, maxLines = 1, fontSize = 11.sp) },
                    )
                }
            }

            ModernSettingToggle(
                icon = Icons.Default.Public,
                tint = KoyBlue,
                title = strings.udpMediaTitle,
                subtitle = strings.udpMediaSub,
                checked = preferUdpMedia,
            ) { onPreferUdpChange(it) }

            if (reachableAddresses.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                Text(strings.myIpAddresses, fontWeight = FontWeight.SemiBold)
                reachableAddresses.take(4).forEach { (label, ep) ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(ep, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        }
                        IconButton(onClick = {
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(ep))
                            Toast.makeText(context, "${strings.copiedPrefix} $ep", Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = strings.copy, tint = KoyBlue)
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
            Text(strings.addContactByIp, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = remoteHostInput,
                    onValueChange = { remoteHostInput = it },
                    label = { Text(strings.ipHostLabel) },
                    placeholder = { Text("192.168.1.50") },
                    shape = RoundedCornerShape(14.dp),
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = remotePortInput,
                    onValueChange = { remotePortInput = it.filter { ch -> ch.isDigit() } },
                    label = { Text(strings.portLabel) },
                    shape = RoundedCornerShape(14.dp),
                    singleLine = true,
                    modifier = Modifier.size(width = 88.dp, height = 64.dp),
                )
            }
            Button(
                enabled = remoteHostInput.isNotBlank(),
                shape = RoundedCornerShape(12.dp),
                onClick = {
                    val raw = remoteHostInput.trim()
                    val port = if (raw.contains(":") && raw.count { it == ':' } == 1) {
                        raw.substringAfterLast(":").toIntOrNull() ?: 47890
                    } else {
                        remotePortInput.toIntOrNull() ?: 47890
                    }
                    val host = if (raw.contains(":") && raw.count { it == ':' } == 1) {
                        raw.substringBeforeLast(":").trim()
                    } else raw
                    onConnectRemotePeer(host, port.coerceIn(1, 65535)) { _, msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(strings.connectAndAddContact) }

            if (remotePeers.isNotEmpty()) {
                Text(strings.savedIpContacts, fontWeight = FontWeight.SemiBold)
                remotePeers.forEach { entry ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.name, fontWeight = FontWeight.Medium)
                            Text("${entry.host}:${entry.port}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedButton(onClick = { onRemoveRemotePeer(entry.host, entry.port) }, shape = RoundedCornerShape(10.dp)) {
                            Text(strings.remove)
                        }
                    }
                }
            }
        }

        // Transfer Statistics Section
        val completedTransfers = remember(transfers) { transfers.filter { it.status == "completed" } }
        val sentBytes = remember(completedTransfers) {
            completedTransfers.filter { it.direction == "outgoing" }.sumOf { it.fileSize }
        }
        val recvBytes = remember(completedTransfers) {
            completedTransfers.filter { it.direction == "incoming" }.sumOf { it.fileSize }
        }
        val avgSpeed = remember(completedTransfers) {
            val valid = completedTransfers.map { it.speed }.filter { it > 0.0 }
            if (valid.isNotEmpty()) valid.average() else 0.0
        }
        val peakSpeed = remember(completedTransfers) {
            completedTransfers.maxOfOrNull { it.speed } ?: 0.0
        }
        ModernSettingsSection(title = strings.secTransferStats, icon = Icons.Default.BarChart, tint = KoyOnline) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatMiniTile(strings.statCompleted, "${completedTransfers.size}", Modifier.weight(1f))
                StatMiniTile(strings.statTotalSent, FormatUtils.formatBytes(sentBytes), Modifier.weight(1f))
                StatMiniTile(strings.statReceived, FormatUtils.formatBytes(recvBytes), Modifier.weight(1f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatMiniTile(strings.statAvgSpeed, FormatUtils.formatSpeed(avgSpeed), Modifier.weight(1f))
                StatMiniTile(strings.statPeakSpeed, FormatUtils.formatSpeed(peakSpeed), Modifier.weight(1f))
            }
        }

        // About Section
        ModernSettingsSection(title = strings.secAbout, icon = Icons.Default.Info, tint = Color(0xFF94A3B8)) {
            Text("KOY SHARE v1.0.0", fontWeight = FontWeight.Bold)
            Text(strings.aboutProtocol, style = MaterialTheme.typography.bodySmall)
            Text("${strings.aboutKeyId}: ${PathSanitizer.formatFingerprintShort(fingerprint)}", style = MaterialTheme.typography.bodySmall)
            Text(
                strings.aboutTagline,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))
    }

    if (showEditProfileSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showEditProfileSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = if (strings.langCode == "km") "កែប្រែប្រវត្តិរូប" else "Edit Profile",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                )
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text(strings.nicknameLabel) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = bioInput,
                    onValueChange = { if (it.length <= 160) bioInput = it },
                    label = { Text(strings.bioLabel) },
                    placeholder = { Text(strings.bioPlaceholder) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 3,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = { showEditProfileSheet = false },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f),
                    ) { Text(strings.cancel) }
                    Button(
                        enabled = nameInput.isNotBlank(),
                        onClick = {
                            onProfileSave(nameInput.trim(), bioInput.trim())
                            showEditProfileSheet = false
                            Toast.makeText(context, strings.profileSavedToast, Toast.LENGTH_SHORT).show()
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f),
                    ) { Text(strings.save) }
                }
            }
        }
    }
}

@Composable
private fun StatMiniTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun ModernSettingsSection(
    title: String,
    icon: ImageVector,
    tint: Color,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(start = 4.dp),
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
            Text(
                title.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = tint,
                letterSpacing = 0.8.sp,
            )
        }
        Card(
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun SettingIconBadge(icon: ImageVector, tint: Color) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(tint.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun ModernSettingToggle(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingIconBadge(icon, tint)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(4.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
