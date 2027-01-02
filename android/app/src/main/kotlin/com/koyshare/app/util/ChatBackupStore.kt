package com.koyshare.app.util

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.koyshare.database.DeviceEntity
import com.koyshare.database.KoyShareRepository
import com.koyshare.database.MessageEntity
import com.koyshare.database.TransferEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Mirrors chat messages, device metadata, transfers, and voice notes into
 * Public Downloads (`Download/KOY SHARE/History` and `Download/KOY SHARE/Voice`)
 * so chat history and voice notes survive app uninstall and reinstall.
 */
object ChatBackupStore {
    private const val HISTORY_REL_DIR = "Download/KOY SHARE/History"
    private const val BACKUP_FILE_NAME = "koy_share_history_backup.json"
    private const val VOICE_REL_DIR = "Download/KOY SHARE/Voice"

    private val voiceExts = setOf("wav", "m4a", "ogg", "opus", "aac", "mp3")

    suspend fun exportBackup(context: Context, repository: KoyShareRepository): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val devices = repository.getAllDevicesForBackup()
                val messages = repository.getAllMessagesForBackup(2000).sortedBy { it.createdAt }
                val transfers = repository.getAllTransfersForBackup(1000).sortedBy { it.createdAt }
                if (messages.isEmpty() && transfers.isEmpty()) return@withContext false

                val root = JSONObject()
                root.put("version", 1)
                root.put("updatedAt", System.currentTimeMillis())

                val devArr = JSONArray()
                for (d in devices) {
                    devArr.put(
                        JSONObject().apply {
                            put("id", d.id)
                            put("deviceName", d.deviceName)
                            put("deviceType", d.deviceType)
                            put("operatingSystem", d.operatingSystem)
                            put("osVersion", d.osVersion)
                            put("networkAddress", d.networkAddress)
                            put("port", d.port)
                            put("publicIdentity", d.publicIdentity)
                            put("lastSeen", d.lastSeen)
                            put("trustStatus", d.trustStatus)
                            put("storageFreeBytes", d.storageFreeBytes)
                            put("storageTotalBytes", d.storageTotalBytes)
                        },
                    )
                }
                root.put("devices", devArr)

                val msgArr = JSONArray()
                for (m in messages) {
                    msgArr.put(
                        JSONObject().apply {
                            put("id", m.id)
                            put("conversationId", m.conversationId)
                            put("deviceId", m.deviceId)
                            put("direction", m.direction)
                            put("messageType", m.messageType)
                            put("body", m.body)
                            put("transferId", m.transferId)
                            put("status", m.status)
                            put("createdAt", m.createdAt)
                        },
                    )
                }
                root.put("messages", msgArr)

                val trArr = JSONArray()
                for (t in transfers) {
                    val backedUpPath = maybeBackupVoiceNoteToPublic(context, t)
                    trArr.put(
                        JSONObject().apply {
                            put("transferId", t.transferId)
                            put("fileName", t.fileName)
                            put("fileSize", t.fileSize)
                            put("transferredBytes", t.transferredBytes)
                            put("progress", t.progress)
                            put("speed", t.speed)
                            put("etaSeconds", t.etaSeconds)
                            put("direction", t.direction)
                            put("status", t.status)
                            put("sourceDevice", t.sourceDevice)
                            put("destinationDevice", t.destinationDevice)
                            put("groupId", t.groupId)
                            put("isFolder", t.isFolder)
                            put("itemCount", t.itemCount)
                            put("localRootPath", backedUpPath)
                            put("errorMessage", t.errorMessage)
                            put("createdAt", t.createdAt)
                            put("completedAt", t.completedAt)
                        },
                    )
                }
                root.put("transfers", trArr)

                val payload = root.toString().toByteArray(Charsets.UTF_8)
                writePublicBackupBytes(context, payload)
                true
            } catch (_: Exception) {
                false
            }
        }

    suspend fun restoreIfEmpty(context: Context, repository: KoyShareRepository): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val hasMsgs = repository.getAllMessagesForBackup(1).isNotEmpty()
                val hasTrs = repository.getAllTransfersForBackup(1).isNotEmpty()
                if (hasMsgs || hasTrs) return@withContext false

                val text = readPublicBackupText(context) ?: return@withContext false
                val root = JSONObject(text)

                val devArr = root.optJSONArray("devices") ?: JSONArray()
                for (i in 0 until devArr.length()) {
                    val o = devArr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    if (id.isBlank()) continue
                    repository.restoreDeviceIfAbsent(
                        DeviceEntity(
                            id = id,
                            deviceName = o.optString("deviceName", "Device"),
                            deviceType = o.optString("deviceType", "unknown"),
                            operatingSystem = o.optString("operatingSystem", "unknown"),
                            osVersion = o.optString("osVersion", ""),
                            networkAddress = o.optString("networkAddress", ""),
                            port = o.optInt("port", 47890),
                            publicIdentity = o.optString("publicIdentity", ""),
                            lastSeen = o.optLong("lastSeen", 0L),
                            connectionStatus = "offline",
                            trustStatus = o.optString("trustStatus", "unknown"),
                            storageFreeBytes = o.optLong("storageFreeBytes", 0L),
                            storageTotalBytes = o.optLong("storageTotalBytes", 0L),
                        ),
                    )
                }

                val trArr = root.optJSONArray("transfers") ?: JSONArray()
                for (i in 0 until trArr.length()) {
                    val o = trArr.optJSONObject(i) ?: continue
                    val tid = o.optString("transferId")
                    if (tid.isBlank()) continue
                    if (repository.getTransfer(tid) == null) {
                        repository.upsertTransfer(
                            TransferEntity(
                                transferId = tid,
                                fileName = o.optString("fileName", "file"),
                                fileSize = o.optLong("fileSize", 0L),
                                transferredBytes = o.optLong("transferredBytes", 0L),
                                progress = o.optDouble("progress", 0.0),
                                speed = o.optDouble("speed", 0.0),
                                etaSeconds = o.optDouble("etaSeconds", 0.0),
                                direction = o.optString("direction", "incoming"),
                                status = o.optString("status", "completed"),
                                sourceDevice = o.optString("sourceDevice", ""),
                                destinationDevice = o.optString("destinationDevice", ""),
                                groupId = o.optString("groupId", ""),
                                isFolder = o.optBoolean("isFolder", false),
                                itemCount = o.optInt("itemCount", 1),
                                localRootPath = o.optString("localRootPath", ""),
                                errorMessage = o.optString("errorMessage", ""),
                                createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                                completedAt = o.optLong("completedAt", 0L),
                            ),
                        )
                    }
                }

                val msgArr = root.optJSONArray("messages") ?: JSONArray()
                for (i in 0 until msgArr.length()) {
                    val o = msgArr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    val convId = o.optString("conversationId")
                    val devId = o.optString("deviceId")
                    if (id.isBlank() || convId.isBlank() || devId.isBlank()) continue
                    repository.restoreMessage(
                        MessageEntity(
                            id = id,
                            conversationId = convId,
                            deviceId = devId,
                            direction = o.optString("direction", "incoming"),
                            messageType = o.optString("messageType", "text"),
                            body = o.optString("body", ""),
                            transferId = o.optString("transferId", ""),
                            status = o.optString("status", "delivered"),
                            createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                        ),
                    )
                }
                devArr.length() > 0 || trArr.length() > 0 || msgArr.length() > 0
            } catch (_: Exception) {
                false
            }
        }

    private fun maybeBackupVoiceNoteToPublic(context: Context, t: TransferEntity): String {
        val srcPath = t.localRootPath
        if (srcPath.isBlank() || srcPath.startsWith("content://")) return srcPath
        val ext = t.fileName.substringAfterLast('.', "").lowercase()
        val isVoice = ext in voiceExts && (
            t.fileName.lowercase().startsWith("voice") ||
                srcPath.contains("voice", ignoreCase = true)
            )
        if (!isVoice) return srcPath
        val srcFile = File(srcPath.removePrefix("file://"))
        if (!srcFile.isFile || !srcFile.canRead()) return srcPath

        val appRoot = context.filesDir.parentFile?.absolutePath ?: context.filesDir.absolutePath
        if (!srcFile.absolutePath.startsWith(appRoot)) {
            return srcPath // already in public storage
        }

        val safeName = t.fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "${t.transferId}.wav" }
        try {
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val voiceDir = File(dl, "KOY SHARE/Voice").apply { mkdirs() }
            val dst = File(voiceDir, safeName)
            if (!dst.exists() || dst.length() != srcFile.length()) {
                srcFile.copyTo(dst, overwrite = true)
            }
            return dst.absolutePath
        } catch (_: Exception) {
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val resolver = context.contentResolver
                val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, "audio/wav")
                    put(MediaStore.Downloads.RELATIVE_PATH, VOICE_REL_DIR)
                }
                val uri = resolver.insert(collection, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { out ->
                        srcFile.inputStream().use { inp -> inp.copyTo(out) }
                    }
                    return uri.toString()
                }
            } catch (_: Exception) {
            }
        }
        return srcPath
    }

    private fun writePublicBackupBytes(context: Context, payload: ByteArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val resolver = context.contentResolver
                val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                resolver.delete(
                    collection,
                    "${MediaStore.Downloads.RELATIVE_PATH} LIKE ? AND ${MediaStore.Downloads.DISPLAY_NAME} = ?",
                    arrayOf("$HISTORY_REL_DIR%", BACKUP_FILE_NAME),
                )
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, BACKUP_FILE_NAME)
                    put(MediaStore.Downloads.MIME_TYPE, "application/json")
                    put(MediaStore.Downloads.RELATIVE_PATH, HISTORY_REL_DIR)
                }
                resolver.insert(collection, values)?.let { uri ->
                    resolver.openOutputStream(uri)?.use { out -> out.write(payload) }
                }
            } catch (_: Exception) {
            }
        }
        try {
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val dir = File(dl, "KOY SHARE/History").apply { mkdirs() }
            val target = File(dir, BACKUP_FILE_NAME)
            val tmp = File(dir, "$BACKUP_FILE_NAME.tmp")
            FileOutputStream(tmp).use { it.write(payload) }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun readPublicBackupText(context: Context): String? {
        try {
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val f = File(dl, "KOY SHARE/History/$BACKUP_FILE_NAME")
            if (f.isFile && f.canRead() && f.length() > 0L) {
                return f.readText(Charsets.UTF_8)
            }
        } catch (_: Exception) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val resolver = context.contentResolver
                val projection = arrayOf(MediaStore.Downloads._ID)
                val sel = "${MediaStore.Downloads.RELATIVE_PATH} LIKE ? AND ${MediaStore.Downloads.DISPLAY_NAME} = ?"
                val args = arrayOf("$HISTORY_REL_DIR%", BACKUP_FILE_NAME)
                resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    projection,
                    sel,
                    args,
                    "${MediaStore.Downloads.DATE_MODIFIED} DESC",
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val id = c.getLong(0)
                        val uri = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id.toString())
                        resolver.openInputStream(uri)?.use { inp ->
                            return inp.readBytes().toString(Charsets.UTF_8)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return null
    }
}
