package com.koyshare.core.config

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Local storage, validation, and uninstall-proof public backup/restore for self & peer profiles
 * (Avatar 256x256 JPEG <= 128 KiB, Cover 960x540 JPEG <= 256 KiB, Nickname & Bio).
 */
object AvatarStore {
    const val MAX_AVATAR_BYTES = 128 * 1024
    const val MAX_COVER_BYTES = 256 * 1024
    private const val AVATAR_SIZE_PX = 256
    private const val COVER_W_PX = 960
    private const val COVER_H_PX = 540
    private const val DIR_NAME = "avatars"
    private const val BACKUP_FILE_NAME = "koy_profile_backup_v1.json"
    private const val BACKUP_REL_DIR = "Download/KOY SHARE/Profile"

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    private fun avatarsDir(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { mkdirs() }

    private fun safeId(deviceId: String): String =
        deviceId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(64).ifBlank { "peer" }

    // ── Self & Peer Avatar ────────────────────────────────────────────────────

    fun getSelfAvatarFile(context: Context): File? {
        val f = File(avatarsDir(context), "self.jpg")
        return if (f.isFile && f.length() > 0L) f else null
    }

    fun getPeerAvatarFile(context: Context, deviceId: String): File? {
        val f = File(avatarsDir(context), "${safeId(deviceId)}.jpg")
        return if (f.isFile && f.length() > 0L) f else null
    }

    fun getSelfAvatarBase64(context: Context): String {
        val f = getSelfAvatarFile(context) ?: return ""
        return try {
            val bytes = f.readBytes()
            if (bytes.isNotEmpty() && bytes.size <= MAX_AVATAR_BYTES) {
                Base64.encodeToString(bytes, Base64.NO_WRAP)
            } else ""
        } catch (_: Exception) {
            ""
        }
    }

    fun saveSelfAvatarFromUri(context: Context, uri: Uri): Boolean {
        return try {
            val decoded = decodeSampledBitmap(context, uri, 1024) ?: return false
            val side = minOf(decoded.width, decoded.height)
            val x = (decoded.width - side) / 2
            val y = (decoded.height - side) / 2
            val square = Bitmap.createBitmap(decoded, x, y, side, side)
            val scaled = Bitmap.createScaledBitmap(square, AVATAR_SIZE_PX, AVATAR_SIZE_PX, true)
            val bytes = compressUnderLimit(scaled, MAX_AVATAR_BYTES, 82)
            if (scaled != square) scaled.recycle()
            if (square != decoded) square.recycle()
            decoded.recycle()
            if (bytes == null) return false

            writeAtomic(File(avatarsDir(context), "self.jpg"), bytes)
            _revision.value = _revision.value + 1L
            true
        } catch (_: Exception) {
            false
        }
    }

    fun clearSelfAvatar(context: Context) {
        val f = File(avatarsDir(context), "self.jpg")
        if (f.exists()) f.delete()
        _revision.value = _revision.value + 1L
    }

    fun savePeerAvatarBase64(context: Context, deviceId: String, avatarB64: String): Boolean =
        saveBase64Image(File(avatarsDir(context), "${safeId(deviceId)}.jpg"), avatarB64, MAX_AVATAR_BYTES)

    // ── Self & Peer Cover Photo ───────────────────────────────────────────────

    fun getSelfCoverFile(context: Context): File? {
        val f = File(avatarsDir(context), "self_cover.jpg")
        return if (f.isFile && f.length() > 0L) f else null
    }

    fun getPeerCoverFile(context: Context, deviceId: String): File? {
        val f = File(avatarsDir(context), "${safeId(deviceId)}_cover.jpg")
        return if (f.isFile && f.length() > 0L) f else null
    }

    fun getSelfCoverBase64(context: Context): String {
        val f = getSelfCoverFile(context) ?: return ""
        return try {
            val bytes = f.readBytes()
            if (bytes.isNotEmpty() && bytes.size <= MAX_COVER_BYTES) {
                Base64.encodeToString(bytes, Base64.NO_WRAP)
            } else ""
        } catch (_: Exception) {
            ""
        }
    }

    fun saveSelfCoverFromUri(context: Context, uri: Uri): Boolean {
        return try {
            val decoded = decodeSampledBitmap(context, uri, 1600) ?: return false
            val targetRatio = COVER_W_PX.toFloat() / COVER_H_PX.toFloat()
            val srcRatio = decoded.width.toFloat() / decoded.height.toFloat()
            val (cropW, cropH) = if (srcRatio > targetRatio) {
                (decoded.height * targetRatio).toInt().coerceAtLeast(1) to decoded.height
            } else {
                decoded.width to (decoded.width / targetRatio).toInt().coerceAtLeast(1)
            }
            val x = ((decoded.width - cropW) / 2).coerceAtLeast(0)
            val y = ((decoded.height - cropH) / 2).coerceAtLeast(0)
            val cropped = Bitmap.createBitmap(decoded, x, y, cropW.coerceAtMost(decoded.width - x), cropH.coerceAtMost(decoded.height - y))
            val scaled = Bitmap.createScaledBitmap(cropped, COVER_W_PX, COVER_H_PX, true)
            val bytes = compressUnderLimit(scaled, MAX_COVER_BYTES, 80)
            if (scaled != cropped) scaled.recycle()
            if (cropped != decoded) cropped.recycle()
            decoded.recycle()
            if (bytes == null) return false

            writeAtomic(File(avatarsDir(context), "self_cover.jpg"), bytes)
            _revision.value = _revision.value + 1L
            true
        } catch (_: Exception) {
            false
        }
    }

    fun clearSelfCover(context: Context) {
        val f = File(avatarsDir(context), "self_cover.jpg")
        if (f.exists()) f.delete()
        _revision.value = _revision.value + 1L
    }

    fun savePeerCoverBase64(context: Context, deviceId: String, coverB64: String): Boolean =
        saveBase64Image(File(avatarsDir(context), "${safeId(deviceId)}_cover.jpg"), coverB64, MAX_COVER_BYTES)

    // ── Peer Bio ──────────────────────────────────────────────────────────────

    fun getPeerBio(context: Context, deviceId: String): String {
        val f = File(avatarsDir(context), "${safeId(deviceId)}.bio")
        return try {
            if (f.isFile) f.readText(Charsets.UTF_8).trim() else ""
        } catch (_: Exception) {
            ""
        }
    }

    fun savePeerBio(context: Context, deviceId: String, bio: String): Boolean {
        val f = File(avatarsDir(context), "${safeId(deviceId)}.bio")
        val clean = bio.trim().take(160)
        return try {
            if (clean.isEmpty()) {
                if (f.exists()) {
                    f.delete()
                    _revision.value = _revision.value + 1L
                    true
                } else false
            } else {
                val prev = if (f.isFile) f.readText(Charsets.UTF_8) else ""
                if (prev != clean) {
                    f.writeText(clean, Charsets.UTF_8)
                    _revision.value = _revision.value + 1L
                    true
                } else false
            }
        } catch (_: Exception) {
            false
        }
    }

    // ── Uninstall-Proof Public Downloads Backup & Auto-Restore ────────────────

    fun backupSelfProfileToPublicStorage(context: Context, nickname: String, bio: String) {
        try {
            val payload = JSONObject().apply {
                put("v", 1)
                put("device_name", nickname.trim().take(48))
                put("bio", bio.trim().take(160))
                put("avatar_b64", getSelfAvatarBase64(context))
                put("cover_b64", getSelfCoverBase64(context))
                put("updated_at_ms", System.currentTimeMillis())
            }.toString().toByteArray(Charsets.UTF_8)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                // Remove old backup entry owned by this app so we never create duplicates
                try {
                    resolver.delete(
                        collection,
                        "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                        arrayOf(BACKUP_FILE_NAME, "$BACKUP_REL_DIR/"),
                    )
                } catch (_: Exception) {
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, BACKUP_FILE_NAME)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "$BACKUP_REL_DIR/")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(collection, values)
                if (uri != null) {
                    resolver.openOutputStream(uri, "w")?.use { it.write(payload) }
                    val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    resolver.update(uri, done, null, null)
                }
            }
            // Also mirror to legacy public Downloads path if directly writable
            try {
                val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                val dir = File(dl, "KOY SHARE/Profile").apply { mkdirs() }
                writeAtomic(File(dir, BACKUP_FILE_NAME), payload)
            } catch (_: Exception) {
            }
        } catch (_: Exception) {
        }
    }

    /**
     * Restores Nickname, Bio, Avatar, and Cover Photo from Public Downloads after an uninstall/reinstall
     * if local profile files are absent.
     */
    fun restoreSelfProfileIfMissing(context: Context, settings: AppSettings): Boolean {
        val hasLocal = getSelfAvatarFile(context) != null ||
            getSelfCoverFile(context) != null ||
            settings.userBio.isNotBlank()
        if (hasLocal) return false

        val rawJson = readPublicBackupText(context) ?: return false
        return try {
            val obj = JSONObject(rawJson)
            val savedName = obj.optString("device_name", "").trim()
            val savedBio = obj.optString("bio", "").trim()
            val savedAvatar = obj.optString("avatar_b64", "").trim()
            val savedCover = obj.optString("cover_b64", "").trim()
            var restoredAny = false
            if (savedName.isNotEmpty()) {
                settings.deviceName = savedName
                restoredAny = true
            }
            if (savedBio.isNotEmpty()) {
                settings.userBio = savedBio
                restoredAny = true
            }
            if (savedAvatar.isNotEmpty()) {
                if (saveBase64Image(File(avatarsDir(context), "self.jpg"), savedAvatar, MAX_AVATAR_BYTES)) {
                    restoredAny = true
                }
            }
            if (savedCover.isNotEmpty()) {
                if (saveBase64Image(File(avatarsDir(context), "self_cover.jpg"), savedCover, MAX_COVER_BYTES)) {
                    restoredAny = true
                }
            }
            restoredAny
        } catch (_: Exception) {
            false
        }
    }

    private fun readPublicBackupText(context: Context): String? {
        // 1. Direct file read (works on Android 9 and many Android 10-16 ROMs for Downloads)
        try {
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val f = File(dl, "KOY SHARE/Profile/$BACKUP_FILE_NAME")
            if (f.isFile && f.canRead() && f.length() > 0L) {
                return f.readText(Charsets.UTF_8)
            }
        } catch (_: Exception) {
        }
        // 2. MediaStore.Downloads query (API 29+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val resolver = context.contentResolver
                val projection = arrayOf(MediaStore.MediaColumns._ID)
                resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    projection,
                    "${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                    arrayOf(BACKUP_FILE_NAME),
                    "${MediaStore.MediaColumns.DATE_MODIFIED} DESC",
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getLong(0)
                        val uri = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id.toString())
                        resolver.openInputStream(uri)?.use { inp ->
                            return inp.bufferedReader(Charsets.UTF_8).readText()
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun decodeSampledBitmap(context: Context, uri: Uri, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (w / sample > maxDim || h / sample > maxDim) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        }
    }

    private fun compressUnderLimit(bmp: Bitmap, maxBytes: Int, startQuality: Int): ByteArray? {
        var quality = startQuality
        var bytes = ByteArray(0)
        while (quality >= 35) {
            val bos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, bos)
            bytes = bos.toByteArray()
            if (bytes.size <= maxBytes) return bytes
            quality -= 10
        }
        return if (bytes.isNotEmpty() && bytes.size <= maxBytes) bytes else null
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        tmp.renameTo(target)
    }

    private fun saveBase64Image(target: File, b64: String, maxBytes: Int): Boolean {
        val clean = b64.trim()
        if (clean.isEmpty()) {
            return if (target.exists()) {
                target.delete()
                _revision.value = _revision.value + 1L
                true
            } else false
        }
        return try {
            val bytes = Base64.decode(clean, Base64.DEFAULT)
            if (bytes.isEmpty() || bytes.size > maxBytes) return false
            val isJpeg = bytes.size >= 3 &&
                (bytes[0].toInt() and 0xFF) == 0xFF &&
                (bytes[1].toInt() and 0xFF) == 0xD8 &&
                (bytes[2].toInt() and 0xFF) == 0xFF
            val isPng = bytes.size >= 4 &&
                (bytes[0].toInt() and 0xFF) == 0x89 &&
                bytes[1] == 'P'.code.toByte() &&
                bytes[2] == 'N'.code.toByte() &&
                bytes[3] == 'G'.code.toByte()
            if (!isJpeg && !isPng) return false
            writeAtomic(target, bytes)
            _revision.value = _revision.value + 1L
            true
        } catch (_: Exception) {
            false
        }
    }
}
