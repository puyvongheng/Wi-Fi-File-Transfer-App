package com.koyshare.app.ui.components

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.koyshare.app.ui.theme.KoyBlue
import com.koyshare.app.util.DeviceMediaItem
import com.koyshare.app.util.MediaHelper
import com.koyshare.app.util.appStrings

private fun hasMediaReadPermission(context: Context): Boolean {
    fun granted(perm: String) =
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    return when {
        Build.VERSION.SDK_INT >= 34 ->
            granted(Manifest.permission.READ_MEDIA_IMAGES) ||
                granted(Manifest.permission.READ_MEDIA_VIDEO) ||
                granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 ->
            granted(Manifest.permission.READ_MEDIA_IMAGES) ||
                granted(Manifest.permission.READ_MEDIA_VIDEO)
        else -> granted(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
}

private fun requiredMediaPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    Build.VERSION.SDK_INT >= 33 -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
    )
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachmentBottomSheet(
    onDismiss: () -> Unit,
    onSendUris: (List<Uri>) -> Unit,
    onPickFiles: () -> Unit,
    onPickFolder: () -> Unit,
    onPickAudio: () -> Unit,
    onPickSystemGallery: () -> Unit,
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val s = appStrings()

    var activeTab by remember { mutableStateOf("gallery") }
    var hasMediaPerm by remember { mutableStateOf(hasMediaReadPermission(context)) }
    var permTick by remember { mutableStateOf(0) }
    var mediaItems by remember { mutableStateOf<List<DeviceMediaItem>>(emptyList()) }
    var selectedUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }

    val mediaPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasMediaPerm = hasMediaReadPermission(context)
        permTick++
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture(),
    ) { success ->
        val uri = pendingCameraUri
        pendingCameraUri = null
        if (success && uri != null) {
            onSendUris(listOf(uri))
            onDismiss()
        }
    }

    fun launchCamera() {
        val uri = try {
            MediaHelper.createCameraPhotoUri(context)
        } catch (_: Exception) {
            Toast.makeText(context, "Unable to open camera", Toast.LENGTH_SHORT).show()
            return
        }
        pendingCameraUri = uri
        takePictureLauncher.launch(uri)
    }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            launchCamera()
        } else {
            Toast.makeText(context, "Camera permission is required", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(hasMediaPerm, activeTab, permTick) {
        mediaItems = if (hasMediaPerm) {
            MediaHelper.loadRecentDeviceMedia(
                context = context,
                videosOnly = activeTab == "video",
                limit = 120,
            )
        } else {
            emptyList()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = cs.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 260.dp, max = 420.dp),
            ) {
                when {
                    !hasMediaPerm -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = cs.primaryContainer,
                                modifier = Modifier.size(56.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.PhotoLibrary,
                                        contentDescription = null,
                                        tint = cs.onPrimaryContainer,
                                        modifier = Modifier.size(28.dp),
                                    )
                                }
                            }
                            Text(
                                text = s.allowGalleryAccess,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = cs.onSurface,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = "Preview recent photos & videos directly here, or browse with the system picker.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Button(
                                    onClick = { mediaPermLauncher.launch(requiredMediaPermissions()) },
                                    colors = ButtonDefaults.buttonColors(containerColor = KoyBlue),
                                ) {
                                    Text(s.allowGalleryAccess)
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    onDismiss()
                                    onPickSystemGallery()
                                },
                            ) {
                                Text(s.openSystemGallery)
                            }
                        }
                    }

                    mediaItems.isEmpty() -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = if (activeTab == "video") "No recent videos found." else "No recent photos or videos found.",
                                color = cs.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            OutlinedButton(
                                onClick = {
                                    onDismiss()
                                    onPickSystemGallery()
                                },
                            ) {
                                Text(s.openSystemGallery)
                            }
                        }
                    }

                    else -> {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(3),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (activeTab == "gallery") {
                                item(key = "camera_tile") {
                                    Box(
                                        modifier = Modifier
                                            .aspectRatio(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(cs.surfaceContainerHighest)
                                            .clickable {
                                                val granted = ContextCompat.checkSelfPermission(
                                                    context,
                                                    Manifest.permission.CAMERA,
                                                ) == PackageManager.PERMISSION_GRANTED
                                                if (granted) {
                                                    launchCamera()
                                                } else {
                                                    cameraPermLauncher.launch(Manifest.permission.CAMERA)
                                                }
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Icon(
                                                imageVector = Icons.Default.CameraAlt,
                                                contentDescription = s.attachCamera,
                                                tint = cs.onSurface,
                                                modifier = Modifier.size(30.dp),
                                            )
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                text = s.attachCamera,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = cs.onSurface,
                                            )
                                        }
                                    }
                                }
                            }

                            items(mediaItems, key = { it.uri.toString() }) { item ->
                                val selIndex = selectedUris.indexOf(item.uri)
                                val isSelected = selIndex >= 0
                                val thumb by produceState<Bitmap?>(initialValue = null, item.uri) {
                                    value = MediaHelper.loadThumbnailBitmap(
                                        context = context,
                                        localPathOrUri = item.uri.toString(),
                                        fileName = if (item.isVideo) "vid.mp4" else "img.jpg",
                                        maxDimPx = 320,
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .aspectRatio(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(cs.surfaceContainerHigh)
                                        .then(
                                            if (isSelected) {
                                                Modifier.border(2.dp, KoyBlue, RoundedCornerShape(8.dp))
                                            } else {
                                                Modifier
                                            },
                                        )
                                        .clickable {
                                            selectedUris = if (isSelected) {
                                                selectedUris.filterNot { it == item.uri }
                                            } else {
                                                selectedUris + item.uri
                                            }
                                        },
                                ) {
                                    if (thumb != null) {
                                        Image(
                                            bitmap = thumb!!.asImageBitmap(),
                                            contentDescription = item.displayName,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                    if (isSelected) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(KoyBlue.copy(alpha = 0.16f)),
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(6.dp)
                                            .size(24.dp)
                                            .clip(CircleShape)
                                            .background(if (isSelected) KoyBlue else Color.Black.copy(alpha = 0.38f))
                                            .border(1.5.dp, Color.White, CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (isSelected) {
                                            Text(
                                                text = "${selIndex + 1}",
                                                color = Color.White,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                    }
                                    if (item.isVideo && item.durationMs > 0L) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.BottomStart)
                                                .padding(6.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(Color.Black.copy(alpha = 0.62f))
                                                .padding(horizontal = 6.dp, vertical = 2.dp),
                                        ) {
                                            Text(
                                                text = MediaHelper.formatVideoDuration(item.durationMs),
                                                color = Color.White,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (selectedUris.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(onClick = { selectedUris = emptyList() }) {
                            Text("Clear")
                        }
                        Button(
                            onClick = {
                                onSendUris(selectedUris)
                                onDismiss()
                            },
                            shape = RoundedCornerShape(24.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = KoyBlue,
                                contentColor = Color.White,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Send ${selectedUris.size}",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                            )
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(28.dp),
                        color = cs.surfaceContainerHigh,
                        tonalElevation = 4.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AttachBarItem(
                                icon = Icons.Default.PhotoLibrary,
                                label = s.attachGallery,
                                selected = activeTab == "gallery",
                                onClick = { activeTab = "gallery" },
                                modifier = Modifier.weight(1f),
                            )
                            AttachBarItem(
                                icon = Icons.Default.Videocam,
                                label = s.attachVideo,
                                selected = activeTab == "video",
                                onClick = { activeTab = "video" },
                                modifier = Modifier.weight(1f),
                            )
                            AttachBarItem(
                                icon = Icons.Default.Description,
                                label = s.attachFile,
                                selected = false,
                                onClick = {
                                    onDismiss()
                                    onPickFiles()
                                },
                                modifier = Modifier.weight(1f),
                            )
                            AttachBarItem(
                                icon = Icons.Default.FolderOpen,
                                label = s.attachFolder,
                                selected = false,
                                onClick = {
                                    onDismiss()
                                    onPickFolder()
                                },
                                modifier = Modifier.weight(1f),
                            )
                            AttachBarItem(
                                icon = Icons.Default.AudioFile,
                                label = s.attachAudio,
                                selected = false,
                                onClick = {
                                    onDismiss()
                                    onPickAudio()
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachBarItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val fg = if (selected) cs.primary else cs.onSurfaceVariant
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(if (selected) cs.primary.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = fg,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = label,
            color = fg,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
