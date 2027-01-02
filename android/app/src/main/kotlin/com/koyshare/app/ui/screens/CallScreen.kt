package com.koyshare.app.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.automirrored.filled.StopScreenShare
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.koyshare.app.ui.theme.ChatBubbleOutEnd
import com.koyshare.app.ui.theme.ChatBubbleOutStart
import com.koyshare.app.ui.theme.KoyOnline
import com.koyshare.transfer.CallPhase
import com.koyshare.transfer.CallUiState

@Composable
fun CallOverlayScreen(
    state: CallUiState,
    onAccept: () -> Unit,
    onReject: () -> Unit,
    onEnd: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleCamera: () -> Unit,
    onFlipCamera: () -> Unit,
    onToggleScreenShare: () -> Unit,
    onQualitySelected: (String) -> Unit = {},
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFF0A1017),
        contentColor = Color.White,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Remote video / screen full-bleed canvas
            if (state.remoteFrame != null) {
                Image(
                    bitmap = state.remoteFrame!!.asImageBitmap(),
                    contentDescription = "Remote Video",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val initials = state.peerName.split(" ", "-").filter { it.isNotBlank() }.take(2)
                        .joinToString("") { it.first().uppercase() }.ifBlank { "K" }
                    Box(
                        modifier = Modifier
                            .size(110.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(listOf(ChatBubbleOutStart, ChatBubbleOutEnd))),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(initials, color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(18.dp))
                    Text(state.peerName, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    val statusText = when (state.phase) {
                        CallPhase.INCOMING -> "Incoming ${state.mode.replaceFirstChar { it.uppercase() }} Call..."
                        CallPhase.OUTGOING -> "Calling (${state.mode})..."
                        CallPhase.ACTIVE -> {
                            val m = state.durationSec / 60
                            val s = state.durationSec % 60
                            "%02d:%02d".format(m, s) + (if (state.remoteMuted) " • Peer muted" else "")
                        }
                        CallPhase.IDLE -> ""
                    }
                    Text(statusText, color = KoyOnline, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
            }

            // Top-left live telemetry & quality switcher pill
            if (state.phase == CallPhase.ACTIVE) {
                var qualityExpanded by remember { mutableStateOf(false) }
                val dotColor = when {
                    state.rttMs > 220 || state.packetLossPct > 10f -> Color(0xFFF87171)
                    state.rttMs > 90 || state.packetLossPct > 3f -> Color(0xFFFBBF24)
                    else -> Color(0xFF4ADE80)
                }
                val modeTag = if (state.networkMode == "online") "WAN" else "LAN"
                val statsText = buildString {
                    append("$modeTag • ${state.transportMode} • ${state.activeProfileLabel}")
                    if (state.rttMs > 0) append(" • ${state.rttMs}ms")
                    if (state.transportMode == "UDP") append(" • ${"%.1f".format(state.packetLossPct)}%")
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF17212B).copy(alpha = 0.88f),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(dotColor))
                            Text(statsText, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Box {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF17212B).copy(alpha = 0.88f),
                            modifier = Modifier.clickable { qualityExpanded = true },
                        ) {
                            Text(
                                text = state.qualityMode.replaceFirstChar { it.uppercase() }
                                    .replace("Audio_only", "Audio"),
                                color = Color(0xFF38BDF8),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = qualityExpanded,
                            onDismissRequest = { qualityExpanded = false },
                        ) {
                            listOf(
                                "Auto (Adaptive)" to "auto",
                                "720p @ 30fps" to "720p30",
                                "480p @ 20fps" to "480p20",
                                "360p @ 12fps" to "360p12",
                                "Audio Only" to "audio_only",
                            ).forEach { (label, key) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        qualityExpanded = false
                                        onQualitySelected(key)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // Local PiP preview
            if (state.phase == CallPhase.ACTIVE && state.localFrame != null) {
                Image(
                    bitmap = state.localFrame!!.asImageBitmap(),
                    contentDescription = "Local Preview",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(14.dp)
                        .size(width = 110.dp, height = 150.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black),
                )
            }

            // Bottom floating controls
            if (state.phase == CallPhase.INCOMING) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 44.dp),
                    horizontalArrangement = Arrangement.spacedBy(56.dp),
                ) {
                    CallCircleButton(Icons.Default.CallEnd, "Decline", Color(0xFFE53935), onReject)
                    CallCircleButton(Icons.Default.Call, "Accept", Color(0xFF4DCD5E), onAccept)
                }
            } else {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 26.dp)
                        .clip(RoundedCornerShape(32.dp))
                        .background(Color(0xFF17212B).copy(alpha = 0.92f))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CallCircleButton(
                        icon = if (state.micMuted) Icons.Default.MicOff else Icons.Default.Mic,
                        desc = "Mute",
                        bg = if (state.micMuted) ChatBubbleOutStart else Color(0xFF283546),
                        onClick = onToggleMute,
                        size = 48.dp,
                    )
                    CallCircleButton(
                        icon = if (state.videoSource == "camera") Icons.Default.Videocam else Icons.Default.VideocamOff,
                        desc = "Camera",
                        bg = if (state.videoSource == "camera") ChatBubbleOutStart else Color(0xFF283546),
                        onClick = onToggleCamera,
                        size = 48.dp,
                    )
                    CallCircleButton(
                        icon = Icons.Default.Cameraswitch,
                        desc = "Flip Camera",
                        bg = Color(0xFF283546),
                        onClick = onFlipCamera,
                        size = 48.dp,
                    )
                    CallCircleButton(
                        icon = if (state.videoSource == "screen") Icons.AutoMirrored.Filled.StopScreenShare else Icons.AutoMirrored.Filled.ScreenShare,
                        desc = "Screen Share",
                        bg = if (state.videoSource == "screen") Color(0xFF3390EC) else Color(0xFF283546),
                        onClick = onToggleScreenShare,
                        size = 48.dp,
                    )
                    CallCircleButton(
                        icon = Icons.Default.CallEnd,
                        desc = "End",
                        bg = Color(0xFFE53935),
                        onClick = onEnd,
                        size = 52.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun CallCircleButton(
    icon: ImageVector,
    desc: String,
    bg: Color,
    onClick: () -> Unit,
    size: androidx.compose.ui.unit.Dp = 64.dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(bg)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = desc, tint = Color.White, modifier = Modifier.size(size * 0.45f))
    }
}
