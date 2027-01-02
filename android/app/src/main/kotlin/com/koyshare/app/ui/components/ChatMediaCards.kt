package com.koyshare.app.ui.components

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.koyshare.app.ui.theme.ChatBubbleOutEnd
import com.koyshare.app.ui.theme.ChatBubbleOutStart
import com.koyshare.app.ui.theme.KoyBlue
import com.koyshare.app.ui.theme.KoyFailedText
import com.koyshare.app.util.KoyMediaNotificationHelper
import com.koyshare.app.util.MediaHelper
import com.koyshare.core.model.FormatUtils
import com.koyshare.database.TransferEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val TELEGRAM_WAVE_BARS = floatArrayOf(
    0.16f, 0.22f, 0.18f, 0.36f, 0.62f, 0.85f, 0.54f, 0.92f, 0.78f, 0.66f,
    0.96f, 0.58f, 0.82f, 0.74f, 0.48f, 0.88f, 0.95f, 0.70f, 0.52f, 0.78f,
    0.90f, 0.60f, 0.42f, 0.74f, 0.84f, 0.68f, 0.44f, 0.62f, 0.36f, 0.50f,
    0.40f, 0.28f, 0.34f, 0.24f, 0.20f, 0.26f, 0.18f, 0.22f, 0.16f, 0.20f,
)

/**
 * Formats real measured transfer stats matching:
 * - Completed: "2.34 GB • Avg 83.3 MB/s • 28.8s"
 * - Transferring: "12.4 MB / 25.0 MB • 49% • 18.2 MB/s • 1s"
 */
fun formatTransferStatsLine(tr: TransferEntity): String {
    return when (tr.status) {
        "completed" -> {
            val durSec = if (tr.etaSeconds > 0.0) {
                tr.etaSeconds
            } else if (tr.completedAt > tr.createdAt) {
                ((tr.completedAt - tr.createdAt).coerceAtLeast(100L)) / 1000.0
            } else {
                0.1
            }
            val avgSpeed = if (tr.speed > 0.0) {
                tr.speed
            } else if (tr.fileSize > 0L && durSec > 0.0) {
                tr.fileSize.toDouble() / durSec
            } else {
                0.0
            }
            if (avgSpeed > 0.0) {
                "${FormatUtils.formatBytes(tr.fileSize)} • Avg ${FormatUtils.formatSpeed(avgSpeed)} • ${FormatUtils.formatDuration(durSec)}"
            } else {
                "${FormatUtils.formatBytes(tr.fileSize)} • ${FormatUtils.formatDuration(durSec)}"
            }
        }
        "transferring" -> {
            val speedPart = if (tr.speed > 0.0) " • ${FormatUtils.formatSpeed(tr.speed)}" else ""
            val etaPart = if (tr.etaSeconds > 0.0) " • ${FormatUtils.formatEta(tr.etaSeconds)}" else ""
            "${FormatUtils.formatBytes(tr.transferredBytes)} / ${FormatUtils.formatBytes(tr.fileSize)} • ${tr.progress.toInt()}%$speedPart$etaPart"
        }
        else -> "${FormatUtils.formatBytes(tr.transferredBytes)} / ${FormatUtils.formatBytes(tr.fileSize)} • ${tr.progress.toInt()}%"
    }
}

/**
 * Telegram-inspired inline MP3 / Music player card with Play/Pause, seek bar, and duration.
 */
@Composable
fun InlineAudioPlayerCard(
    transfer: TransferEntity,
    isOutgoing: Boolean,
    timeLabel: String,
    headerBadge: String = "",
    onOpenExternal: () -> Unit,
    onRetry: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val canPlay = transfer.localRootPath.isNotBlank() && (transfer.status == "completed" || isOutgoing)
    var player by remember(transfer.transferId) { mutableStateOf<MediaPlayer?>(null) }
    var isPlaying by remember(transfer.transferId) { mutableStateOf(false) }
    var positionMs by remember(transfer.transferId) { mutableIntStateOf(0) }
    var durationMs by remember(transfer.transferId) { mutableIntStateOf(0) }

    val probedDurationMs by produceState(initialValue = 0, transfer.localRootPath, canPlay) {
        if (!canPlay) {
            value = 0
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            val uri = MediaHelper.resolveViewUri(context, transfer.localRootPath) ?: return@withContext 0
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(context, uri)
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull() ?: 0
            } catch (_: Exception) {
                0
            } finally {
                try {
                    mmr.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    val totalDurMs = if (durationMs > 0) durationMs else probedDurationMs
    val coverArtBmp by produceState<Bitmap?>(initialValue = null, transfer.localRootPath, transfer.status) {
        value = if (transfer.localRootPath.isNotBlank() && (transfer.status == "completed" || transfer.direction == "outgoing")) {
            MediaHelper.loadAudioCoverArt(context, transfer.localRootPath, 192)
        } else null
    }

    LaunchedEffect(isPlaying, player) {
        while (isPlaying) {
            val mp = player ?: break
            try {
                if (mp.isPlaying) {
                    positionMs = mp.currentPosition
                    if (mp.duration > 0) durationMs = mp.duration
                }
            } catch (_: Exception) {
                break
            }
            delay(250L)
        }
    }

    LaunchedEffect(isPlaying, transfer.fileName, durationMs, probedDurationMs) {
        if (isPlaying) {
            KoyMediaNotificationHelper.updatePlayback(
                context = context,
                title = transfer.fileName.substringBeforeLast('.').ifBlank { transfer.fileName },
                subtitle = "KOY SHARE Audio",
                isPlaying = true,
                positionMs = positionMs.toLong(),
                durationMs = maxOf(durationMs, probedDurationMs).toLong(),
            )
        }
    }

    DisposableEffect(transfer.transferId) {
        onDispose {
            try {
                player?.stop()
                player?.release()
            } catch (_: Exception) {
            }
            player = null
            KoyMediaNotificationHelper.clear(context)
        }
    }

    val displayTitle = transfer.fileName.substringBeforeLast('.')
        .ifBlank { transfer.fileName }
    val statsLine = formatTransferStatsLine(transfer)
    val clockText = if (positionMs > 0 && totalDurMs > 0) {
        "${MediaHelper.formatAudioClock(positionMs)} / ${MediaHelper.formatAudioClock(totalDurMs)}"
    } else if (totalDurMs > 0) {
        MediaHelper.formatAudioClock(totalDurMs)
    } else {
        MediaHelper.extensionOf(transfer.fileName).uppercase().ifBlank { "AUDIO" }
    }

    val cs = MaterialTheme.colorScheme
    val bubbleShape = RoundedCornerShape(16.dp, 16.dp, if (isOutgoing) 4.dp else 16.dp, if (isOutgoing) 16.dp else 4.dp)
    Surface(
        modifier = Modifier.fillMaxWidth(0.82f),
        shape = bubbleShape,
        color = if (isOutgoing) cs.primaryContainer.copy(alpha = 0.42f) else cs.surfaceContainer,
        border = BorderStroke(1.dp, if (isOutgoing) cs.primary.copy(alpha = 0.45f) else cs.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            if (headerBadge.isNotBlank()) {
                Text(
                    headerBadge,
                    color = cs.primary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .padding(bottom = 6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(cs.onSurface.copy(alpha = 0.08f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (canPlay) Brush.linearGradient(listOf(ChatBubbleOutStart, ChatBubbleOutEnd))
                            else Brush.linearGradient(listOf(cs.surfaceContainerHighest, cs.surfaceContainerHighest)),
                        )
                        .clickable(enabled = canPlay || (transfer.status == "failed" && onRetry != null)) {
                            if (transfer.status == "failed" && onRetry != null) {
                                onRetry()
                                return@clickable
                            }
                            val existing = player
                            if (existing != null) {
                                try {
                                    if (isPlaying) {
                                        existing.pause()
                                        isPlaying = false
                                    } else {
                                        existing.start()
                                        isPlaying = true
                                    }
                                } catch (_: Exception) {
                                    existing.release()
                                    player = null
                                    isPlaying = false
                                }
                            } else {
                                val uri = MediaHelper.resolveViewUri(context, transfer.localRootPath) ?: return@clickable
                                try {
                                    val mp = MediaPlayer().apply {
                                        setDataSource(context, uri)
                                        setOnPreparedListener {
                                            durationMs = it.duration
                                            it.start()
                                            isPlaying = true
                                        }
                                        setOnCompletionListener {
                                            isPlaying = false
                                            positionMs = 0
                                        }
                                        setOnErrorListener { _, _, _ ->
                                            isPlaying = false
                                            true
                                        }
                                        prepareAsync()
                                    }
                                    player = mp
                                } catch (_: Exception) {
                                    isPlaying = false
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (coverArtBmp != null) {
                        Image(
                            bitmap = coverArtBmp!!.asImageBitmap(),
                            contentDescription = "Album Cover",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.36f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = Color.White,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    } else {
                        Icon(
                            imageVector = when {
                                isPlaying -> Icons.Default.Pause
                                canPlay -> Icons.Default.PlayArrow
                                else -> Icons.Default.MusicNote
                            },
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayTitle,
                        color = cs.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (transfer.status == "failed") {
                            transfer.errorMessage.ifBlank { "Failed" }
                        } else {
                            "$clockText  •  $timeLabel"
                        },
                        color = if (transfer.status == "failed") KoyFailedText else cs.onSurfaceVariant,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(1.dp))
                    Text(
                        text = statsLine,
                        color = cs.onSurfaceVariant.copy(alpha = 0.85f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (canPlay) {
                    IconButton(onClick = onOpenExternal, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open external", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                }
            }

            if (totalDurMs > 0 && (isPlaying || positionMs > 0)) {
                Slider(
                    value = positionMs.toFloat().coerceIn(0f, totalDurMs.toFloat()),
                    onValueChange = { newPos ->
                        positionMs = newPos.toInt()
                        try {
                            player?.seekTo(positionMs)
                        } catch (_: Exception) {
                        }
                    },
                    valueRange = 0f..totalDurMs.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = cs.primary,
                        activeTrackColor = cs.primary,
                        inactiveTrackColor = cs.onSurface.copy(alpha = 0.18f),
                    ),
                    modifier = Modifier.fillMaxWidth().height(26.dp),
                )
            }
        }
    }
}

/**
 * Telegram-inspired blue waveform voice-note bubble with inline Play/Pause & progress.
 */
@Composable
fun InlineVoiceNoteCard(
    transfer: TransferEntity,
    isOutgoing: Boolean,
    timeLabel: String,
    headerBadge: String = "",
    onRetry: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val canPlay = transfer.localRootPath.isNotBlank() && (transfer.status == "completed" || isOutgoing)
    var player by remember(transfer.transferId) { mutableStateOf<MediaPlayer?>(null) }
    var isPlaying by remember(transfer.transferId) { mutableStateOf(false) }
    var positionMs by remember(transfer.transferId) { mutableIntStateOf(0) }
    var durationMs by remember(transfer.transferId) {
        mutableIntStateOf((((transfer.fileSize - 44L).coerceAtLeast(0L) / 32L)).toInt())
    }

    LaunchedEffect(isPlaying, player) {
        while (isPlaying) {
            val mp = player ?: break
            try {
                if (mp.isPlaying) {
                    positionMs = mp.currentPosition
                    if (mp.duration > 0) durationMs = mp.duration
                }
            } catch (_: Exception) {
                break
            }
            delay(120L)
        }
    }

    LaunchedEffect(isPlaying, transfer.fileName, durationMs) {
        if (isPlaying) {
            KoyMediaNotificationHelper.updatePlayback(
                context = context,
                title = "Voice Note",
                subtitle = transfer.fileName,
                isPlaying = true,
                positionMs = positionMs.toLong(),
                durationMs = durationMs.toLong(),
            )
        }
    }

    DisposableEffect(transfer.transferId) {
        onDispose {
            try {
                player?.stop()
                player?.release()
            } catch (_: Exception) {
            }
            player = null
            KoyMediaNotificationHelper.clear(context)
        }
    }

    val progressFraction = if (durationMs > 0 && positionMs > 0) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else 1f
    val shownMs = if (isPlaying || positionMs > 0) positionMs else durationMs
    val clock = MediaHelper.formatAudioClock(shownMs)

    val cs = MaterialTheme.colorScheme
    val bubbleShape = RoundedCornerShape(16.dp, 16.dp, if (isOutgoing) 4.dp else 16.dp, if (isOutgoing) 16.dp else 4.dp)
    Surface(
        shape = bubbleShape,
        color = if (isOutgoing) cs.primaryContainer.copy(alpha = 0.42f) else cs.surfaceContainer,
        border = BorderStroke(1.dp, if (isOutgoing) cs.primary.copy(alpha = 0.45f) else cs.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            if (headerBadge.isNotBlank()) {
                Text(
                    headerBadge,
                    color = cs.primary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = 5.dp),
                )
            }
            Row(
                modifier = Modifier.widthIn(min = 240.dp, max = 310.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(KoyBlue)
                        .clickable(enabled = canPlay || (transfer.status == "failed" && onRetry != null)) {
                            if (transfer.status == "failed" && onRetry != null) {
                                onRetry()
                                return@clickable
                            }
                            val existing = player
                            if (existing != null) {
                                try {
                                    if (isPlaying) {
                                        existing.pause()
                                        isPlaying = false
                                    } else {
                                        existing.start()
                                        isPlaying = true
                                    }
                                } catch (_: Exception) {
                                    existing.release()
                                    player = null
                                    isPlaying = false
                                }
                            } else {
                                val uri = MediaHelper.resolveViewUri(context, transfer.localRootPath) ?: return@clickable
                                try {
                                    player = MediaPlayer.create(context, uri)?.apply {
                                        if (duration > 0) durationMs = duration
                                        setOnCompletionListener {
                                            isPlaying = false
                                            positionMs = 0
                                        }
                                        start()
                                    }
                                    isPlaying = player != null
                                } catch (_: Exception) {
                                    isPlaying = false
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }

                Spacer(Modifier.width(10.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Canvas(modifier = Modifier.fillMaxWidth().height(26.dp)) {
                        val barCount = TELEGRAM_WAVE_BARS.size
                        val slot = size.width / barCount
                        val barW = (slot * 0.56f).coerceAtLeast(2f)
                        val playedLimit = (barCount * progressFraction).toInt()
                        TELEGRAM_WAVE_BARS.forEachIndexed { idx, amp ->
                            val bh = (size.height * amp).coerceAtLeast(4f)
                            val x = idx * slot
                            val y = (size.height - bh) / 2f
                            drawRoundRect(
                                color = if (idx <= playedLimit) KoyBlue else KoyBlue.copy(alpha = 0.35f),
                                topLeft = Offset(x, y),
                                size = Size(barW, bh),
                                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                            )
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            "$clock, ${FormatUtils.formatBytes(transfer.fileSize)}",
                            color = cs.onSurfaceVariant,
                            fontSize = 11.sp,
                        )
                        Box(modifier = Modifier.size(5.dp).clip(CircleShape).background(cs.primary))
                        Text(timeLabel, color = cs.onSurfaceVariant, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}
