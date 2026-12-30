package com.koyshare.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.koyshare.app.ui.theme.ChatCardBorderDark
import com.koyshare.app.ui.theme.ChatCardDark
import com.koyshare.app.ui.theme.ChatMutedDark
import com.koyshare.app.ui.theme.ChatTopPillDark
import com.koyshare.app.ui.theme.KoyBlue
import com.koyshare.app.ui.theme.KoyOnline
import com.koyshare.database.DeviceEntity
import com.koyshare.database.DeviceGroupEntity
import com.koyshare.database.KoyShareRepository

/**
 * Telegram-style recipient picker for forwarding a text message or file/folder to one or more chats.
 */
@Composable
fun ForwardPickerDialog(
    previewTitle: String,
    previewSubtitle: String,
    devices: List<DeviceEntity>,
    groups: List<DeviceGroupEntity>,
    onDismiss: () -> Unit,
    onConfirm: (toAllOnline: Boolean, selectedGroups: List<DeviceGroupEntity>, selectedDevices: List<DeviceEntity>) -> Unit,
) {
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

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ChatTopPillDark,
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = {
            Column {
                Text("Forward to...", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Spacer(Modifier.height(2.dp))
                Text(
                    previewTitle,
                    color = KoyBlue,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (previewSubtitle.isNotBlank()) {
                    Text(
                        previewSubtitle,
                        color = ChatMutedDark,
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search devices or groups...", fontSize = 13.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))

                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (onlineCount > 0 && (q.isEmpty() || "all".contains(q) || "online".contains(q))) {
                        item(key = "all_online") {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = ChatCardDark,
                                border = BorderStroke(1.dp, if (sendToAll) KoyBlue else ChatCardBorderDark),
                                modifier = Modifier.fillMaxWidth().clickable { sendToAll = !sendToAll },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = sendToAll, onCheckedChange = { sendToAll = it })
                                    Spacer(Modifier.width(4.dp))
                                    Icon(Icons.Default.Devices, contentDescription = null, tint = KoyBlue, modifier = Modifier.size(20.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("All Online Devices", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                        Text("$onlineCount online now", color = KoyOnline, fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }

                    if (filteredGroups.isNotEmpty()) {
                        items(filteredGroups, key = { "grp:${it.id}" }) { grp ->
                            val checked = grp.id in selectedGroupIds
                            val memberCount = KoyShareRepository.parseMemberIds(grp.memberIdsJson).size
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = ChatCardDark,
                                border = BorderStroke(1.dp, if (checked) KoyBlue else ChatCardBorderDark),
                                modifier = Modifier.fillMaxWidth().clickable {
                                    selectedGroupIds = if (checked) selectedGroupIds - grp.id else selectedGroupIds + grp.id
                                },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = { isChecked ->
                                            selectedGroupIds = if (isChecked) selectedGroupIds + grp.id else selectedGroupIds - grp.id
                                        },
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Icon(Icons.Default.Groups, contentDescription = null, tint = KoyBlue, modifier = Modifier.size(20.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(grp.name, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("Group • $memberCount members", color = ChatMutedDark, fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }

                    items(filteredDevices, key = { "dev:${it.id}" }) { dev ->
                        val checked = dev.id in selectedDeviceIds
                        val isOnline = dev.connectionStatus == "online"
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = ChatCardDark,
                            border = BorderStroke(1.dp, if (checked) KoyBlue else ChatCardBorderDark),
                            modifier = Modifier.fillMaxWidth().clickable {
                                selectedDeviceIds = if (checked) selectedDeviceIds - dev.id else selectedDeviceIds + dev.id
                            },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        selectedDeviceIds = if (isChecked) selectedDeviceIds + dev.id else selectedDeviceIds - dev.id
                                    },
                                )
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    Icons.Default.PhoneAndroid,
                                    contentDescription = null,
                                    tint = if (isOnline) KoyOnline else ChatMutedDark,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(dev.deviceName, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${if (isOnline) "Online" else "Offline"} • ${dev.operatingSystem}",
                                        color = if (isOnline) KoyOnline else ChatMutedDark,
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = totalSelected > 0,
                onClick = {
                    val chosenGroups = groups.filter { it.id in selectedGroupIds }
                    val chosenDevices = devices.filter { it.id in selectedDeviceIds }
                    onConfirm(sendToAll, chosenGroups, chosenDevices)
                },
            ) {
                Text(if (totalSelected > 1) "Forward ($totalSelected)" else "Forward")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
