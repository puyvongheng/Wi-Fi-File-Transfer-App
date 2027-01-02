package com.koyshare.transfer

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.koyshare.core.config.AppSettings
import com.koyshare.core.protocol.KspConstants
import com.koyshare.core.security.PathSanitizer
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.util.Locale

data class PublishedFile(
    val uriOrPath: String,
    val displayName: String,
)

data class DirectPendingTarget(
    val uri: Uri,
    val rawFileName: String,
    val outputStream: java.io.BufferedOutputStream,
)

/**
 * Manages safe staging (.koypart) and atomic publishing of verified received files
 * into either the user's custom SAF folder or the phone's PUBLIC Download/KOY SHARE folder.
 */
object DownloadStorage {
    private const val TAG = "KoyDownloadStorage"
    const val PUBLIC_SUBFOLDER = "KOY SHARE"
    private const val COPY_BUFFER_BYTES = 1024 * 1024

    fun getStagingDir(context: Context): File =
        File(context.cacheDir, "koy_incoming_parts").apply { mkdirs() }

    fun getPartFile(context: Context, transferId: String, itemIndex: Int): File =
        File(getStagingDir(context), "${transferId.take(12)}_${itemIndex}${KspConstants.PART_FILE_SUFFIX}")

    fun isCustomFolderActive(settings: AppSettings): Boolean =
        settings.downloadTreeUri.isNotBlank()

    fun getDisplayLocation(context: Context, settings: AppSettings): String {
        val raw = settings.downloadTreeUri
        if (raw.isBlank()) {
            return "Phone Downloads / $PUBLIC_SUBFOLDER"
        }
        return try {
            val uri = Uri.parse(raw)
            val docId = DocumentsContract.getTreeDocumentId(uri)
            when {
                docId.startsWith("primary:") -> {
                    val rel = docId.removePrefix("primary:").trim('/')
                    if (rel.isEmpty()) "Internal Storage" else "Internal Storage / ${rel.replace("/", " / ")}"
                }
                docId.contains(":") -> {
                    val parts = docId.split(":", limit = 2)
                    val vol = parts[0]
                    val rel = parts.getOrNull(1).orEmpty().trim('/')
                    if (rel.isEmpty()) vol else "$vol / ${rel.replace("/", " / ")}"
                }
                else -> DocumentFile.fromTreeUri(context, uri)?.name ?: "Custom Folder"
            }
        } catch (_: Exception) {
            try {
                DocumentFile.fromTreeUri(context, Uri.parse(raw))?.name ?: "Custom Folder"
            } catch (_: Exception) {
                "Custom Folder"
            }
        }
    }

    /**
     * Sanitizes a wire relative path and splits it into (parentDirectorySegments, fileName).
     */
    fun splitSafeRelativePath(relativePath: String): Pair<List<String>, String> {
        val clean = PathSanitizer.sanitizeRelativePath(relativePath)
        val segments = clean.split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) {
            return emptyList<String>() to "received_file"
        }
        return if (segments.size == 1) {
            emptyList<String>() to segments.first()
        } else {
            segments.dropLast(1) to segments.last()
        }
    }

    /**
     * Ensures a valid non-wildcard MIME type for MediaStore / SAF publishing.
     */
    fun normalizeMimeType(mimeType: String?, fileName: String): String {
        val trimmed = mimeType.orEmpty().trim().lowercase(Locale.US)
        if (trimmed.isNotEmpty() && trimmed != "*/*" && trimmed != "application/octet-stream") {
            return trimmed
        }
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return when (ext) {
            "apk" -> "application/vnd.android.package-archive"
            "pdf" -> "application/pdf"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "mp4" -> "video/mp4"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "zip" -> "application/zip"
            "" -> "application/octet-stream"
            else -> try {
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            } catch (_: Throwable) {
                // Local JVM unit tests may not have MimeTypeMap stubbed
                "application/octet-stream"
            }
        }
    }

    /**
     * Opens a direct MediaStore.Downloads IS_PENDING=1 output stream on Android 10+ when using
     * the default public Download/KOY SHARE folder, eliminating the second full-file disk copy
     * after receive while remaining invisible to other apps until SHA-256 verification succeeds.
     */
    fun openDirectMediaStoreTarget(
        context: Context,
        settings: AppSettings,
        relativePath: String,
        mimeType: String?,
    ): DirectPendingTarget? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        if (settings.downloadTreeUri.isNotBlank()) return null
        val (subDirs, rawFileName) = splitSafeRelativePath(relativePath)
        val safeMime = normalizeMimeType(mimeType, rawFileName)
        val resolver = context.contentResolver
        val relDir = buildString {
            append(Environment.DIRECTORY_DOWNLOADS)
            append('/')
            append(PUBLIC_SUBFOLDER)
            if (subDirs.isNotEmpty()) {
                append('/')
                append(subDirs.joinToString("/"))
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, rawFileName)
            put(MediaStore.Downloads.MIME_TYPE, safeMime)
            put(MediaStore.Downloads.RELATIVE_PATH, relDir)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } catch (e: Exception) {
            Log.w(TAG, "Direct MediaStore insert failed; falling back to staging", e)
            null
        } ?: return null

        return try {
            val rawOut = resolver.openOutputStream(uri)
            if (rawOut == null) {
                resolver.delete(uri, null, null)
                null
            } else {
                DirectPendingTarget(
                    uri = uri,
                    rawFileName = rawFileName,
                    outputStream = java.io.BufferedOutputStream(rawOut, COPY_BUFFER_BYTES),
                )
            }
        } catch (e: Exception) {
            try {
                resolver.delete(uri, null, null)
            } catch (_: Exception) {
            }
            Log.w(TAG, "Direct MediaStore openOutputStream failed; falling back to staging", e)
            null
        }
    }

    fun commitDirectMediaStoreTarget(context: Context, target: DirectPendingTarget): PublishedFile {
        target.outputStream.flush()
        target.outputStream.close()
        val readyValues = ContentValues().apply {
            put(MediaStore.Downloads.IS_PENDING, 0)
        }
        try {
            context.contentResolver.update(target.uri, readyValues, null, null)
        } catch (e: Exception) {
            Log.w(TAG, "MediaStore IS_PENDING clear failed for ${target.uri}", e)
        }
        val finalName = queryDisplayName(context, target.uri) ?: target.rawFileName
        return PublishedFile(target.uri.toString(), finalName)
    }

    fun abortDirectMediaStoreTarget(context: Context, target: DirectPendingTarget) {
        try {
            target.outputStream.close()
        } catch (_: Exception) {
        }
        try {
            context.contentResolver.delete(target.uri, null, null)
        } catch (_: Exception) {
        }
    }

    fun publishVerifiedFile(
        context: Context,
        settings: AppSettings,
        partFile: File,
        relativePath: String,
        mimeType: String?,
        mtimeMs: Long,
        skipDuplicates: Boolean = false,
    ): PublishedFile {
        val (subDirs, rawFileName) = splitSafeRelativePath(relativePath)
        val safeMime = normalizeMimeType(mimeType, rawFileName)

        val customUri = settings.downloadTreeUri
        if (customUri.isNotBlank()) {
            val safPublished = publishToSafTree(
                context = context,
                treeUri = Uri.parse(customUri),
                partFile = partFile,
                subDirs = subDirs,
                rawFileName = rawFileName,
                safeMime = safeMime,
                skipDuplicates = skipDuplicates,
            )
            if (safPublished != null) {
                return safPublished
            }
            Log.w(TAG, "Custom SAF folder unavailable/unwritable; falling back to public Downloads/$PUBLIC_SUBFOLDER")
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishToMediaStoreDownloads(context, partFile, subDirs, rawFileName, safeMime, skipDuplicates)
        } else {
            publishToLegacyPublicDownloads(context, partFile, relativePath, mtimeMs, skipDuplicates)
        }
    }

    private fun publishToSafTree(
        context: Context,
        treeUri: Uri,
        partFile: File,
        subDirs: List<String>,
        rawFileName: String,
        safeMime: String,
        skipDuplicates: Boolean = false,
    ): PublishedFile? {
        val root = try {
            DocumentFile.fromTreeUri(context, treeUri)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open SAF tree $treeUri", e)
            return null
        }
        if (root == null || !root.exists() || !root.canWrite()) {
            return null
        }

        var dir: DocumentFile = root
        for (seg in subDirs) {
            val existing = dir.findFile(seg)
            dir = if (existing != null && existing.isDirectory) {
                existing
            } else {
                dir.createDirectory(seg) ?: return null
            }
        }

        if (skipDuplicates) {
            val existingDoc = dir.findFile(rawFileName)
            if (existingDoc != null && existingDoc.isFile && existingDoc.length() == partFile.length()) {
                partFile.delete()
                return PublishedFile(existingDoc.uri.toString(), existingDoc.name ?: rawFileName)
            }
        }

        val uniqueName = uniqueSafName(dir, rawFileName)
        // Pass application/octet-stream when the name already has an extension to prevent
        // Android's ExternalStorageProvider from appending a duplicate extension (e.g. .jpg.jpg).
        val createMime = if (uniqueName.contains('.')) "application/octet-stream" else safeMime
        val doc = dir.createFile(createMime, uniqueName) ?: return null

        try {
            val out = context.contentResolver.openOutputStream(doc.uri)
                ?: error("Cannot open output stream for ${doc.uri}")
            out.use { copyStream(partFile, it) }
            partFile.delete()
            return PublishedFile(doc.uri.toString(), doc.name ?: uniqueName)
        } catch (e: Exception) {
            try {
                doc.delete()
            } catch (_: Exception) {
            }
            throw e
        }
    }

    private fun publishToMediaStoreDownloads(
        context: Context,
        partFile: File,
        subDirs: List<String>,
        rawFileName: String,
        safeMime: String,
        skipDuplicates: Boolean = false,
    ): PublishedFile {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            error("MediaStore.Downloads requires Android 10 (API 29)+")
        }
        val resolver = context.contentResolver
        val relDir = buildString {
            append(Environment.DIRECTORY_DOWNLOADS)
            append('/')
            append(PUBLIC_SUBFOLDER)
            if (subDirs.isNotEmpty()) {
                append('/')
                append(subDirs.joinToString("/"))
            }
        }
        if (skipDuplicates) {
            try {
                val relDirSlash = if (relDir.endsWith("/")) relDir else "$relDir/"
                resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.SIZE, MediaStore.Downloads.DISPLAY_NAME),
                    "${MediaStore.Downloads.DISPLAY_NAME} = ? AND (${MediaStore.Downloads.RELATIVE_PATH} = ? OR ${MediaStore.Downloads.RELATIVE_PATH} = ?)",
                    arrayOf(rawFileName, relDir, relDirSlash),
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val existingId = cursor.getLong(0)
                        val existingSize = cursor.getLong(1)
                        val existingName = cursor.getString(2) ?: rawFileName
                        if (existingSize == partFile.length()) {
                            partFile.delete()
                            val existingUri = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, existingId.toString())
                            return PublishedFile(existingUri.toString(), existingName)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, rawFileName)
            put(MediaStore.Downloads.MIME_TYPE, safeMime)
            put(MediaStore.Downloads.RELATIVE_PATH, relDir)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Failed to insert MediaStore entry in $relDir")
        try {
            val out = resolver.openOutputStream(uri) ?: error("Cannot open MediaStore stream for $uri")
            out.use { copyStream(partFile, it) }
            val readyValues = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(uri, readyValues, null, null)
            partFile.delete()
            val finalName = queryDisplayName(context, uri) ?: rawFileName
            return PublishedFile(uri.toString(), finalName)
        } catch (e: Exception) {
            try {
                resolver.delete(uri, null, null)
            } catch (_: Exception) {
            }
            throw e
        }
    }

    private fun publishToLegacyPublicDownloads(
        context: Context,
        partFile: File,
        relativePath: String,
        mtimeMs: Long,
        skipDuplicates: Boolean = false,
    ): PublishedFile {
        @Suppress("DEPRECATION")
        val publicBase = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), PUBLIC_SUBFOLDER)
        val canUsePublic = try {
            publicBase.mkdirs() || publicBase.isDirectory
        } catch (_: Exception) {
            false
        } && publicBase.canWrite()

        val rootDir = if (canUsePublic) {
            publicBase
        } else {
            val fallbackBase = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: File(context.filesDir, "downloads")
            File(fallbackBase, PUBLIC_SUBFOLDER).apply { mkdirs() }
        }
        val finalCand = PathSanitizer.resolveSafeDestination(rootDir, relativePath)
        finalCand.parentFile?.mkdirs()
        if (skipDuplicates && finalCand.isFile && finalCand.length() == partFile.length()) {
            partFile.delete()
            return PublishedFile(finalCand.absolutePath, finalCand.name)
        }
        val dest = PathSanitizer.uniqueDestinationFile(finalCand)
        if (!partFile.renameTo(dest)) {
            dest.outputStream().use { copyStream(partFile, it) }
            partFile.delete()
        }
        if (mtimeMs > 0L) {
            dest.setLastModified(mtimeMs)
        }
        if (canUsePublic) {
            MediaScannerConnection.scanFile(context, arrayOf(dest.absolutePath), null, null)
        }
        return PublishedFile(dest.absolutePath, dest.name)
    }

    private fun uniqueSafName(dir: DocumentFile, rawName: String): String {
        if (dir.findFile(rawName) == null) return rawName
        val dot = rawName.lastIndexOf('.')
        val stem = if (dot > 0) rawName.substring(0, dot) else rawName
        val ext = if (dot > 0) rawName.substring(dot) else ""
        var counter = 1
        while (true) {
            val candidate = "$stem ($counter)$ext"
            if (dir.findFile(candidate) == null) return candidate
            counter++
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && !c.isNull(idx)) c.getString(idx) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun copyStream(src: File, out: OutputStream) {
        FileInputStream(src).use { input ->
            if (out is java.io.FileOutputStream) {
                try {
                    val srcCh = input.channel
                    val dstCh = out.channel
                    val total = srcCh.size()
                    var pos = 0L
                    while (pos < total) {
                        val moved = srcCh.transferTo(pos, minOf(4L * 1024L * 1024L, total - pos), dstCh)
                        if (moved <= 0L) break
                        pos += moved
                    }
                    if (pos >= total) {
                        out.flush()
                        return
                    }
                } catch (_: Exception) {
                    input.channel.position(0L)
                }
            }
            val buf = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
        }
        out.flush()
    }
}
