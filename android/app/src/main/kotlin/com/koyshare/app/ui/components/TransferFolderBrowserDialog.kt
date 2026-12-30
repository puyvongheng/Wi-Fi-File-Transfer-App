package com.koyshare.app.ui.components

import android.graphics.Bitmap
import android.media.MediaPlayer
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.koyshare.app.ui.theme.ChatBgDark
import com.koyshare.app.ui.theme.ChatCardBorderDark
import com.koyshare.app.ui.theme.ChatCardDark
import com.koyshare.app.ui.theme.ChatIconBoxDark
import com.koyshare.app.ui.theme.ChatMutedDark
import com.koyshare.app.ui.theme.ChatTopPillDark
import com.koyshare.app.ui.theme.KoyBlue
import com.koyshare.app.util.MediaHelper
import com.koyshare.core.model.FormatUtils
import com.koyshare.database.TransferItemEntity
import kotlinx.coroutines.delay

/**
 * Interactive nested folder & subfolder browser inside chat.
 * Lets users drill into any subfolder, play MP3/audio inline, preview images, or open any file.
 */
@Composable
fun TransferFolderBrowserDialog(
    transferTitle: String,
    items: List<TransferItemEntity>,
    onPreviewImage: (pathOrUri: String, fileName: String) -> Unit,
    onPreviewVideo: ((pathOrUri: String, fileName: String) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val initialPrefix = remember(items) {
        val firstSegs = items.map { it.relativePath.replace('\\', '/').trim('/').substringBefore('/', "") }
        if (items.isNotEmpty() && firstSegs.all { it.isNotEmpty() && it == firstSegs.first() }) {
            "${firstSegs.first()}/"
        } else {
            ""
        }
    }
    var currentPrefix by remember(initialPrefix) { mutableStateOf(initialPrefix) }

    // Shared inline audio player inside the browser
    var playingItemPath by remember { mutableStateOf("") }
    var playingTitle by remember { mutableStateOf("") }
    var isPlaying by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var posMs by remember { mutableIntStateOf(0) }
    var durMs by remember { mutableIntStateOf(0) }

    LaunchedEffect(isPlaying, player) {
        while (isPlaying) {
            val mp = player ?: break
            try {
                if (mp.isPlaying) {
                    posMs = mp.currentPosition
                    if (mp.duration > 0) durMs = mp.duration
                }
            } catch (_: Exception) {
                break
            }
            delay(200L)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            try {
                player?.stop()
                player?.release()
            } catch (_: Exception) {
            }
            player = null
        }
    }

    fun toggleAudio(pathOrUri: String, title: String) {
        if (playingItemPath == pathOrUri && player != null) {
            try {
                if (isPlaying) {
                    player?.pause()
                    isPlaying = false
                } else {
                    player?.start()
                    isPlaying = true
                }
            } catch (_: Exception) {
            }
            return
        }
        try {
            player?.stop()
            player?.release()
        } catch (_: Exception) {
        }
        val uri = MediaHelper.resolveViewUri(context, pathOrUri) ?: return
        try {
            playingItemPath = pathOrUri
            playingTitle = title
            posMs = 0
            durMs = 0
            player = MediaPlayer().apply {
                setDataSource(context, uri)
                setOnPreparedListener {
                    durMs = it.duration
                    it.start()
                    isPlaying = true
                }
                setOnCompletionListener {
                    isPlaying = false
                    posMs = 0
                }
                prepareAsync()
            }
        } catch (_: Exception) {
            isPlaying = false
            playingItemPath = ""
        }
    }

    val normalizedItems = remember(items) {
        items.map { it to it.relativePath.replace('\\', '/').trim('/') }
    }
    val subDirs = remember(normalizedItems, currentPrefix) {
        val counts = linkedMapOf<String, Int>()
        normalizedItems.forEach { (_, rel) ->
            if (rel.startsWith(currentPrefix)) {
                val rest = rel.removePrefix(currentPrefix)
                val slash = rest.indexOf('/')
                if (slash > 0) {
                    val dirName = rest.substring(0, slash)
                    counts[dirName] = (counts[dirName] ?: 0) + 1
                }
            }
        }
        counts.entries.sortedBy { it.key.lowercase() }.map { it.key to it.value }
    }
    val filesHere = remember(normalizedItems, currentPrefix) {
        normalizedItems.filter { (_, rel) ->
            if (!rel.startsWith(currentPrefix)) false
            else !rel.removePrefix(currentPrefix).contains('/')
        }.map { (entity, rel) ->
            entity to rel.removePrefix(currentPrefix)
        }.sortedBy { it.second.lowercase() }
    }

    val breadcrumb = if (currentPrefix.isEmpty()) transferTitle else currentPrefix.trimEnd('/').replace("/", " / ")

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = ChatBgDark, contentColor = Color.White) {
            Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                // Header
                Surface(color = ChatTopPillDark, shadowElevation = 2.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = {
                            if (currentPrefix.isNotEmpty()) {
                                val trimmed = currentPrefix.trimEnd('/')
                                val parentSlash = trimmed.lastIndexOf('/')
                                currentPrefix = if (parentSlash >= 0) trimmed.substring(0, parentSlash + 1) else ""
                            } else {
                                onDismiss()
                            }
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(breadcrumb, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${subDirs.size} folder(s) • ${filesHere.size} file(s)", color = ChatMutedDark, fontSize = 12.sp)
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                        }
                    }
                }

                if (items.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("No indexed items available for this transfer.", color = ChatMutedDark)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(subDirs, key = { "dir:$currentPrefix${it.first}" }) { (dirName, count) ->
                            Surface(
                                modifier = Modifier.fillMaxWidth().clickable { currentPrefix = "$currentPrefix$dirName/" },
                                shape = RoundedCornerShape(14.dp),
                                color = ChatCardDark,
                                border = BorderStroke(1.dp, ChatCardBorderDark),
                            ) {
                                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(KoyBlue.copy(alpha = 0.2f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Default.Folder, contentDescription = null, tint = KoyBlue, modifier = Modifier.size(26.dp))
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(dirName, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("$count item(s) • Tap to open folder", color = ChatMutedDark, fontSize = 12.sp)
                                    }
                                }
                            }
                        }

                        items(filesHere, key = { "file:${it.first.transferId}:${it.first.itemIndex}" }) { (item, fileName) ->
                            val isImage = MediaHelper.isImageFile(fileName)
                            val isVideo = MediaHelper.isVideoFile(fileName)
                            val isPdf = MediaHelper.isPdfFile(fileName)
                            val isAudio = MediaHelper.isAudioFile(fileName)
                            val ext = MediaHelper.extensionOf(fileName).uppercase().ifBlank { "FILE" }
                            val isThisPlaying = playingItemPath == item.localPath && isPlaying
                            val thumb by produceState<Bitmap?>(null, item.localPath, fileName) {
                                value = if (item.localPath.isNotBlank() && (isImage || isVideo || isPdf)) {
                                    MediaHelper.loadThumbnailBitmap(context, item.localPath, fileName, 200)
                                } else null
                            }

                            Surface(
                                modifier = Modifier.fillMaxWidth().clickable(enabled = item.localPath.isNotBlank()) {
                                    when {
                                        isAudio -> toggleAudio(item.localPath, fileName)
                                        isImage -> onPreviewImage(item.localPath, fileName)
                                        isVideo && onPreviewVideo != null -> onPreviewVideo(item.localPath, fileName)
                                        else -> MediaHelper.openFileExternally(context, item.localPath, fileName)
                                    }
                                },
                                shape = RoundedCornerShape(14.dp),
                                color = ChatCardDark,
                                border = BorderStroke(1.dp, ChatCardBorderDark),
                            ) {
                                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    when {
                                        thumb != null -> Image(
                                            bitmap = thumb!!.asImageBitmap(),
                                            contentDescription = fileName,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)),
                                        )
                                        isAudio -> Box(
                                            modifier = Modifier.size(44.dp).clip(CircleShape).background(KoyBlue),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                if (isThisPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                                contentDescription = null,
                                                tint = Color.White,
                                            )
                                        }
                                        else -> Box(
                                            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(ChatIconBoxDark),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(ext.take(4), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                        }
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(fileName, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${FormatUtils.formatBytes(item.fileSize)} • $ext • ${if (isAudio) "Tap to play" else "Tap to open"}",
                                            color = ChatMutedDark,
                                            fontSize = 12.sp,
                                        )
                                    }
                                    if (item.localPath.isNotBlank()) {
                                        IconButton(onClick = { MediaHelper.openFileExternally(context, item.localPath, fileName) }) {
                                            Icon(Icons.Default.OpenInNew, contentDescription = "Open", tint = ChatMutedDark, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Bottom mini player bar when playing an MP3/audio inside a folder
                if (playingItemPath.isNotBlank()) {
                    Surface(color = ChatTopPillDark, shadowElevation = 4.dp) {
                        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                            if (durMs > 0) {
                                LinearProgressIndicator(
                                    progress = { (posMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth().height(3.dp),
                                    color = KoyBlue,
                                    trackColor = Color.White.copy(alpha = 0.2f),
                                )
                                Spacer(Modifier.height(6.dp))
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.MusicNote, contentDescription = null, tint = KoyBlue, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(playingTitle, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${MediaHelper.formatAudioClock(posMs)} / ${MediaHelper.formatAudioClock(durMs)}", color = ChatMutedDark, fontSize = 11.sp)
                                }
                                IconButton(onClick = { toggleAudio(playingItemPath, playingTitle) }) {
                                    Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = null, tint = Color.White)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
