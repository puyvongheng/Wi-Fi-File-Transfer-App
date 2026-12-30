package com.koyshare.app.ui.screens

import android.graphics.Bitmap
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.koyshare.app.ui.components.formatTransferStatsLine
import com.koyshare.app.ui.theme.KoyBlue
import com.koyshare.app.util.MediaHelper
import com.koyshare.database.TransferEntity

@Composable
fun TransfersScreen(
    transfers: List<TransferEntity>,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onCancel: (String) -> Unit,
    onClearCompleted: () -> Unit,
    onOpenTransfer: (TransferEntity) -> Unit = {},
    onRetry: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current

    Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Transfers",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClearCompleted) { Text("Clear Done") }
        }
        Spacer(Modifier.height(8.dp))

        if (transfers.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No transfers yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(transfers, key = { it.transferId }) { tr ->
                    val isFolderOrMulti = tr.isFolder || tr.itemCount > 1
                    val canOpen = (tr.status == "completed" || tr.direction == "outgoing") &&
                        (tr.localRootPath.isNotBlank() || isFolderOrMulti)
                    val isVideo = !isFolderOrMulti && MediaHelper.isVideoFile(tr.fileName)
                    val canThumb = !isFolderOrMulti && tr.localRootPath.isNotBlank() && (
                        MediaHelper.isImageFile(tr.fileName) ||
                            isVideo ||
                            MediaHelper.isApkFile(tr.fileName) ||
                            MediaHelper.isPdfFile(tr.fileName)
                        )
                    val thumb by produceState<Bitmap?>(initialValue = null, tr.localRootPath, tr.fileName, canThumb) {
                        value = if (canThumb) {
                            MediaHelper.loadThumbnailBitmap(context, tr.localRootPath, tr.fileName, 256)
                        } else {
                            null
                        }
                    }
                    val ext = MediaHelper.extensionOf(tr.fileName).uppercase().ifBlank { "FILE" }

                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = canOpen) { onOpenTransfer(tr) },
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // Leading thumbnail / folder / extension badge
                                Box(
                                    modifier = Modifier
                                        .size(46.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (isFolderOrMulti) KoyBlue.copy(alpha = 0.2f)
                                            else MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    when {
                                        isFolderOrMulti -> {
                                            Icon(
                                                imageVector = Icons.Default.Folder,
                                                contentDescription = "Folder",
                                                tint = KoyBlue,
                                                modifier = Modifier.size(26.dp),
                                            )
                                        }
                                        thumb != null -> {
                                            Image(
                                                bitmap = thumb!!.asImageBitmap(),
                                                contentDescription = tr.fileName,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                            if (isVideo) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(22.dp)
                                                        .clip(CircleShape)
                                                        .background(Color.Black.copy(alpha = 0.65f)),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.PlayArrow,
                                                        contentDescription = "Play",
                                                        tint = Color.White,
                                                        modifier = Modifier.size(14.dp),
                                                    )
                                                }
                                            }
                                        }
                                        else -> {
                                            Text(
                                                ext.take(4),
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }

                                Spacer(Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        tr.fileName,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val dirLabel = if (tr.direction == "outgoing") "Sent" else "Received"
                                    val countPrefix = if (isFolderOrMulti) "${tr.itemCount} items • " else ""
                                    Text(
                                        "$dirLabel • $countPrefix${formatTransferStatsLine(tr)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (tr.status !in listOf("transferring", "paused", "connecting")) {
                                        val statusHint = when {
                                            tr.status == "completed" && isFolderOrMulti -> "Completed • Tap to open folder"
                                            tr.status == "completed" && canOpen -> "Completed • Tap to open"
                                            tr.direction == "outgoing" && canOpen -> "${tr.status.replaceFirstChar { it.uppercase() }} • Tap to open"
                                            else -> tr.status.replaceFirstChar { it.uppercase() }
                                        }
                                        Text(
                                            statusHint,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (canOpen) KoyBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }

                                if (tr.status == "failed" && onRetry != null) {
                                    TextButton(onClick = { onRetry(tr.transferId) }) { Text("Retry") }
                                }
                            }

                            if (tr.status in listOf("transferring", "paused", "connecting")) {
                                Spacer(Modifier.height(8.dp))
                                LinearProgressIndicator(
                                    progress = { (tr.progress / 100.0).toFloat().coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                                    if (tr.status == "transferring") {
                                        TextButton(onClick = { onPause(tr.transferId) }) { Text("Pause") }
                                    } else if (tr.status == "paused") {
                                        TextButton(onClick = { onResume(tr.transferId) }) { Text("Resume") }
                                    }
                                    TextButton(onClick = { onCancel(tr.transferId) }) { Text("Cancel") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
