package com.koyshare.app.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.koyshare.app.ui.theme.KoyBlue
import com.koyshare.app.util.DeviceContactItem
import com.koyshare.app.util.DeviceMediaItem
import com.koyshare.app.util.InstalledAppItem
import com.koyshare.app.util.LocalStorageEntry
import com.koyshare.app.util.MediaHelper
import com.koyshare.app.util.appStrings
import com.koyshare.core.model.FormatUtils
import java.io.File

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

private fun hasAllFilesPermission(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
    }

private fun hasContactsPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.READ_CONTACTS,
    ) == PackageManager.PERMISSION_GRANTED

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachmentBottomSheet(
    onDismiss: () -> Unit,
    onSendUris: (List<Uri>) -> Unit,
    onSendFolderUri: (Uri) -> Unit,
    onSendText: (String) -> Unit,
    onPickFiles: () -> Unit,
    onPickFolder: () -> Unit,
    onPickAudio: () -> Unit,
    onPickSystemGallery: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val cs = MaterialTheme.colorScheme
    val s = appStrings()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var activeTab by remember { mutableStateOf("gallery") }
    var hasMediaPerm by remember { mutableStateOf(hasMediaReadPermission(context)) }
    var hasFilesPerm by remember { mutableStateOf(hasAllFilesPermission(context)) }
    var hasContactPerm by remember { mutableStateOf(hasContactsPermission(context)) }
    var permTick by remember { mutableStateOf(0) }

    // Gallery state
    var mediaItems by remember { mutableStateOf<List<DeviceMediaItem>>(emptyList()) }
    var selectedMediaUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }

    // In-app file/folder browser state
    val storageRoot = remember { Environment.getExternalStorageDirectory() }
    var currentDir by remember { mutableStateOf(storageRoot) }
    var storageEntries by remember { mutableStateOf<List<LocalStorageEntry>>(emptyList()) }
    var selectedFileUris by remember { mutableStateOf<List<Uri>>(emptyList()) }

    // Contacts state
    var contacts by remember { mutableStateOf<List<DeviceContactItem>>(emptyList()) }
    var contactQuery by remember { mutableStateOf("") }
    var selectedContacts by remember { mutableStateOf<List<DeviceContactItem>>(emptyList()) }

    // Apps / APK state
    var installedApps by remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }
    var appsLoading by remember { mutableStateOf(false) }
    var appQuery by remember { mutableStateOf("") }
    var selectedAppUris by remember { mutableStateOf<List<Uri>>(emptyList()) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMediaPerm = hasMediaReadPermission(context)
                hasFilesPerm = hasAllFilesPermission(context)
                hasContactPerm = hasContactsPermission(context)
                permTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val mediaPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasMediaPerm = hasMediaReadPermission(context)
        permTick++
    }

    val legacyFilesPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        hasFilesPerm = hasAllFilesPermission(context)
        permTick++
    }

    val contactsPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        hasContactPerm = hasContactsPermission(context)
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
        if (granted) launchCamera()
        else Toast.makeText(context, "Camera permission is required", Toast.LENGTH_SHORT).show()
    }

    fun requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                )
                context.startActivity(intent)
            } catch (_: Exception) {
                try {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                } catch (_: Exception) {
                    Toast.makeText(context, "Open Settings > Apps > KOY SHARE > Files access", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            legacyFilesPermLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    LaunchedEffect(hasMediaPerm, activeTab, permTick) {
        if (activeTab == "gallery") {
            mediaItems = if (hasMediaPerm) {
                MediaHelper.loadRecentDeviceMedia(context, videosOnly = false, limit = 120)
            } else {
                emptyList()
            }
        }
    }

    LaunchedEffect(hasFilesPerm, activeTab, currentDir, permTick) {
        if (activeTab == "file" || activeTab == "folder") {
            storageEntries = if (hasFilesPerm) {
                MediaHelper.listLocalStorageEntries(
                    dir = currentDir,
                    foldersOnly = activeTab == "folder",
                )
            } else {
                emptyList()
            }
        }
    }

    LaunchedEffect(hasContactPerm, activeTab, permTick) {
        if (activeTab == "contact") {
            contacts = if (hasContactPerm) {
                MediaHelper.loadDeviceContacts(context)
            } else {
                emptyList()
            }
        }
    }

    LaunchedEffect(activeTab, permTick) {
        if (activeTab == "apk") {
            appsLoading = true
            installedApps = MediaHelper.loadInstalledAppsAndApks(context)
            appsLoading = false
        }
    }

    val selectionCount = when (activeTab) {
        "gallery" -> selectedMediaUris.size
        "file" -> selectedFileUris.size
        "contact" -> selectedContacts.size
        "apk" -> selectedAppUris.size
        else -> 0
    }

    val filteredApps = remember(installedApps, appQuery) {
        val q = appQuery.trim()
        if (q.isEmpty()) installedApps
        else installedApps.filter {
            it.label.contains(q, ignoreCase = true) || it.subtitle.contains(q, ignoreCase = true)
        }
    }

    val quickFolders = remember(storageRoot) {
        listOf(
            "Download" to File(storageRoot, "Download"),
            "DCIM" to File(storageRoot, "DCIM"),
            "Documents" to File(storageRoot, "Documents"),
            "Pictures" to File(storageRoot, "Pictures"),
            "Music" to File(storageRoot, "Music"),
        ).filter { it.second.exists() && it.second.isDirectory }
    }

    val filteredContacts = remember(contacts, contactQuery) {
        val q = contactQuery.trim()
        if (q.isEmpty()) contacts
        else contacts.filter {
            it.name.contains(q, ignoreCase = true) || it.phone.contains(q, ignoreCase = true)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = cs.surfaceContainerLow,
    ) {
        // Fixed comfortable sheet height so the bottom tab bar is ALWAYS visible without swiping up
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.68f)
                .navigationBarsPadding(),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when (activeTab) {
                    "apk" -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            OutlinedTextField(
                                value = appQuery,
                                onValueChange = { appQuery = it },
                                placeholder = {
                                    Text(
                                        if (s.langCode == "km") "ស្វែងរកកម្មវិធី ឬ APK..." else "Search apps or APKs...",
                                    )
                                },
                                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                            when {
                                appsLoading -> Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        if (s.langCode == "km") "កំពុងទាញយកកម្មវិធី..." else "Loading apps & APKs...",
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                                filteredApps.isEmpty() -> Box(
                                    modifier = Modifier.fillMaxSize().padding(24.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        if (s.langCode == "km") "រកមិនឃើញកម្មវិធី ឬ APK ទេ" else "No apps or APKs found.",
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                                else -> LazyColumn(
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    items(filteredApps, key = { it.id }) { app ->
                                        val uri = remember(app.apkPath) { Uri.fromFile(File(app.apkPath)) }
                                        val isSelected = selectedAppUris.contains(uri)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(if (isSelected) cs.primary.copy(alpha = 0.12f) else Color.Transparent)
                                                .clickable {
                                                    selectedAppUris = if (isSelected) {
                                                        selectedAppUris - uri
                                                    } else {
                                                        selectedAppUris + uri
                                                    }
                                                }
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            if (app.icon != null) {
                                                Image(
                                                    bitmap = app.icon.asImageBitmap(),
                                                    contentDescription = app.label,
                                                    modifier = Modifier
                                                        .size(40.dp)
                                                        .clip(RoundedCornerShape(10.dp)),
                                                )
                                            } else {
                                                Box(
                                                    modifier = Modifier
                                                        .size(40.dp)
                                                        .clip(RoundedCornerShape(10.dp))
                                                        .background(cs.primaryContainer),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Icon(
                                                        Icons.Default.Android,
                                                        contentDescription = null,
                                                        tint = cs.onPrimaryContainer,
                                                        modifier = Modifier.size(22.dp),
                                                    )
                                                }
                                            }
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = app.label,
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontSize = 14.sp,
                                                    color = cs.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = "${FormatUtils.formatBytes(app.sizeBytes)} • ${app.subtitle}",
                                                    fontSize = 11.sp,
                                                    color = cs.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .size(24.dp)
                                                    .clip(CircleShape)
                                                    .background(if (isSelected) KoyBlue else Color.Transparent)
                                                    .border(
                                                        2.dp,
                                                        if (isSelected) KoyBlue else cs.outline,
                                                        CircleShape,
                                                    ),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                if (isSelected) {
                                                    Icon(
                                                        Icons.Default.Check,
                                                        contentDescription = null,
                                                        tint = Color.White,
                                                        modifier = Modifier.size(15.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    "gallery" -> {
                        when {
                            !hasMediaPerm -> PermissionPromptCard(
                                icon = Icons.Default.PhotoLibrary,
                                title = s.allowGalleryAccess,
                                subtitle = "Preview recent photos & videos right here without leaving chat.",
                                primaryLabel = s.allowGalleryAccess,
                                onPrimary = { mediaPermLauncher.launch(requiredMediaPermissions()) },
                                secondaryLabel = s.openSystemGallery,
                                onSecondary = {
                                    onDismiss()
                                    onPickSystemGallery()
                                },
                            )
                            mediaItems.isEmpty() -> Column(
                                modifier = Modifier.fillMaxSize().padding(24.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text("No recent photos or videos found.", color = cs.onSurfaceVariant)
                                Spacer(Modifier.height(10.dp))
                                OutlinedButton(onClick = { onDismiss(); onPickSystemGallery() }) {
                                    Text(s.openSystemGallery)
                                }
                            }
                            else -> LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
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
                                                if (granted) launchCamera()
                                                else cameraPermLauncher.launch(Manifest.permission.CAMERA)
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
                                items(mediaItems, key = { it.uri.toString() }) { item ->
                                    val selIndex = selectedMediaUris.indexOf(item.uri)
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
                                                if (isSelected) Modifier.border(2.dp, KoyBlue, RoundedCornerShape(8.dp))
                                                else Modifier,
                                            )
                                            .clickable {
                                                selectedMediaUris = if (isSelected) {
                                                    selectedMediaUris.filterNot { it == item.uri }
                                                } else {
                                                    selectedMediaUris + item.uri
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

                    "file", "folder" -> {
                        val isFolderMode = activeTab == "folder"
                        if (!hasFilesPerm) {
                            PermissionPromptCard(
                                icon = if (isFolderMode) Icons.Default.FolderOpen else Icons.Default.Description,
                                title = s.allowAllFilesAccess,
                                subtitle = "Browse & send files or entire folders right inside the app without opening an external file manager.",
                                primaryLabel = s.allowAllFilesAccess,
                                onPrimary = { requestAllFilesAccess() },
                                secondaryLabel = if (isFolderMode) "Open System Folder Picker" else "Open System File Picker",
                                onSecondary = {
                                    onDismiss()
                                    if (isFolderMode) onPickFolder() else onPickFiles()
                                },
                                onRefresh = {
                                    hasFilesPerm = hasAllFilesPermission(context)
                                    permTick++
                                },
                            )
                        } else {
                            Column(modifier = Modifier.fillMaxSize()) {
                                // Current path & Up/Send bar
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    val canGoUp = currentDir.absolutePath != storageRoot.absolutePath && currentDir.parentFile != null
                                    if (canGoUp) {
                                        IconButton(
                                            onClick = { currentDir.parentFile?.let { currentDir = it } },
                                            modifier = Modifier.size(34.dp),
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Up", tint = cs.onSurface)
                                        }
                                    }
                                    Icon(
                                        imageVector = Icons.Default.Folder,
                                        contentDescription = null,
                                        tint = cs.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Text(
                                        text = if (currentDir.absolutePath == storageRoot.absolutePath) "Internal Storage" else currentDir.name,
                                        color = cs.onSurface,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (canGoUp) {
                                        TextButton(
                                            onClick = {
                                                onSendFolderUri(Uri.fromFile(currentDir))
                                                onDismiss()
                                            },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        ) {
                                            Text(s.sendFolder, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    TextButton(
                                        onClick = {
                                            onDismiss()
                                            if (isFolderMode) onPickFolder() else onPickFiles()
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Text("System", fontSize = 12.sp, color = cs.onSurfaceVariant)
                                    }
                                }

                                // Quick shortcut chips
                                if (quickFolders.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState())
                                            .padding(horizontal = 10.dp, vertical = 2.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        quickFolders.forEach { (label, dir) ->
                                            FilterChip(
                                                selected = currentDir.absolutePath == dir.absolutePath,
                                                onClick = { currentDir = dir },
                                                label = { Text(label, fontSize = 12.sp) },
                                            )
                                        }
                                    }
                                }

                                if (storageEntries.isEmpty()) {
                                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text(
                                            if (isFolderMode) "No subfolders here." else "This folder is empty.",
                                            color = cs.onSurfaceVariant,
                                        )
                                    }
                                } else {
                                    LazyColumn(
                                        modifier = Modifier.fillMaxSize(),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        items(storageEntries, key = { it.file.absolutePath }) { entry ->
                                            val fileUri = Uri.fromFile(entry.file)
                                            val isSelected = !entry.isDirectory && fileUri in selectedFileUris
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = if (isSelected) cs.primary.copy(alpha = 0.14f) else Color.Transparent,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        if (entry.isDirectory) {
                                                            currentDir = entry.file
                                                        } else {
                                                            selectedFileUris = if (isSelected) {
                                                                selectedFileUris.filterNot { it == fileUri }
                                                            } else {
                                                                selectedFileUris + fileUri
                                                            }
                                                        }
                                                    },
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 10.dp, vertical = 9.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                ) {
                                                    Surface(
                                                        shape = RoundedCornerShape(10.dp),
                                                        color = if (entry.isDirectory) cs.primaryContainer else cs.surfaceContainerHigh,
                                                        modifier = Modifier.size(40.dp),
                                                    ) {
                                                        Box(contentAlignment = Alignment.Center) {
                                                            Icon(
                                                                imageVector = if (entry.isDirectory) Icons.Default.Folder else Icons.Default.Description,
                                                                contentDescription = null,
                                                                tint = if (entry.isDirectory) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                                                modifier = Modifier.size(22.dp),
                                                            )
                                                        }
                                                    }
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            text = entry.name,
                                                            color = cs.onSurface,
                                                            fontSize = 14.sp,
                                                            fontWeight = FontWeight.Medium,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        Text(
                                                            text = if (entry.isDirectory) "${entry.childCount} item(s)" else FormatUtils.formatBytes(entry.sizeBytes),
                                                            color = cs.onSurfaceVariant,
                                                            fontSize = 11.sp,
                                                        )
                                                    }
                                                    if (entry.isDirectory) {
                                                        FilledSendFolderButton(
                                                            label = if (isFolderMode) s.sendFolder else "Send",
                                                            onClick = {
                                                                onSendFolderUri(Uri.fromFile(entry.file))
                                                                onDismiss()
                                                            },
                                                        )
                                                    } else {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(22.dp)
                                                                .clip(CircleShape)
                                                                .background(if (isSelected) KoyBlue else Color.Transparent)
                                                                .border(
                                                                    width = 1.5.dp,
                                                                    color = if (isSelected) KoyBlue else cs.outline,
                                                                    shape = CircleShape,
                                                                ),
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            if (isSelected) {
                                                                Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    "contact" -> {
                        if (!hasContactPerm) {
                            PermissionPromptCard(
                                icon = Icons.Default.Person,
                                title = s.allowContactsAccess,
                                subtitle = "Pick a contact to share their name & phone number in chat.",
                                primaryLabel = s.allowContactsAccess,
                                onPrimary = { contactsPermLauncher.launch(Manifest.permission.READ_CONTACTS) },
                                secondaryLabel = null,
                                onSecondary = null,
                            )
                        } else {
                            Column(modifier = Modifier.fillMaxSize()) {
                                OutlinedTextField(
                                    value = contactQuery,
                                    onValueChange = { contactQuery = it },
                                    placeholder = { Text(s.searchContacts, fontSize = 13.sp) },
                                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(22.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                                if (filteredContacts.isEmpty()) {
                                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text("No contacts found.", color = cs.onSurfaceVariant)
                                    }
                                } else {
                                    LazyColumn(
                                        modifier = Modifier.fillMaxSize(),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        items(filteredContacts, key = { it.id }) { contact ->
                                            val isSelected = selectedContacts.any { it.id == contact.id }
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = if (isSelected) cs.primary.copy(alpha = 0.14f) else Color.Transparent,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        selectedContacts = if (isSelected) {
                                                            selectedContacts.filterNot { it.id == contact.id }
                                                        } else {
                                                            selectedContacts + contact
                                                        }
                                                    },
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 10.dp, vertical = 9.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                ) {
                                                    Surface(
                                                        shape = CircleShape,
                                                        color = cs.primaryContainer,
                                                        modifier = Modifier.size(40.dp),
                                                    ) {
                                                        Box(contentAlignment = Alignment.Center) {
                                                            Text(
                                                                text = contact.name.firstOrNull()?.uppercase() ?: "?",
                                                                color = cs.onPrimaryContainer,
                                                                fontWeight = FontWeight.Bold,
                                                                fontSize = 16.sp,
                                                            )
                                                        }
                                                    }
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            text = contact.name,
                                                            color = cs.onSurface,
                                                            fontSize = 14.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        Text(
                                                            text = contact.phone,
                                                            color = cs.onSurfaceVariant,
                                                            fontSize = 12.sp,
                                                            maxLines = 1,
                                                        )
                                                    }
                                                    Box(
                                                        modifier = Modifier
                                                            .size(22.dp)
                                                            .clip(CircleShape)
                                                            .background(if (isSelected) KoyBlue else Color.Transparent)
                                                            .border(
                                                                width = 1.5.dp,
                                                                color = if (isSelected) KoyBlue else cs.outline,
                                                                shape = CircleShape,
                                                            ),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        if (isSelected) {
                                                            Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Always-visible pinned bottom action bar (no swiping up required)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (selectionCount > 0) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(
                            onClick = {
                                when (activeTab) {
                                    "gallery" -> selectedMediaUris = emptyList()
                                    "file" -> selectedFileUris = emptyList()
                                    "contact" -> selectedContacts = emptyList()
                                    "apk" -> selectedAppUris = emptyList()
                                }
                            },
                        ) {
                            Text("Clear")
                        }
                        Button(
                            onClick = {
                                when (activeTab) {
                                    "gallery" -> onSendUris(selectedMediaUris)
                                    "file" -> onSendUris(selectedFileUris)
                                    "apk" -> onSendUris(selectedAppUris)
                                    "contact" -> {
                                        val body = selectedContacts.joinToString("\n\n") { c ->
                                            "👤 ${c.name}\n📞 ${c.phone}"
                                        }
                                        onSendText(body)
                                    }
                                }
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
                                text = "Send $selectionCount",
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
                                icon = Icons.Default.Description,
                                label = s.attachFile,
                                selected = activeTab == "file",
                                onClick = { activeTab = "file" },
                                modifier = Modifier.weight(1f),
                            )
                            AttachBarItem(
                                icon = Icons.Default.FolderOpen,
                                label = s.attachFolder,
                                selected = activeTab == "folder",
                                onClick = { activeTab = "folder" },
                                modifier = Modifier.weight(1f),
                            )
                            AttachBarItem(
                                icon = Icons.Default.Android,
                                label = s.attachApk,
                                selected = activeTab == "apk",
                                onClick = { activeTab = "apk" },
                                modifier = Modifier.weight(1f),
                            )
                            AttachBarItem(
                                icon = Icons.Default.Person,
                                label = s.attachContact,
                                selected = activeTab == "contact",
                                onClick = { activeTab = "contact" },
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
private fun PermissionPromptCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String?,
    onSecondary: (() -> Unit)?,
    onRefresh: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = cs.primaryContainer,
            modifier = Modifier.size(56.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = cs.onPrimaryContainer,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = cs.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onPrimary,
                colors = ButtonDefaults.buttonColors(containerColor = KoyBlue),
            ) {
                Text(primaryLabel)
            }
            if (onRefresh != null) {
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = cs.onSurfaceVariant)
                }
            }
        }
        if (secondaryLabel != null && onSecondary != null) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onSecondary) {
                Text(secondaryLabel)
            }
        }
    }
}

@Composable
private fun FilledSendFolderButton(label: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = KoyBlue,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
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
            .padding(vertical = 8.dp, horizontal = 2.dp),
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
