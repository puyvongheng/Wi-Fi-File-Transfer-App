package com.koyshare.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "devices")
data class DeviceEntity(
    @PrimaryKey val id: String,
    val deviceName: String,
    val deviceType: String = "unknown",
    val operatingSystem: String = "unknown",
    val osVersion: String = "",
    val networkAddress: String = "",
    val port: Int = 47890,
    val publicIdentity: String = "",
    val lastSeen: Long = System.currentTimeMillis(),
    val connectionStatus: String = "offline",
    val trustStatus: String = "unknown",
    val storageFreeBytes: Long = 0L,
    val storageTotalBytes: Long = 0L,
)

@Entity(
    tableName = "conversations",
    indices = [Index(value = ["deviceId"], unique = true)],
)
data class ConversationEntity(
    @PrimaryKey val id: String,
    val deviceId: String,
    val lastActivity: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "messages",
    indices = [Index(value = ["conversationId", "createdAt"])],
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val deviceId: String,
    val direction: String,
    val messageType: String,
    val body: String = "",
    val transferId: String = "",
    val status: String = "delivered",
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "transfers",
    indices = [Index(value = ["transferId"], unique = true), Index(value = ["createdAt"])],
)
data class TransferEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val transferId: String,
    val fileName: String,
    val fileSize: Long,
    val transferredBytes: Long = 0L,
    val progress: Double = 0.0,
    val speed: Double = 0.0,
    val etaSeconds: Double = 0.0,
    val direction: String,
    val status: String,
    val sourceDevice: String,
    val destinationDevice: String,
    val groupId: String = "",
    val isFolder: Boolean = false,
    val itemCount: Int = 1,
    val localRootPath: String = "",
    val errorMessage: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long = 0L,
)

@Entity(
    tableName = "transfer_items",
    indices = [Index(value = ["transferId", "itemIndex"], unique = true)],
)
data class TransferItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val transferId: String,
    val itemIndex: Int,
    val relativePath: String,
    val fileSize: Long,
    val transferredBytes: Long = 0L,
    val checksum: String = "",
    val status: String = "pending",
    val localPath: String = "",
)

@Entity(tableName = "device_groups")
data class DeviceGroupEntity(
    @PrimaryKey val id: String,
    val name: String,
    val memberIdsJson: String = "[]",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "group_messages",
    indices = [Index(value = ["groupId", "createdAt"])],
)
data class GroupMessageEntity(
    @PrimaryKey val id: String,
    val groupId: String,
    val body: String,
    val sentCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
)
