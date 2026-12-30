package com.koyshare.app.ui.components

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.os.Build
import android.widget.Toast
import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.koyshare.app.ui.theme.YouTubeRed
import com.koyshare.app.util.KoyMediaNotificationHelper
import com.koyshare.app.util.MediaHelper
import kotlinx.coroutines.delay

data class MediaGalleryItem(
    val pathOrUri: String,
    val fileName: String,
    val isVideo: Boolean,
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun InAppMediaGalleryDialog(
    items: List<MediaGalleryItem>,
    initialIndex: Int = 0,
    onDismiss: () -> Unit,
    onOpenExternal: (MediaGalleryItem) -> Unit,
) {
    if (items.isEmpty()) {
        onDismiss()
        return
    }
    val context = LocalContext.current
    var currentIndex by remember(items, initialIndex) {
        mutableIntStateOf(initialIndex.coerceIn(0, items.lastIndex))
    }
    val current = items[currentIndex]

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            if (current.isVideo) {
                YouTubeVideoPlayerSurface(
                    item = current,
                    itemIndex = currentIndex,
                    totalItems = items.size,
                    onPrev = if (currentIndex > 0) ({ currentIndex -= 1 }) else null,
                    onNext = if (currentIndex < items.lastIndex) ({ currentIndex += 1 }) else null,
                    onDismiss = onDismiss,
                    onOpenExternal = { onOpenExternal(current) },
                )
            } else {
                val bitmap by produceState<Bitmap?>(initialValue = null, current.pathOrUri) {
                    value = MediaHelper.loadFullBitmap(context, current.pathOrUri, 2048)
                }
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap!!.asImageBitmap(),
                        contentDescription = current.fileName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(vertical = 70.dp),
                    )
                } else {
                    Text(
                        "Preview unavailable",
                        color = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                // Image top header bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent),
                            ),
                        )
                        .statusBarsPadding()
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            current.fileName,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (items.size > 1) {
                            Text(
                                "${currentIndex + 1} / ${items.size}",
                                color = Color(0xFF7DD3FC),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            val uri = MediaHelper.resolveViewUri(context, current.pathOrUri)
                            if (uri != null) {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newUri(context.contentResolver, current.fileName, uri))
                                Toast.makeText(context, "Copied image", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "Image not available", Toast.LENGTH_SHORT).show()
                            }
                        },
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy image", tint = Color.White)
                    }
                    IconButton(onClick = { onOpenExternal(current) }) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open externally", tint = Color.White)
                    }
                }

                // Album navigation arrows for images
                if (items.size > 1) {
                    if (currentIndex > 0) {
                        IconButton(
                            onClick = { currentIndex -= 1 },
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .padding(start = 10.dp)
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.55f)),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Previous", tint = Color.White)
                        }
                    }
                    if (currentIndex < items.lastIndex) {
                        IconButton(
                            onClick = { currentIndex += 1 },
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .padding(end = 10.dp)
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.55f)),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Next", tint = Color.White)
                        }
                    }
                }
            }
        }
    }
}

private fun formatClockMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

private val YOUTUBE_SPEEDS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

@Composable
private fun YouTubeVideoPlayerSurface(
    item: MediaGalleryItem,
    itemIndex: Int,
    totalItems: Int,
    onPrev: (() -> Unit)?,
    onNext: (() -> Unit)?,
    onDismiss: () -> Unit,
    onOpenExternal: () -> Unit,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val uri = remember(item.pathOrUri) { MediaHelper.resolveViewUri(context, item.pathOrUri) }
    var videoViewRef by remember(item.pathOrUri) { mutableStateOf<VideoView?>(null) }
    var mediaPlayerRef by remember(item.pathOrUri) { mutableStateOf<MediaPlayer?>(null) }
    var isPlaying by remember(item.pathOrUri) { mutableStateOf(false) }
    var isMuted by remember(item.pathOrUri) { mutableStateOf(false) }
    var isLandscape by remember { mutableStateOf(false) }
    var playbackSpeed by remember(item.pathOrUri) { mutableFloatStateOf(1.0f) }
    var durationMs by remember(item.pathOrUri) { mutableIntStateOf(0) }
    var positionMs by remember(item.pathOrUri) { mutableIntStateOf(0) }
    var videoError by remember(item.pathOrUri) { mutableStateOf(false) }
    var showControls by remember(item.pathOrUri) { mutableStateOf(true) }
    var interactionNonce by remember { mutableLongStateOf(0L) }
    var seekBadgeText by remember { mutableStateOf<String?>(null) }
    var seekBadgeLeft by remember { mutableStateOf(false) }

    fun touchControls() {
        showControls = true
        interactionNonce += 1L
    }

    fun applySpeed(speed: Float) {
        playbackSpeed = speed
        val mp = mediaPlayerRef ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val params = mp.playbackParams
                params.speed = speed
                mp.playbackParams = params
            } catch (_: Exception) {
            }
        }
    }

    fun seekBy(deltaMs: Int) {
        val vv = videoViewRef ?: return
        val maxDur = durationMs.coerceAtLeast(vv.duration.coerceAtLeast(0))
        val target = (vv.currentPosition + deltaMs).coerceIn(0, maxDur.coerceAtLeast(1))
        vv.seekTo(target)
        positionMs = target
        seekBadgeLeft = deltaMs < 0
        seekBadgeText = if (deltaMs < 0) "-10s" else "+10s"
        interactionNonce += 1L
    }

    // Auto-hide controls after 3 seconds while playing (YouTube behavior)
    LaunchedEffect(showControls, isPlaying, interactionNonce) {
        if (showControls && isPlaying) {
            delay(3_200L)
            showControls = false
        }
    }

    // Auto-hide double-tap -10s / +10s badge
    LaunchedEffect(seekBadgeText, interactionNonce) {
        if (seekBadgeText != null) {
            delay(750L)
            seekBadgeText = null
        }
    }

    // Smooth scrubber ticker
    LaunchedEffect(item.pathOrUri, isPlaying) {
        while (isPlaying) {
            val vv = videoViewRef
            if (vv != null) {
                try {
                    positionMs = vv.currentPosition.coerceAtLeast(0)
                    if (durationMs <= 0) durationMs = vv.duration.coerceAtLeast(0)
                } catch (_: Exception) {
                }
            }
            delay(200L)
        }
    }

    LaunchedEffect(item.pathOrUri, isPlaying, durationMs) {
        if (isPlaying) {
            KoyMediaNotificationHelper.updatePlayback(
                context = context,
                title = item.fileName,
                subtitle = "KOY SHARE Video",
                isPlaying = true,
                positionMs = positionMs.toLong(),
                durationMs = durationMs.toLong(),
            )
        }
    }

    DisposableEffect(item.pathOrUri) {
        onDispose {
            try {
                videoViewRef?.stopPlayback()
            } catch (_: Exception) {
            }
            try {
                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            } catch (_: Exception) {
            }
            KoyMediaNotificationHelper.clear(context)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (uri == null || videoError) {
            Column(
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Video preview unavailable in-app", color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp)
                TextButton(onClick = onOpenExternal) {
                    Text("Open with external player", color = Color(0xFF7DD3FC))
                }
            }
        } else {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        setOnPreparedListener { mp ->
                            mediaPlayerRef = mp
                            mp.isLooping = false
                            val vol = if (isMuted) 0f else 1f
                            mp.setVolume(vol, vol)
                            durationMs = mp.duration.coerceAtLeast(0)
                            start()
                            isPlaying = true
                            if (playbackSpeed != 1.0f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                try {
                                    mp.playbackParams = mp.playbackParams.setSpeed(playbackSpeed)
                                } catch (_: Exception) {
                                }
                            }
                        }
                        setOnCompletionListener {
                            isPlaying = false
                            positionMs = durationMs
                            showControls = true
                        }
                        setOnErrorListener { _, _, _ ->
                            videoError = true
                            isPlaying = false
                            showControls = true
                            true
                        }
                        setVideoURI(uri)
                        videoViewRef = this
                    }
                },
                update = { vv -> videoViewRef = vv },
                modifier = Modifier.fillMaxSize().align(Alignment.Center),
            )

            // Fullscreen tap & double-tap gesture layer (YouTube: tap = toggle UI, double-tap left/right = -10s / +10s)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(item.pathOrUri) {
                        detectTapGestures(
                            onTap = {
                                showControls = !showControls
                                if (showControls) interactionNonce += 1L
                            },
                            onDoubleTap = { offset ->
                                if (offset.x < size.width / 2f) {
                                    seekBy(-10_000)
                                } else {
                                    seekBy(10_000)
                                }
                            },
                        )
                    },
            )

            // Double-tap -10s / +10s YouTube ripple indicator
            AnimatedVisibility(
                visible = seekBadgeText != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(if (seekBadgeLeft) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 36.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color.Black.copy(alpha = 0.68f))
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(
                            if (seekBadgeLeft) Icons.Default.Replay10 else Icons.Default.Forward10,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            seekBadgeText.orEmpty(),
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                        )
                    }
                }
            }

            // YouTube Controls Overlay (Auto-fading top bar + center controls + red bottom scrubber)
            AnimatedVisibility(
                visible = showControls,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.34f))) {
                    // Top YouTube Header Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Black.copy(alpha = 0.80f), Color.Transparent),
                                ),
                            )
                            .statusBarsPadding()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                item.fileName,
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (totalItems > 1) {
                                Text(
                                    "${itemIndex + 1} / $totalItems",
                                    color = Color.White.copy(alpha = 0.72f),
                                    fontSize = 11.sp,
                                )
                            }
                        }
                        // Speed Pill (0.5x .. 2x)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.White.copy(alpha = 0.16f))
                                .clickable {
                                    val nextIdx = (YOUTUBE_SPEEDS.indexOf(playbackSpeed) + 1) % YOUTUBE_SPEEDS.size
                                    applySpeed(YOUTUBE_SPEEDS[nextIdx])
                                    touchControls()
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            val speedLabel = if (playbackSpeed == 1.0f) "1x" else "${playbackSpeed}x"
                            Text(speedLabel, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        IconButton(onClick = onOpenExternal) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open externally", tint = Color.White)
                        }
                    }

                    // Center YouTube Playback Controls: Prev, -10s, Play/Pause, +10s, Next
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        if (onPrev != null) {
                            IconButton(
                                onClick = {
                                    onPrev()
                                    touchControls()
                                },
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.50f)),
                            ) {
                                Icon(Icons.Default.SkipPrevious, contentDescription = "Previous", tint = Color.White, modifier = Modifier.size(28.dp))
                            }
                        }

                        IconButton(
                            onClick = { seekBy(-10_000) },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.50f)),
                        ) {
                            Icon(Icons.Default.Replay10, contentDescription = "Rewind 10s", tint = Color.White, modifier = Modifier.size(30.dp))
                        }

                        IconButton(
                            onClick = {
                                val vv = videoViewRef ?: return@IconButton
                                if (vv.isPlaying) {
                                    vv.pause()
                                    isPlaying = false
                                } else {
                                    vv.start()
                                    isPlaying = true
                                }
                                touchControls()
                            },
                            modifier = Modifier
                                .size(66.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.62f)),
                        ) {
                            Icon(
                                if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = Color.White,
                                modifier = Modifier.size(40.dp),
                            )
                        }

                        IconButton(
                            onClick = { seekBy(10_000) },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.50f)),
                        ) {
                            Icon(Icons.Default.Forward10, contentDescription = "Forward 10s", tint = Color.White, modifier = Modifier.size(30.dp))
                        }

                        if (onNext != null) {
                            IconButton(
                                onClick = {
                                    onNext()
                                    touchControls()
                                },
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.50f)),
                            ) {
                                Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = Color.White, modifier = Modifier.size(28.dp))
                            }
                        }
                    }

                    // Bottom YouTube Red Scrubber & Fullscreen Bar
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.88f)),
                                ),
                            )
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${formatClockMs(positionMs.toLong())} / ${formatClockMs(durationMs.toLong())}",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Spacer(Modifier.weight(1f))
                            IconButton(
                                onClick = {
                                    isMuted = !isMuted
                                    val vol = if (isMuted) 0f else 1f
                                    try {
                                        mediaPlayerRef?.setVolume(vol, vol)
                                    } catch (_: Exception) {
                                    }
                                    touchControls()
                                },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                                    contentDescription = "Mute",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            IconButton(
                                onClick = {
                                    isLandscape = !isLandscape
                                    try {
                                        activity?.requestedOrientation = if (isLandscape) {
                                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                        } else {
                                            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                                        }
                                    } catch (_: Exception) {
                                    }
                                    touchControls()
                                },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    if (isLandscape) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                                    contentDescription = "Fullscreen",
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                        Slider(
                            value = if (durationMs > 0) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f,
                            onValueChange = { frac ->
                                val target = (frac * durationMs).toInt().coerceIn(0, durationMs.coerceAtLeast(1))
                                positionMs = target
                                videoViewRef?.seekTo(target)
                                touchControls()
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = YouTubeRed,
                                activeTrackColor = YouTubeRed,
                                inactiveTrackColor = Color.White.copy(alpha = 0.28f),
                            ),
                            modifier = Modifier.fillMaxWidth().height(28.dp),
                        )
                    }
                }
            }
        }
    }
}
