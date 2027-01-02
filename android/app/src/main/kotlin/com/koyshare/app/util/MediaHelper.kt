package com.koyshare.app.util

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.ContactsContract
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import android.util.LruCache
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Represents a real file discovered on device storage (MediaStore, SAF tree, or Download/KOY SHARE)
 * so previously received files remain visible even after uninstall/reinstall.
 */
data class DiskStoredFile(
    val uriOrPath: String,
    val relativePath: String,
    val fileName: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

data class DeviceMediaItem(
    val uri: Uri,
    val displayName: String,
    val isVideo: Boolean,
    val durationMs: Long,
    val dateAddedSec: Long,
)

data class DeviceContactItem(
    val id: String,
    val name: String,
    val phone: String,
)

data class InstalledAppItem(
    val id: String,
    val label: String,
    val subtitle: String,
    val apkPath: String,
    val sizeBytes: Long,
    val icon: Bitmap?,
    val isStandaloneApk: Boolean,
)

data class LocalStorageEntry(
    val file: File,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val childCount: Int,
)

/**
 * Helpers for image/PDF thumbnail generation, file opening via FileProvider, and timestamps.
 */
object MediaHelper {
    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
    private val VIDEO_EXTS = setOf("mp4", "mkv", "mov", "avi", "webm", "m4v", "3gp")
    private val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "wma", "amr")
    private const val OPEN_CACHE_DIR = "open_cache"
    private const val OPEN_CACHE_MAX_FILES = 8
    private const val OPEN_CACHE_MAX_BYTES = 300L * 1024L * 1024L
    private const val STREAM_BUFFER_BYTES = 64 * 1024
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val thumbCache = object : LruCache<String, Bitmap>(20 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val timeFormatTl = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("h:mm a", Locale.US)
    }
    private val dateChipFormatTl = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("MMMM d", Locale.US)
    }
    private val videoDurationCache = ConcurrentHashMap<String, Long>()

    fun extensionOf(name: String): String =
        name.substringAfterLast('.', "").lowercase(Locale.US)

    fun isImageFile(name: String): Boolean = extensionOf(name) in IMAGE_EXTS
    fun isGifFile(name: String): Boolean = extensionOf(name) == "gif"
    fun isApkFile(name: String): Boolean = extensionOf(name) == "apk"
    fun isPdfFile(name: String): Boolean = extensionOf(name) == "pdf"
    fun isVideoFile(name: String): Boolean = extensionOf(name) in VIDEO_EXTS
    fun isMediaFile(name: String): Boolean = isImageFile(name) || isVideoFile(name)
    fun isAudioFile(name: String): Boolean = extensionOf(name) in AUDIO_EXTS

    fun formatVideoDuration(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        val h = sec / 3600L
        val m = (sec % 3600L) / 60L
        val s = sec % 60L
        return if (h > 0L) "%d:%02d:%02d".format(Locale.US, h, m, s)
        else "%d:%02d".format(Locale.US, m, s)
    }
    fun isVoiceNoteFile(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return (lower.startsWith("voice_") && isAudioFile(name)) || extensionOf(name) == "amr"
    }

    fun formatAudioClock(ms: Int): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        return "%02d:%02d".format(Locale.US, totalSec / 60, totalSec % 60)
    }

    /**
     * Extracts embedded ID3 / MP3 / M4A / FLAC album cover art using MediaMetadataRetriever.
     */
    suspend fun loadAudioCoverArt(
        context: Context,
        localPathOrUri: String,
        maxDim: Int = 256,
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (localPathOrUri.isBlank()) return@withContext null
        val key = "audiocover:$localPathOrUri:$maxDim"
        thumbCache.get(key)?.let { return@withContext it }
        val retriever = MediaMetadataRetriever()
        try {
            val uri = resolveViewUri(context, localPathOrUri) ?: return@withContext null
            retriever.setDataSource(context, uri)
            val art = retriever.embeddedPicture ?: return@withContext null
            if (art.isEmpty()) return@withContext null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(art, 0, art.size, bounds)
            var sample = 1
            while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeByteArray(art, 0, art.size, opts) ?: return@withContext null
            thumbCache.put(key, bmp)
            bmp
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    fun formatTime(epochMs: Long): String {
        if (epochMs <= 0L) return ""
        return timeFormatTl.get()?.format(Date(epochMs)).orEmpty()
    }

    fun formatDateChip(epochMs: Long): String {
        if (epochMs <= 0L) return ""
        return dateChipFormatTl.get()?.format(Date(epochMs)).orEmpty()
    }

    fun guessMimeType(name: String): String {
        val ext = extensionOf(name)
        when (ext) {
            "apk" -> return "application/vnd.android.package-archive"
            "pdf" -> return "application/pdf"
            "zip" -> return "application/zip"
            "rar" -> return "application/vnd.rar"
            "7z" -> return "application/x-7z-compressed"
            "doc" -> return "application/msword"
            "docx" -> return "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xls" -> return "application/vnd.ms-excel"
            "xlsx" -> return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "ppt" -> return "application/vnd.ms-powerpoint"
            "pptx" -> return "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "txt" -> return "text/plain"
            "csv" -> return "text/csv"
            "json" -> return "application/json"
            "mp4" -> return "video/mp4"
            "mkv" -> return "video/x-matroska"
            "mp3" -> return "audio/mpeg"
            "m4a" -> return "audio/mp4"
            "wav" -> return "audio/wav"
        }
        if (ext.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        }
        return when {
            isImageFile(name) -> "image/*"
            isVideoFile(name) -> "video/*"
            isAudioFile(name) -> "audio/*"
            else -> "*/*"
        }
    }

    fun resolveViewUri(context: Context, localPathOrUri: String): Uri? {
        if (localPathOrUri.isBlank()) return null
        return try {
            when {
                localPathOrUri.startsWith("content://") -> Uri.parse(localPathOrUri)
                localPathOrUri.startsWith("file://") -> {
                    val path = Uri.parse(localPathOrUri).path ?: return null
                    val file = File(path)
                    if (!file.exists() || !file.isFile) return null
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                }
                else -> {
                    val file = File(localPathOrUri)
                    if (!file.exists() || !file.isFile) return null
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun isOwnFileProviderUri(context: Context, uri: Uri): Boolean =
        uri.scheme == "content" && uri.authority == "${context.packageName}.fileprovider"

    private fun sha256Prefix8(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(4).joinToString("") { "%02x".format(it) }
    }

    private fun sanitizeCacheFileName(fileName: String): String {
        val base = fileName.substringAfterLast('/').substringAfterLast('\\').ifBlank { "file" }
        val cleaned = base.replace(Regex("[^A-Za-z0-9._\\- ]"), "_").trim()
        return cleaned.ifBlank { "file" }.take(120)
    }

    private fun pruneOpenCache(cacheDir: File, keepFile: File? = null) {
        val entries = cacheDir.listFiles()?.filter { it.isFile && it != keepFile }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        var totalBytes = keepFile?.takeIf { it.exists() }?.length() ?: 0L
        var keptCount = if (keepFile != null && keepFile.exists()) 1 else 0
        for (file in entries) {
            totalBytes += file.length()
            keptCount += 1
            if (keptCount > OPEN_CACHE_MAX_FILES || totalBytes > OPEN_CACHE_MAX_BYTES) {
                file.delete()
            }
        }
    }

    private fun stageToFileProviderUri(context: Context, sourceUri: Uri, fileName: String): Uri? {
        return try {
            val cacheDir = File(context.cacheDir, OPEN_CACHE_DIR).apply { mkdirs() }
            val safeName = sanitizeCacheFileName(fileName)
            val target = File(cacheDir, "${sha256Prefix8(sourceUri.toString())}_$safeName")
            if (target.exists() && target.length() > 0L) {
                target.setLastModified(System.currentTimeMillis())
                return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
            }
            val tmp = File(cacheDir, "${target.name}.tmp")
            val input = context.contentResolver.openInputStream(sourceUri) ?: return null
            input.use { stream ->
                FileOutputStream(tmp).use { out ->
                    val buffer = ByteArray(STREAM_BUFFER_BYTES)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                    out.fd.sync()
                }
            }
            if (tmp.length() <= 0L) {
                tmp.delete()
                return null
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            pruneOpenCache(cacheDir, keepFile = target)
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
        } catch (_: Exception) {
            null
        }
    }

    private fun buildViewIntent(uri: Uri, mimeType: String, fileName: String, useChooser: Boolean): Intent {
        val base = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            clipData = ClipData.newRawUri(fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (useChooser) {
            Intent.createChooser(base, "Open $fileName").apply {
                clipData = ClipData.newRawUri(fileName, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            base
        }
    }

    fun openFileExternally(context: Context, localPathOrUri: String, fileName: String) {
        val appContext = context.applicationContext
        val rawUri = resolveViewUri(appContext, localPathOrUri)
        if (rawUri == null) {
            Toast.makeText(appContext, "File not available on this device", Toast.LENGTH_SHORT).show()
            return
        }

        val isApk = extensionOf(fileName) == "apk"
        if (isApk) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !appContext.packageManager.canRequestPackageInstalls()) {
                Toast.makeText(
                    appContext,
                    "Allow 'Install unknown apps' for KOY SHARE, then tap the APK again",
                    Toast.LENGTH_LONG,
                ).show()
                try {
                    val settingsIntent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${appContext.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    appContext.startActivity(settingsIntent)
                } catch (_: Exception) {
                    Toast.makeText(appContext, "Enable 'Install unknown apps' in Android Settings", Toast.LENGTH_LONG).show()
                }
                return
            }

            ioScope.launch {
                val apkUri = if (isOwnFileProviderUri(appContext, rawUri)) {
                    rawUri
                } else {
                    stageToFileProviderUri(appContext, rawUri, fileName) ?: rawUri
                }
                withContext(Dispatchers.Main) {
                    try {
                        val installIntent = buildViewIntent(
                            uri = apkUri,
                            mimeType = "application/vnd.android.package-archive",
                            fileName = fileName,
                            useChooser = false,
                        )
                        appContext.startActivity(installIntent)
                    } catch (e: Exception) {
                        Toast.makeText(
                            appContext,
                            "Cannot install $fileName: ${e.message ?: "installer unavailable"}",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
            return
        }

        val mime = guessMimeType(fileName)
        val launchWithFallback: (Uri) -> Unit = { targetUri ->
            try {
                appContext.startActivity(
                    buildViewIntent(targetUri, mime, fileName, useChooser = mime == "*/*"),
                )
            } catch (_: ActivityNotFoundException) {
                try {
                    appContext.startActivity(buildViewIntent(targetUri, "*/*", fileName, useChooser = true))
                } catch (_: Exception) {
                    Toast.makeText(appContext, "No app found to open $fileName", Toast.LENGTH_SHORT).show()
                }
            } catch (_: SecurityException) {
                Toast.makeText(appContext, "Permission denied opening $fileName", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(appContext, "No app found to open $fileName", Toast.LENGTH_SHORT).show()
            }
        }

        try {
            appContext.startActivity(
                buildViewIntent(rawUri, mime, fileName, useChooser = mime == "*/*"),
            )
        } catch (_: SecurityException) {
            if (rawUri.scheme == "content" && !isOwnFileProviderUri(appContext, rawUri)) {
                ioScope.launch {
                    val staged = stageToFileProviderUri(appContext, rawUri, fileName)
                    withContext(Dispatchers.Main) {
                        if (staged != null) {
                            launchWithFallback(staged)
                        } else {
                            Toast.makeText(appContext, "File permission expired or unavailable", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } else {
                Toast.makeText(appContext, "Permission denied opening $fileName", Toast.LENGTH_SHORT).show()
            }
        } catch (_: ActivityNotFoundException) {
            try {
                appContext.startActivity(buildViewIntent(rawUri, "*/*", fileName, useChooser = true))
            } catch (_: SecurityException) {
                if (rawUri.scheme == "content" && !isOwnFileProviderUri(appContext, rawUri)) {
                    ioScope.launch {
                        val staged = stageToFileProviderUri(appContext, rawUri, fileName)
                        withContext(Dispatchers.Main) {
                            if (staged != null) {
                                try {
                                    appContext.startActivity(buildViewIntent(staged, "*/*", fileName, useChooser = true))
                                } catch (_: Exception) {
                                    Toast.makeText(appContext, "No app found to open $fileName", Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                Toast.makeText(appContext, "No app found to open $fileName", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                } else {
                    Toast.makeText(appContext, "No app found to open $fileName", Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) {
                Toast.makeText(appContext, "No app found to open $fileName", Toast.LENGTH_SHORT).show()
            }
        } catch (_: Exception) {
            if (rawUri.scheme == "content" && !isOwnFileProviderUri(appContext, rawUri)) {
                ioScope.launch {
                    val staged = stageToFileProviderUri(appContext, rawUri, fileName)
                    withContext(Dispatchers.Main) {
                        if (staged != null) {
                            launchWithFallback(staged)
                        } else {
                            Toast.makeText(appContext, "No app found to open $fileName", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } else {
                Toast.makeText(appContext, "No app found to open $fileName", Toast.LENGTH_SHORT).show()
            }
        }
    }

    suspend fun loadThumbnailBitmap(
        context: Context,
        localPathOrUri: String,
        fileName: String,
        maxDimPx: Int = 512,
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (localPathOrUri.isBlank()) return@withContext null
        val key = "$localPathOrUri|$maxDimPx"
        thumbCache.get(key)?.let { return@withContext it }
        try {
            val bmp = when {
                isImageFile(fileName) -> decodeSampledImage(context, localPathOrUri, maxDimPx)
                isVideoFile(fileName) -> extractVideoThumbnail(context, localPathOrUri, maxDimPx).first
                isApkFile(fileName) -> extractApkIcon(context, localPathOrUri, fileName, maxDimPx.coerceAtMost(192))
                isPdfFile(fileName) -> renderPdfFirstPage(context, localPathOrUri, maxDimPx)
                else -> null
            }
            if (bmp != null) {
                thumbCache.put(key, bmp)
            }
            bmp
        } catch (_: Exception) {
            null
        }
    }

    suspend fun loadVideoDurationMs(
        context: Context,
        localPathOrUri: String,
    ): Long = withContext(Dispatchers.IO) {
        if (localPathOrUri.isBlank()) return@withContext 0L
        videoDurationCache[localPathOrUri]?.let { return@withContext it }
        val retriever = MediaMetadataRetriever()
        try {
            if (localPathOrUri.startsWith("content://")) {
                retriever.setDataSource(context, Uri.parse(localPathOrUri))
            } else {
                val f = File(localPathOrUri)
                if (!f.exists() || !f.isFile) return@withContext 0L
                retriever.setDataSource(f.absolutePath)
            }
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (dur > 0L) videoDurationCache[localPathOrUri] = dur
            dur
        } catch (_: Exception) {
            0L
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun extractVideoThumbnail(
        context: Context,
        localPathOrUri: String,
        maxDimPx: Int,
    ): Pair<Bitmap?, Long> {
        val retriever = MediaMetadataRetriever()
        try {
            if (localPathOrUri.startsWith("content://")) {
                retriever.setDataSource(context, Uri.parse(localPathOrUri))
            } else {
                val f = File(localPathOrUri)
                if (!f.exists() || !f.isFile) return null to 0L
                retriever.setDataSource(f.absolutePath)
            }
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (dur > 0L) videoDurationCache[localPathOrUri] = dur
            val raw = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L)
                ?: return null to dur
            val w = raw.width
            val h = raw.height
            if (w <= maxDimPx && h <= maxDimPx) return raw to dur
            val scale = minOf(maxDimPx.toFloat() / w.coerceAtLeast(1), maxDimPx.toFloat() / h.coerceAtLeast(1))
            val scaled = Bitmap.createScaledBitmap(
                raw,
                (w * scale).toInt().coerceAtLeast(1),
                (h * scale).toInt().coerceAtLeast(1),
                true,
            )
            if (scaled != raw) raw.recycle()
            return scaled to dur
        } catch (_: Exception) {
            return null to 0L
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    suspend fun loadFullBitmap(
        context: Context,
        localPathOrUri: String,
        maxDimPx: Int = 2048,
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (localPathOrUri.isBlank()) return@withContext null
        try {
            decodeSampledImage(context, localPathOrUri, maxDimPx)
        } catch (_: Exception) {
            null
        }
    }

    private fun extractApkIcon(
        context: Context,
        localPathOrUri: String,
        fileName: String,
        maxDimPx: Int,
    ): Bitmap? {
        return try {
            val apkPath: String = if (localPathOrUri.startsWith("content://")) {
                val uri = Uri.parse(localPathOrUri)
                val cacheDir = File(context.cacheDir, OPEN_CACHE_DIR).apply { mkdirs() }
                val safeName = sanitizeCacheFileName(fileName)
                val staged = File(cacheDir, "${sha256Prefix8(uri.toString())}_$safeName")
                if (!staged.exists() || staged.length() <= 0L) {
                    val tmp = File(cacheDir, "${staged.name}.tmp")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(tmp).use { out ->
                            val buf = ByteArray(STREAM_BUFFER_BYTES)
                            while (true) {
                                val r = input.read(buf)
                                if (r <= 0) break
                                out.write(buf, 0, r)
                            }
                        }
                    } ?: return null
                    if (staged.exists()) staged.delete()
                    tmp.renameTo(staged)
                }
                staged.absolutePath
            } else {
                val f = File(localPathOrUri)
                if (!f.exists() || !f.isFile) return null
                f.absolutePath
            }
            val pm = context.packageManager
            @Suppress("DEPRECATION")
            val pkgInfo = pm.getPackageArchiveInfo(apkPath, 0) ?: return null
            val appInfo = pkgInfo.applicationInfo ?: return null
            appInfo.sourceDir = apkPath
            appInfo.publicSourceDir = apkPath
            val drawable = appInfo.loadIcon(pm) ?: return null
            if (drawable is BitmapDrawable && drawable.bitmap != null) {
                return drawable.bitmap
            }
            val w = drawable.intrinsicWidth.takeIf { it > 0 }?.coerceAtMost(maxDimPx) ?: maxDimPx
            val h = drawable.intrinsicHeight.takeIf { it > 0 }?.coerceAtMost(maxDimPx) ?: maxDimPx
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, w, h)
            drawable.draw(canvas)
            bmp
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeSampledImage(context: Context, localPathOrUri: String, maxDimPx: Int): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (localPathOrUri.startsWith("content://")) {
            val uri = Uri.parse(localPathOrUri)
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, boundsOpts)
            }
        } else {
            val file = File(localPathOrUri)
            if (!file.exists() || !file.isFile) return null
            BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        }

        val w = boundsOpts.outWidth
        val h = boundsOpts.outHeight
        if (w <= 0 || h <= 0) return null

        var sample = 1
        while (w / sample > maxDimPx || h / sample > maxDimPx) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        return if (localPathOrUri.startsWith("content://")) {
            val uri = Uri.parse(localPathOrUri)
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            }
        } else {
            BitmapFactory.decodeFile(localPathOrUri, decodeOpts)
        }
    }

    private fun renderPdfFirstPage(context: Context, localPathOrUri: String, maxDimPx: Int): Bitmap? {
        val pfd: ParcelFileDescriptor = if (localPathOrUri.startsWith("content://")) {
            context.contentResolver.openFileDescriptor(Uri.parse(localPathOrUri), "r") ?: return null
        } else {
            val f = File(localPathOrUri)
            if (!f.exists() || !f.isFile) return null
            ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        pfd.use { fd ->
            PdfRenderer(fd).use { renderer ->
                if (renderer.pageCount <= 0) return null
                renderer.openPage(0).use { page ->
                    val scale = minOf(
                        maxDimPx.toFloat() / page.width.coerceAtLeast(1),
                        maxDimPx.toFloat() / page.height.coerceAtLeast(1),
                    ).coerceAtMost(2f)
                    val bw = (page.width * scale).toInt().coerceAtLeast(1)
                    val bh = (page.height * scale).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return bmp
                }
            }
        }
    }

    /**
     * Synchronously copies a content:// URI (e.g. from Gboard/IME clipboard) into app cache
     * so temporary read permissions granted during paste do not expire before transfer starts.
     */
    fun copyContentUriToCacheFile(context: Context, uri: Uri): Uri? {
        return try {
            val mime = context.contentResolver.getType(uri)?.lowercase().orEmpty()
            val ext = when {
                mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
                mime.contains("webp") -> "webp"
                mime.contains("gif") -> "gif"
                mime.contains("png") -> "png"
                else -> "png"
            }
            val dir = File(context.cacheDir, "clipboard_media").apply { mkdirs() }
            val existing = dir.listFiles()?.sortedBy { it.lastModified() }.orEmpty()
            if (existing.size > 40) {
                existing.take(existing.size - 40).forEach { it.delete() }
            }
            val rand = (1000..9999).random()
            val outFile = File(dir, "pasted_${System.currentTimeMillis()}_$rand.$ext")
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            } ?: 0L
            if (copied > 0L && outFile.length() > 0L) {
                Uri.fromFile(outFile)
            } else {
                outFile.delete()
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Scans saved files across (1) custom SAF folder tree, (2) MediaStore Downloads/Images/Video/Audio
     * under KOY SHARE, and (3) direct Download/KOY SHARE directory (skips Profile/ backups and .koypart).
     */
    suspend fun scanStoredKoyShareFiles(
        context: Context,
        customTreeUri: String = "",
    ): List<DiskStoredFile> = withContext(Dispatchers.IO) {
        val results = ArrayList<DiskStoredFile>()
        val seenKeys = HashSet<String>()

        fun addIfUnique(item: DiskStoredFile) {
            if (item.fileName.isBlank() || item.fileName.endsWith(".koypart", ignoreCase = true)) return
            val normRel = item.relativePath.replace('\\', '/').trim('/')
            if (normRel.isEmpty()) return
            if (normRel.startsWith("Profile/", ignoreCase = true) || normRel.contains("/Profile/", ignoreCase = true)) {
                return
            }
            val key = "${normRel.lowercase()}|${item.sizeBytes}"
            if (seenKeys.add(key)) {
                results.add(item.copy(relativePath = normRel))
            }
        }

        // 1. Custom SAF tree URI (also works after user selects Download/KOY SHARE to restore old files)
        if (customTreeUri.isNotBlank()) {
            try {
                val treeUri = Uri.parse(customTreeUri)
                val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                fun walkTree(parentDocId: String, prefix: String, depth: Int) {
                    if (depth > 4 || results.size >= 500) return
                    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
                    val projection = arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_SIZE,
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                    )
                    context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                        val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                        val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                        val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                        val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                        val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        while (cursor.moveToNext() && results.size < 500) {
                            val docId = if (idIdx >= 0) cursor.getString(idIdx) else null
                            val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                            if (docId.isNullOrBlank() || name.isNullOrBlank()) continue
                            val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else ""
                            val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                if (!name.equals("Profile", ignoreCase = true)) {
                                    walkTree(docId, rel, depth + 1)
                                }
                            } else {
                                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                                val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                                val mod = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                                addIfUnique(DiskStoredFile(docUri.toString(), rel, name, size, mod))
                            }
                        }
                    }
                }
                walkTree(rootDocId, "", 0)
            } catch (_: Exception) {
            }
        }

        // 2. MediaStore (API 29+): Downloads, Images, Video, Audio under KOY SHARE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collections = listOf(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            )
            val projection = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED,
            )
            for (collection in collections) {
                try {
                    context.contentResolver.query(
                        collection,
                        projection,
                        "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                        arrayOf("%KOY SHARE%"),
                        "${MediaStore.MediaColumns.DATE_MODIFIED} DESC",
                    )?.use { cursor ->
                        val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                        val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                        val relIdx = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                        val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                        val modIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                        while (cursor.moveToNext() && results.size < 500) {
                            if (idIdx < 0 || nameIdx < 0) continue
                            val id = cursor.getLong(idIdx)
                            val name = cursor.getString(nameIdx) ?: continue
                            val rawRelDir = if (relIdx >= 0 && !cursor.isNull(relIdx)) cursor.getString(relIdx) else ""
                            val subDir = rawRelDir.replace('\\', '/')
                                .substringAfter("KOY SHARE/", missingDelimiterValue = "")
                                .trim('/')
                            val rel = if (subDir.isEmpty()) name else "$subDir/$name"
                            val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                            val modSec = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                            val uri = ContentUris.withAppendedId(collection, id)
                            addIfUnique(DiskStoredFile(uri.toString(), rel, name, size, modSec * 1000L))
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }

        // 3. Direct filesystem scan of Download/KOY SHARE (works on Android 8–10 or when granted)
        try {
            val publicRoot = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "KOY SHARE",
            )
            if (publicRoot.exists() && publicRoot.isDirectory && publicRoot.canRead()) {
                fun walkDir(dir: File, prefix: String, depth: Int) {
                    if (depth > 4 || results.size >= 500) return
                    val children = dir.listFiles() ?: return
                    for (f in children) {
                        if (results.size >= 500) break
                        val rel = if (prefix.isEmpty()) f.name else "$prefix/${f.name}"
                        if (f.isDirectory) {
                            if (!f.name.equals("Profile", ignoreCase = true)) {
                                walkDir(f, rel, depth + 1)
                            }
                        } else if (f.isFile) {
                            addIfUnique(DiskStoredFile(f.absolutePath, rel, f.name, f.length(), f.lastModified()))
                        }
                    }
                }
                walkDir(publicRoot, "", 0)
            }
        } catch (_: Exception) {
        }

        results.sortByDescending { it.lastModifiedMs }
        results
    }

    fun createCameraPhotoUri(context: Context): Uri {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val file = File(dir, "IMG_${System.currentTimeMillis()}.jpg")
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    suspend fun loadRecentDeviceMedia(
        context: Context,
        videosOnly: Boolean = false,
        limit: Int = 120,
    ): List<DeviceMediaItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<DeviceMediaItem>()
        val cr = context.contentResolver

        if (!videosOnly) {
            try {
                val imgProjection = arrayOf(
                    MediaStore.Images.Media._ID,
                    MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.DATE_ADDED,
                )
                cr.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    imgProjection,
                    null,
                    null,
                    "${MediaStore.Images.Media.DATE_ADDED} DESC",
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val nameIdx = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                    val dateIdx = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
                    var count = 0
                    while (cursor.moveToNext() && count < limit) {
                        val id = cursor.getLong(idIdx)
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "IMG_$id.jpg" else "IMG_$id.jpg"
                        val dateSec = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                        items.add(DeviceMediaItem(uri, name, isVideo = false, durationMs = 0L, dateAddedSec = dateSec))
                        count++
                    }
                }
            } catch (_: SecurityException) {
            } catch (_: Exception) {
            }
        }

        try {
            val vidProjection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.DURATION,
            )
            cr.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                vidProjection,
                null,
                null,
                "${MediaStore.Video.Media.DATE_ADDED} DESC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                val dateIdx = cursor.getColumnIndex(MediaStore.Video.Media.DATE_ADDED)
                val durIdx = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
                var count = 0
                while (cursor.moveToNext() && count < limit) {
                    val id = cursor.getLong(idIdx)
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "VID_$id.mp4" else "VID_$id.mp4"
                    val dateSec = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                    val durMs = if (durIdx >= 0) cursor.getLong(durIdx).coerceAtLeast(0L) else 0L
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    items.add(DeviceMediaItem(uri, name, isVideo = true, durationMs = durMs, dateAddedSec = dateSec))
                    count++
                }
            }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }

        items.sortByDescending { it.dateAddedSec }
        items.take(limit)
    }

    suspend fun loadDeviceContacts(context: Context): List<DeviceContactItem> = withContext(Dispatchers.IO) {
        val out = mutableListOf<DeviceContactItem>()
        val seen = HashSet<String>()
        try {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone._ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
            )
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
            )?.use { c ->
                val idIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone._ID)
                val nameIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (c.moveToNext()) {
                    val id = if (idIdx >= 0) c.getString(idIdx).orEmpty() else ""
                    val name = if (nameIdx >= 0) c.getString(nameIdx)?.trim().orEmpty() else ""
                    val phone = if (numIdx >= 0) c.getString(numIdx)?.trim().orEmpty() else ""
                    if (phone.isEmpty()) continue
                    val digits = phone.filter { it.isDigit() || it == '+' }
                    val key = "${name.lowercase(Locale.US)}|$digits"
                    if (seen.add(key)) {
                        out.add(DeviceContactItem(id = id.ifBlank { key }, name = name.ifBlank { phone }, phone = phone))
                    }
                }
            }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
        out.sortBy { it.name.lowercase(Locale.US) }
        out
    }

    suspend fun listLocalStorageEntries(
        dir: File,
        foldersOnly: Boolean = false,
    ): List<LocalStorageEntry> = withContext(Dispatchers.IO) {
        try {
            val raw = dir.listFiles() ?: return@withContext emptyList()
            raw.asSequence()
                .filter { !it.name.startsWith(".") && (it.isDirectory || (!foldersOnly && it.isFile)) }
                .map { f ->
                    val count = if (f.isDirectory) {
                        try {
                            f.listFiles()?.count { !it.name.startsWith(".") } ?: 0
                        } catch (_: Exception) {
                            0
                        }
                    } else {
                        0
                    }
                    LocalStorageEntry(
                        file = f,
                        name = f.name,
                        isDirectory = f.isDirectory,
                        sizeBytes = if (f.isFile) f.length() else 0L,
                        childCount = count,
                    )
                }
                .sortedWith(compareByDescending<LocalStorageEntry> { it.isDirectory }.thenBy { it.name.lowercase(Locale.US) })
                .toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun loadInstalledAppsAndApks(context: Context): List<InstalledAppItem> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val out = mutableListOf<InstalledAppItem>()
        val seenPaths = HashSet<String>()

        // 1. Standalone APK files in Download & Download/KOY SHARE
        try {
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val dirs = listOf(dl, File(dl, "KOY SHARE"))
            for (d in dirs) {
                val files = d.listFiles() ?: continue
                for (f in files) {
                    if (f.isFile && f.name.endsWith(".apk", ignoreCase = true) && seenPaths.add(f.absolutePath)) {
                        val icon = try {
                            val pi = pm.getPackageArchiveInfo(f.absolutePath, 0)
                            val ai = pi?.applicationInfo?.apply {
                                sourceDir = f.absolutePath
                                publicSourceDir = f.absolutePath
                            }
                            ai?.loadIcon(pm)?.let { dr ->
                                val sz = 96
                                val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                                val c = Canvas(bmp)
                                dr.setBounds(0, 0, sz, sz)
                                dr.draw(c)
                                bmp
                            }
                        } catch (_: Exception) {
                            null
                        }
                        out.add(
                            InstalledAppItem(
                                id = "apk:${f.absolutePath}",
                                label = f.name,
                                subtitle = "APK • ${d.name}",
                                apkPath = f.absolutePath,
                                sizeBytes = f.length(),
                                icon = icon,
                                isStandaloneApk = true,
                            ),
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }

        // 2. Installed launcher apps
        try {
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolved = pm.queryIntentActivities(mainIntent, 0)
            for (ri in resolved) {
                val ai = ri.activityInfo?.applicationInfo ?: continue
                val apkPath = ai.sourceDir ?: continue
                if (!seenPaths.add(apkPath)) continue
                val f = File(apkPath)
                if (!f.isFile) continue
                val label = try {
                    ri.loadLabel(pm).toString().ifBlank { ai.packageName }
                } catch (_: Exception) {
                    ai.packageName
                }
                val iconBmp = try {
                    val dr = ri.loadIcon(pm)
                    val sz = 96
                    val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                    val c = Canvas(bmp)
                    dr.setBounds(0, 0, sz, sz)
                    dr.draw(c)
                    bmp
                } catch (_: Exception) {
                    null
                }
                out.add(
                    InstalledAppItem(
                        id = "app:${ai.packageName}",
                        label = label,
                        subtitle = ai.packageName,
                        apkPath = apkPath,
                        sizeBytes = f.length(),
                        icon = iconBmp,
                        isStandaloneApk = false,
                    ),
                )
            }
        } catch (_: Exception) {
        }

        out.sortedWith(
            compareByDescending<InstalledAppItem> { it.isStandaloneApk }
                .thenBy { it.label.lowercase(Locale.US) },
        )
    }
}
