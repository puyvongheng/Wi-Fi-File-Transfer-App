package com.koyshare.app.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.koyshare.app.ui.components.TransferFolderBrowserDialog
import com.koyshare.app.ui.theme.KoyBlue
import com.koyshare.app.util.DiskStoredFile
import com.koyshare.app.util.MediaHelper
import com.koyshare.app.util.appStrings
import com.koyshare.core.model.FormatUtils
import com.koyshare.database.TransferEntity
import com.koyshare.database.TransferItemEntity

private sealed class ReceivedEntry(val key: String) {
    data class FolderTransfer(
        val transfer: TransferEntity,
        val displayTitle: String,
        val itemCount: Int,
        val totalSize: Long,
        val diskItems: List<TransferItemEntity> = emptyList(),
    ) : ReceivedEntry("folder:${transfer.transferId}")

    data class SingleFile(
        val entryKey: String,
        val fileName: String,
        val localPath: String,
        val fileSize: Long,
    ) : ReceivedEntry("file:$entryKey")
}

@Composable
fun FilesScreen(
    transfers: List<TransferEntity>,
    receivedItems: List<TransferItemEntity>,
    downloadLocation: String,
    isCustomFolder: Boolean,
    downloadTreeUri: String = "",
    onChangeFolder: () -> Unit,
    onResetFolder: () -> Unit,
    onOpenTransfer: (TransferEntity) -> Unit = {},
    onOpenMediaItem: (pathOrUri: String, fileName: String, isVideo: Boolean) -> Unit = { _, _, _ -> },
    onPause: (String) -> Unit = {},
    onResume: (String) -> Unit = {},
    onCancel: (String) -> Unit = {},
    onRetry: (String) -> Unit = {},
    onDeleteTransfer: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val strings = appStrings()
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("all") }
    var browsingDiskFolder by remember { mutableStateOf<Pair<String, List<TransferItemEntity>>?>(null) }
    val diskFiles by produceState<List<DiskStoredFile>>(
        initialValue = emptyList(),
        downloadLocation,
        downloadTreeUri,
        transfers.size,
    ) {
        value = MediaHelper.scanStoredKoyShareFiles(context, downloadTreeUri)
    }
    val activeTransfers = remember(transfers) {
        transfers.filter {
            it.status in setOf("queued", "connecting", "awaiting_approval", "transferring", "paused", "failed", "cancelled", "rejected")
        }
    }

    // Group received files by transfer so received folders/albums stay as ONE folder card
    // instead of splitting into dozens of individual flat files.
    val entries = remember(transfers, receivedItems, diskFiles) {
        val itemsByTransfer = receivedItems.groupBy { it.transferId }
        val completedIncoming = transfers.filter { it.direction == "incoming" && it.status == "completed" }
        val handledTransferIds = HashSet<String>(completedIncoming.size * 2)
        val seenPaths = HashSet<String>()
        val seenNameSize = HashSet<String>()
        val result = ArrayList<ReceivedEntry>(completedIncoming.size)

        for (tr in completedIncoming) {
            handledTransferIds.add(tr.transferId)
            val grouped = itemsByTransfer[tr.transferId].orEmpty()
            grouped.forEach { it ->
                if (it.localPath.isNotBlank()) seenPaths.add(it.localPath)
                val fn = it.relativePath.substringAfterLast('/')
                if (fn.isNotBlank()) seenNameSize.add("${fn.lowercase()}|${it.fileSize}")
            }
            if (tr.localRootPath.isNotBlank()) seenPaths.add(tr.localRootPath)
            if (tr.fileName.isNotBlank()) seenNameSize.add("${tr.fileName.lowercase()}|${tr.fileSize}")
            val isFolderOrMulti = tr.isFolder ||
                tr.itemCount > 1 ||
                grouped.size > 1 ||
                grouped.any { '/' in it.relativePath }
            if (isFolderOrMulti) {
                val topFolder = grouped.firstOrNull()?.relativePath?.substringBefore('/', "")?.ifBlank { null }
                val title = tr.fileName.ifBlank { topFolder ?: "Received Folder" }
                val count = maxOf(tr.itemCount, grouped.size, 1)
                val size = if (tr.fileSize > 0L) tr.fileSize else grouped.sumOf { it.fileSize }
                result.add(ReceivedEntry.FolderTransfer(tr, title, count, size))
            } else {
                val firstItem = grouped.firstOrNull()
                val localPath = tr.localRootPath.ifBlank { firstItem?.localPath.orEmpty() }
                val fileName = tr.fileName.ifBlank {
                    firstItem?.relativePath?.substringAfterLast('/')?.ifBlank { "file" } ?: "file"
                }
                val fileSize = if (tr.fileSize > 0L) tr.fileSize else (firstItem?.fileSize ?: 0L)
                if (localPath.isNotBlank()) {
                    result.add(ReceivedEntry.SingleFile(tr.transferId, fileName, localPath, fileSize))
                }
            }
        }

        // Fallback for any older completed receivedItems whose transfer row was cleared
        for ((tid, items) in itemsByTransfer) {
            if (tid in handledTransferIds || items.isEmpty()) continue
            val hasNested = items.size > 1 || items.any { '/' in it.relativePath }
            if (hasNested) {
                val topName = items.first().relativePath.substringBefore('/').ifBlank { "Received Folder" }
                val synthetic = TransferEntity(
                    transferId = tid,
                    fileName = topName,
                    fileSize = items.sumOf { it.fileSize },
                    transferredBytes = items.sumOf { it.transferredBytes },
                    progress = 100.0,
                    direction = "incoming",
                    status = "completed",
                    sourceDevice = "",
                    destinationDevice = "",
                    isFolder = true,
                    itemCount = items.size,
                    localRootPath = items.first().localPath,
                )
                result.add(ReceivedEntry.FolderTransfer(synthetic, topName, items.size, synthetic.fileSize))
            } else {
                val item = items.first()
                val name = item.relativePath.substringAfterLast('/').ifBlank { "file" }
                if (item.localPath.isNotBlank()) {
                    seenPaths.add(item.localPath)
                    seenNameSize.add("${name.lowercase()}|${item.fileSize}")
                    result.add(ReceivedEntry.SingleFile("${item.transferId}:${item.itemIndex}:${item.id}", name, item.localPath, item.fileSize))
                }
            }
        }

        // Recover old files from disk / MediaStore / SAF tree (survives app uninstall & reinstall)
        val recoveredDiskFolders = LinkedHashMap<String, MutableList<DiskStoredFile>>()
        for (df in diskFiles) {
            if (df.uriOrPath in seenPaths || "${df.fileName.lowercase()}|${df.sizeBytes}" in seenNameSize) continue
            if ('/' in df.relativePath) {
                val topDir = df.relativePath.substringBefore('/').ifBlank { "Recovered Folder" }
                recoveredDiskFolders.getOrPut(topDir) { ArrayList() }.add(df)
            } else {
                result.add(ReceivedEntry.SingleFile("disk:${df.uriOrPath}", df.fileName, df.uriOrPath, df.sizeBytes))
            }
        }
        for ((folderName, folderFiles) in recoveredDiskFolders) {
            val tid = "disk_folder:$folderName"
            val totalSize = folderFiles.sumOf { it.sizeBytes }
            val syntheticItems = folderFiles.mapIndexed { idx, df ->
                TransferItemEntity(
                    transferId = tid,
                    itemIndex = idx,
                    relativePath = df.relativePath,
                    fileSize = df.sizeBytes,
                    transferredBytes = df.sizeBytes,
                    status = "completed",
                    localPath = df.uriOrPath,
                )
            }
            val syntheticTr = TransferEntity(
                transferId = tid,
                fileName = folderName,
                fileSize = totalSize,
                transferredBytes = totalSize,
                progress = 100.0,
                direction = "incoming",
                status = "completed",
                sourceDevice = "",
                destinationDevice = "",
                isFolder = true,
                itemCount = folderFiles.size,
                localRootPath = folderFiles.first().uriOrPath,
                createdAt = folderFiles.maxOfOrNull { it.lastModifiedMs } ?: 0L,
            )
            result.add(ReceivedEntry.FolderTransfer(syntheticTr, folderName, folderFiles.size, totalSize, diskItems = syntheticItems))
        }
        result
    }

    val filteredEntries = remember(entries, searchQuery, selectedCategory) {
        val q = searchQuery.trim().lowercase()
        entries.filter { entry ->
            val name = when (entry) {
                is ReceivedEntry.FolderTransfer -> entry.displayTitle
                is ReceivedEntry.SingleFile -> entry.fileName
            }
            val matchesSearch = q.isEmpty() || name.lowercase().contains(q)
            val matchesCategory = when (selectedCategory) {
                "folders" -> entry is ReceivedEntry.FolderTransfer
                "photos" -> entry is ReceivedEntry.SingleFile && MediaHelper.isImageFile(entry.fileName)
                "videos" -> entry is ReceivedEntry.SingleFile && MediaHelper.isVideoFile(entry.fileName)
                "audio" -> entry is ReceivedEntry.SingleFile && MediaHelper.isAudioFile(entry.fileName)
                "apks" -> entry is ReceivedEntry.SingleFile && MediaHelper.isApkFile(entry.fileName)
                "docs" -> entry is ReceivedEntry.SingleFile &&
                    !MediaHelper.isImageFile(entry.fileName) &&
                    !MediaHelper.isVideoFile(entry.fileName) &&
                    !MediaHelper.isAudioFile(entry.fileName) &&
                    !MediaHelper.isApkFile(entry.fileName)
                else -> true
            }
            matchesSearch && matchesCategory
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(strings.receivedFiles, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    downloadLocation,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isCustomFolder) {
                TextButton(onClick = onResetFolder, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Text(strings.reset, fontSize = 12.sp)
                }
            }
            OutlinedButton(onClick = onChangeFolder, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                Text(strings.changeFolder, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text(strings.searchFiles) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(Icons.Default.Close, contentDescription = strings.close)
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))

        val filterOptions = listOf(
            "all" to strings.filterAll,
            "folders" to strings.filterFolders,
            "photos" to strings.filterPhotos,
            "videos" to strings.filterVideos,
            "audio" to strings.filterAudio,
            "apks" to strings.filterApks,
            "docs" to strings.filterDocs,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            filterOptions.forEach { (key, label) ->
                FilterChip(
                    selected = selectedCategory == key,
                    onClick = { selectedCategory = key },
                    label = { Text(label) },
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        if (!isCustomFolder) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onChangeFolder() },
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, KoyBlue.copy(alpha = 0.45f)),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, tint = KoyBlue, modifier = Modifier.size(22.dp))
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
            Spacer(Modifier.height(8.dp))
        }

        if (filteredEntries.isEmpty() && activeTransfers.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "${strings.noReceivedFiles}\n$downloadLocation",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (activeTransfers.isNotEmpty()) {
                    val failedItems = activeTransfers.filter { it.status in setOf("failed", "cancelled", "rejected") }
                    item(key = "hdr_active_transfers") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                strings.activeTransfers,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = KoyBlue,
                                modifier = Modifier.weight(1f),
                            )
                            if (failedItems.isNotEmpty()) {
                                TextButton(
                                    onClick = { failedItems.forEach { onDeleteTransfer(it.transferId) } },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                ) {
                                    Text(
                                        "Clear Failed (${failedItems.size})",
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                    }
                    items(activeTransfers, key = { "active:${it.transferId}" }) { tr ->
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        tr.fileName,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        tr.status.uppercase(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (tr.status in setOf("failed", "cancelled", "rejected")) MaterialTheme.colorScheme.error else KoyBlue,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                LinearProgressIndicator(
                                    progress = { (tr.progress.toFloat() / 100f).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                                    color = KoyBlue,
                                )
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        "${FormatUtils.formatBytes(tr.transferredBytes)} / ${FormatUtils.formatBytes(tr.fileSize)}" +
                                            if (tr.speed > 1.0) " • ${FormatUtils.formatSpeed(tr.speed)}" else "",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (tr.status in listOf("queued", "connecting", "transferring")) {
                                        TextButton(onClick = { onPause(tr.transferId) }) { Text("Pause") }
                                    } else if (tr.status == "paused") {
                                        TextButton(onClick = { onResume(tr.transferId) }) { Text("Resume") }
                                    } else if (tr.status in listOf("failed", "cancelled", "rejected")) {
                                        if (tr.direction == "outgoing") {
                                            TextButton(onClick = { onRetry(tr.transferId) }) { Text("Retry") }
                                        }
                                        TextButton(onClick = { onDeleteTransfer(tr.transferId) }) {
                                            Text("Delete", color = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                    if (tr.status !in listOf("failed", "cancelled", "completed", "rejected")) {
                                        TextButton(onClick = { onCancel(tr.transferId) }) {
                                            Text("Stop", color = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (filteredEntries.isNotEmpty()) {
                        item(key = "hdr_received_files") {
                            Text(
                                strings.receivedFiles.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp, top = 6.dp),
                            )
                        }
                    }
                }
                items(filteredEntries, key = { it.key }) { entry ->
                    when (entry) {
                        is ReceivedEntry.FolderTransfer -> {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (entry.diskItems.isNotEmpty()) {
                                            browsingDiskFolder = entry.displayTitle to entry.diskItems
                                        } else {
                                            onOpenTransfer(entry.transfer)
                                        }
                                    },
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(KoyBlue.copy(alpha = 0.2f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Folder,
                                            contentDescription = "Folder",
                                            tint = KoyBlue,
                                            modifier = Modifier.size(28.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            entry.displayTitle,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            "${entry.itemCount} items • ${FormatUtils.formatBytes(entry.totalSize)} • Tap to open folder",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }

                        is ReceivedEntry.SingleFile -> {
                            val fileName = entry.fileName
                            val ext = MediaHelper.extensionOf(fileName).uppercase().ifBlank { "FILE" }
                            val isVideo = MediaHelper.isVideoFile(fileName)
                            val isMedia = MediaHelper.isMediaFile(fileName)
                            val canThumb = isMedia || MediaHelper.isApkFile(fileName) || MediaHelper.isPdfFile(fileName)
                            val thumb by produceState<Bitmap?>(initialValue = null, entry.localPath, fileName) {
                                value = if (entry.localPath.isNotBlank() && canThumb) {
                                    MediaHelper.loadThumbnailBitmap(context, entry.localPath, fileName, 256)
                                } else {
                                    null
                                }
                            }

                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = entry.localPath.isNotBlank()) {
                                        if (isMedia) {
                                            onOpenMediaItem(entry.localPath, fileName, isVideo)
                                        } else {
                                            MediaHelper.openFileExternally(context, entry.localPath, fileName)
                                        }
                                    },
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (thumb != null) {
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(RoundedCornerShape(10.dp)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Image(
                                                bitmap = thumb!!.asImageBitmap(),
                                                contentDescription = fileName,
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
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                ext.take(4),
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(fileName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${FormatUtils.formatBytes(entry.fileSize)} • $ext • Tap to open",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    browsingDiskFolder?.let { (folderTitle, diskItems) ->
        TransferFolderBrowserDialog(
            transferTitle = folderTitle,
            items = diskItems,
            onPreviewImage = { pathOrUri, name -> onOpenMediaItem(pathOrUri, name, false) },
            onPreviewVideo = { pathOrUri, name -> onOpenMediaItem(pathOrUri, name, true) },
            onDismiss = { browsingDiskFolder = null },
        )
    }
}
