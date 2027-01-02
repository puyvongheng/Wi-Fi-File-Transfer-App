package com.koyshare.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.koyshare.app.ui.theme.KoyOnline
import com.koyshare.database.DeviceEntity
import com.koyshare.database.DeviceGroupEntity
import com.koyshare.database.KoyShareRepository

/**
 * Material Design 3 bottom sheet recipient picker for forwarding a text message or file/folder.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ForwardPickerDialog(
    previewTitle: String,
    previewSubtitle: String,
    devices: List<DeviceEntity>,
    groups: List<DeviceGroupEntity>,
    onDismiss: () -> Unit,
    onConfirm: (toAllOnline: Boolean, selectedGroups: List<DeviceGroupEntity>, selectedDevices: List<DeviceEntity>) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    var sendToAll by remember { mutableStateOf(false) }
    var selectedGroupIds by remember { mutableStateOf(setOf<String>()) }
    var selectedDeviceIds by remember { mutableStateOf(setOf<String>()) }

    val q = query.trim().lowercase()
    val onlineCount = remember(devices) { devices.count { it.connectionStatus == "online" } }
    val filteredGroups = remember(groups, q) {
        if (q.isEmpty()) groups else groups.filter { it.name.lowercase().contains(q) }
    }
    val filteredDevices = remember(devices, q) {
        devices
            .filter { q.isEmpty() || it.deviceName.lowercase().contains(q) || it.operatingSystem.lowercase().contains(q) }
            .sortedWith(compareBy<DeviceEntity> { if (it.connectionStatus == "online") 0 else 1 }.thenBy { it.deviceName.lowercase() })
    }

    val totalSelected = (if (sendToAll) 1 else 0) + selectedGroupIds.size + selectedDeviceIds.size

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Forward to...", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    previewTitle,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (previewSubtitle.isNotBlank()) {
                    Text(
                        previewSubtitle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search devices or groups...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth(),
            )

            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (onlineCount > 0 && (q.isEmpty() || "all".contains(q) || "online".contains(q))) {
                    item(key = "all_online") {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = if (sendToAll) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(
                                1.dp,
                                if (sendToAll) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            ),
                            modifier = Modifier.fillMaxWidth().clickable { sendToAll = !sendToAll },
                        ) {
                            ListItem(
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                leadingContent = {
                                    Box(
                                        modifier = Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Default.Devices, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    }
                                },
                                headlineContent = { Text("All Online Devices", fontWeight = FontWeight.SemiBold) },
                                supportingContent = { Text("$onlineCount online now", color = KoyOnline) },
                                trailingContent = { Checkbox(checked = sendToAll, onCheckedChange = { sendToAll = it }) },
                            )
                        }
                    }
                }

                if (filteredGroups.isNotEmpty()) {
                    items(filteredGroups, key = { "grp:${it.id}" }) { grp ->
                        val checked = grp.id in selectedGroupIds
                        val memberCount = KoyShareRepository.parseMemberIds(grp.memberIdsJson).size
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(
                                1.dp,
                                if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            ),
                            modifier = Modifier.fillMaxWidth().clickable {
                                selectedGroupIds = if (checked) selectedGroupIds - grp.id else selectedGroupIds + grp.id
                            },
                        ) {
                            ListItem(
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                leadingContent = {
                                    Box(
                                        modifier = Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Default.Groups, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                                    }
                                },
                                headlineContent = { Text(grp.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = { Text("Group • $memberCount members") },
                                trailingContent = {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = { isChecked ->
                                            selectedGroupIds = if (isChecked) selectedGroupIds + grp.id else selectedGroupIds - grp.id
                                        },
                                    )
                                },
                            )
                        }
                    }
                }

                items(filteredDevices, key = { "dev:${it.id}" }) { dev ->
                    val checked = dev.id in selectedDeviceIds
                    val isOnline = dev.connectionStatus == "online"
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(
                            1.dp,
                            if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        ),
                        modifier = Modifier.fillMaxWidth().clickable {
                            selectedDeviceIds = if (checked) selectedDeviceIds - dev.id else selectedDeviceIds + dev.id
                        },
                    ) {
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            leadingContent = {
                                Box(
                                    modifier = Modifier.size(40.dp).clip(CircleShape).background(
                                        if (isOnline) KoyOnline.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Default.PhoneAndroid,
                                        contentDescription = null,
                                        tint = if (isOnline) KoyOnline else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            headlineContent = { Text(dev.deviceName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                Text(
                                    "${if (isOnline) "Online" else "Offline"} • ${dev.operatingSystem}",
                                    color = if (isOnline) KoyOnline else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            trailingContent = {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        selectedDeviceIds = if (isChecked) selectedDeviceIds + dev.id else selectedDeviceIds - dev.id
                                    },
                                )
                            },
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(0.45f).height(48.dp),
                ) { Text("Cancel") }
                Button(
                    enabled = totalSelected > 0,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f).height(48.dp),
                    onClick = {
                        val chosenGroups = groups.filter { it.id in selectedGroupIds }
                        val chosenDevices = devices.filter { it.id in selectedDeviceIds }
                        onConfirm(sendToAll, chosenGroups, chosenDevices)
                    },
                ) {
                    Text(if (totalSelected > 1) "Forward ($totalSelected)" else "Forward")
                }
            }
        }
    }
}
