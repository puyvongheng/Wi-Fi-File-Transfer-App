package com.koyshare.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.koyshare.core.model.TrustStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

@Database(
    entities = [
        DeviceEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        TransferEntity::class,
        TransferItemEntity::class,
        DeviceGroupEntity::class,
        GroupMessageEntity::class,
    ],
    version = 3,
    exportSchema = false,
)
abstract class KoyShareDatabase : RoomDatabase() {
    abstract fun deviceDao(): DeviceDao
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun transferDao(): TransferDao
    abstract fun transferItemDao(): TransferItemDao
    abstract fun deviceGroupDao(): DeviceGroupDao
    abstract fun groupMessageDao(): GroupMessageDao

    companion object {
        @Volatile
        private var instance: KoyShareDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `device_groups` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `memberIdsJson` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `group_messages` (
                        `id` TEXT NOT NULL,
                        `groupId` TEXT NOT NULL,
                        `body` TEXT NOT NULL,
                        `sentCount` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_group_messages_groupId_createdAt` ON `group_messages` (`groupId`, `createdAt`)",
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `status` TEXT NOT NULL DEFAULT 'delivered'")
            }
        }

        fun getInstance(context: Context): KoyShareDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    KoyShareDatabase::class.java,
                    "koy_share.db",
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }
    }
}

class KoyShareRepository(private val db: KoyShareDatabase) {
    @Volatile
    private var activeDeviceChatId: String? = null
    @Volatile
    private var activeGroupChatId: String? = null

    private val _unreadDeviceCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val unreadDeviceCounts: StateFlow<Map<String, Int>> = _unreadDeviceCounts.asStateFlow()

    private val _unreadGroupCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val unreadGroupCounts: StateFlow<Map<String, Int>> = _unreadGroupCounts.asStateFlow()

    fun setActiveDeviceChat(deviceId: String?) {
        activeDeviceChatId = deviceId
        if (deviceId != null && _unreadDeviceCounts.value.containsKey(deviceId)) {
            _unreadDeviceCounts.value = _unreadDeviceCounts.value - deviceId
        }
    }

    fun setActiveGroupChat(groupId: String?) {
        activeGroupChatId = groupId
        if (groupId != null && _unreadGroupCounts.value.containsKey(groupId)) {
            _unreadGroupCounts.value = _unreadGroupCounts.value - groupId
        }
    }

    fun observeDevices(): Flow<List<DeviceEntity>> = db.deviceDao().observeAll()
    fun observeLatestMessagesPerDevice(): Flow<List<DeviceLastMessage>> =
        db.messageDao().observeLatestPerDevice()
    fun observeTransfers(): Flow<List<TransferEntity>> = db.transferDao().observeAll()
    fun observeTransfersForDevice(deviceId: String): Flow<List<TransferEntity>> =
        db.transferDao().observeForDevice(deviceId)
    fun observeMessages(deviceId: String): Flow<List<MessageEntity>> =
        db.messageDao().observeForConversation("conv:$deviceId")
    fun observeGroups(): Flow<List<DeviceGroupEntity>> = db.deviceGroupDao().observeAll()
    fun observeGroupMessages(groupId: String): Flow<List<GroupMessageEntity>> =
        db.groupMessageDao().observeForGroup(groupId)

    suspend fun getDevice(deviceId: String): DeviceEntity? = db.deviceDao().getById(deviceId)

    suspend fun upsertDevice(device: DeviceEntity, preserveTrust: Boolean = true): DeviceEntity {
        val existing = db.deviceDao().getById(device.id)
        var merged = if (existing != null && preserveTrust) {
            device.copy(
                trustStatus = existing.trustStatus,
                publicIdentity = if (existing.publicIdentity.length == 64 && device.publicIdentity.length < 64) {
                    existing.publicIdentity
                } else {
                    device.publicIdentity
                },
            )
        } else {
            device
        }

        // Reconcile stale offline duplicates (e.g. after app uninstall/reinstall on same LAN IP)
        if (merged.connectionStatus == "online" &&
            merged.deviceName.isNotBlank() &&
            merged.networkAddress.isNotBlank() &&
            merged.networkAddress !in setOf("127.0.0.1", "::1", "localhost")
        ) {
            val dupes = db.deviceDao().findOfflineDuplicates(
                newId = merged.id,
                deviceName = merged.deviceName,
                operatingSystem = merged.operatingSystem,
                networkAddress = merged.networkAddress,
            )
            if (dupes.isNotEmpty()) {
                val newConvId = "conv:${merged.id}"
                db.conversationDao().insertIfAbsent(ConversationEntity(newConvId, merged.id, merged.lastSeen))
                val oldIds = dupes.map { it.id }
                if (dupes.any { it.trustStatus == TrustStatus.BLOCKED.wire }) {
                    merged = merged.copy(trustStatus = TrustStatus.BLOCKED.wire)
                }
                for (old in dupes) {
                    db.messageDao().migrateDevice(old.id, merged.id, newConvId)
                    db.transferDao().migrateSourceDevice(old.id, merged.id)
                    db.transferDao().migrateDestinationDevice(old.id, merged.id)
                }
                val groups = db.deviceGroupDao().getAll()
                val oldSet = oldIds.toSet()
                for (grp in groups) {
                    val memberList = parseMemberIds(grp.memberIdsJson)
                    if (memberList.any { it in oldSet }) {
                        val updatedMembers = memberList
                            .map { if (it in oldSet) merged.id else it }
                            .distinct()
                        db.deviceGroupDao().upsert(grp.copy(memberIdsJson = encodeMemberIds(updatedMembers)))
                    }
                }
                db.conversationDao().deleteByDeviceIds(oldIds)
                db.deviceDao().deleteByIds(oldIds)
            }
        }

        db.deviceDao().upsert(merged)
        db.conversationDao().insertIfAbsent(
            ConversationEntity("conv:${merged.id}", merged.id, merged.lastSeen),
        )
        return merged
    }

    suspend fun setTrust(deviceId: String, trust: TrustStatus, fullFingerprint: String = "") {
        db.deviceDao().updateTrust(deviceId, trust.wire, fullFingerprint)
    }

    suspend fun setDeviceOnlineStatus(deviceId: String, status: String) {
        db.deviceDao().updateConnectionStatus(deviceId, status)
    }

    suspend fun markAllDevicesOffline() = db.deviceDao().markAllOffline()

    suspend fun addMessage(message: MessageEntity) {
        db.conversationDao().insertIfAbsent(
            ConversationEntity(message.conversationId, message.deviceId, message.createdAt),
        )
        db.messageDao().upsert(message)
        db.conversationDao().touch(message.conversationId, message.createdAt)
        if (message.direction == "incoming" && activeDeviceChatId != message.deviceId) {
            val cur = _unreadDeviceCounts.value
            _unreadDeviceCounts.value = cur + (message.deviceId to ((cur[message.deviceId] ?: 0) + 1))
        }
    }

    suspend fun getPendingOutgoingText(deviceId: String): List<MessageEntity> =
        db.messageDao().getPendingOutgoingText(deviceId)

    suspend fun getUnseenIncomingTextIds(deviceId: String): List<String> =
        db.messageDao().getUnseenIncomingTextIds(deviceId)

    suspend fun getSeenPendingIncomingTextIds(deviceId: String): List<String> =
        db.messageDao().getSeenPendingIncomingTextIds(deviceId)

    suspend fun hasPendingSync(deviceId: String): Boolean =
        db.messageDao().countPendingSync(deviceId) > 0

    suspend fun updateMessageStatus(ids: List<String>, status: String) {
        val clean = ids.filter { it.isNotBlank() }.distinct()
        if (clean.isEmpty()) return
        when (status) {
            "delivered" -> db.messageDao().markDelivered(clean)
            "seen_pending" -> db.messageDao().markSeenPending(clean)
            "seen" -> db.messageDao().markSeen(clean)
        }
    }

    suspend fun upsertTransfer(transfer: TransferEntity) {
        val existing = db.transferDao().getByTransferId(transfer.transferId)
        val toSave = if (existing != null) transfer.copy(id = existing.id) else transfer
        db.transferDao().upsert(toSave)
    }

    suspend fun getTransfer(transferId: String): TransferEntity? =
        db.transferDao().getByTransferId(transferId)

    suspend fun getAllDevicesForBackup(): List<DeviceEntity> =
        db.deviceDao().getAll()

    suspend fun getAllMessagesForBackup(limit: Int = 2000): List<MessageEntity> =
        db.messageDao().getAllForBackup(limit)

    suspend fun getAllTransfersForBackup(limit: Int = 1000): List<TransferEntity> =
        db.transferDao().getAllForBackup(limit)

    suspend fun restoreDeviceIfAbsent(device: DeviceEntity) {
        if (db.deviceDao().getById(device.id) == null) {
            db.deviceDao().upsert(device.copy(connectionStatus = "offline"))
        }
    }

    suspend fun restoreMessage(message: MessageEntity) {
        db.conversationDao().insertIfAbsent(
            ConversationEntity(
                id = message.conversationId,
                deviceId = message.deviceId,
                lastActivity = message.createdAt,
            ),
        )
        db.messageDao().upsert(message)
        db.conversationDao().touch(message.conversationId, message.createdAt)
    }

    suspend fun upsertTransferItems(items: List<TransferItemEntity>) {
        db.transferItemDao().upsertAll(items)
    }

    suspend fun getTransferItems(transferId: String): List<TransferItemEntity> =
        db.transferItemDao().getForTransfer(transferId)

    fun observeCompletedReceivedItems(): Flow<List<TransferItemEntity>> =
        db.transferItemDao().observeCompletedReceivedItems()

    suspend fun clearCompletedTransfers() = db.transferDao().clearCompleted()

    suspend fun saveGroup(group: DeviceGroupEntity) {
        db.deviceGroupDao().upsert(group)
    }

    suspend fun getGroup(groupId: String): DeviceGroupEntity? =
        db.deviceGroupDao().getById(groupId)

    suspend fun getAllGroups(): List<DeviceGroupEntity> =
        db.deviceGroupDao().getAll()

    suspend fun getRecentGroupMessages(groupId: String, limit: Int = 50): List<GroupMessageEntity> =
        db.groupMessageDao().getRecentForGroup(groupId, limit)

    suspend fun deleteGroup(groupId: String) {
        db.deviceGroupDao().deleteById(groupId)
    }

    suspend fun addGroupMessage(message: GroupMessageEntity) {
        db.groupMessageDao().upsert(message)
        db.deviceGroupDao().touch(message.groupId, message.createdAt)
        if (message.sentCount < 0 && activeGroupChatId != message.groupId) {
            val cur = _unreadGroupCounts.value
            _unreadGroupCounts.value = cur + (message.groupId to ((cur[message.groupId] ?: 0) + 1))
        }
    }

    suspend fun renameDevice(deviceId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isNotEmpty()) db.deviceDao().rename(deviceId, clean)
    }

    suspend fun deleteDevices(deviceIds: List<String>) {
        val clean = deviceIds.filter { it.isNotBlank() }.distinct()
        if (clean.isEmpty()) return
        val idSet = clean.toSet()
        db.messageDao().deleteByDeviceIds(clean)
        db.conversationDao().deleteByDeviceIds(clean)
        db.deviceDao().deleteByIds(clean)
        db.deviceGroupDao().getAll().forEach { grp ->
            val members = parseMemberIds(grp.memberIdsJson)
            val filtered = members.filter { it !in idSet }
            if (filtered.size != members.size) {
                db.deviceGroupDao().upsert(grp.copy(memberIdsJson = encodeMemberIds(filtered)))
            }
        }
    }

    suspend fun clearDeviceMessages(deviceId: String) {
        db.messageDao().deleteForConversation("conv:$deviceId")
    }

    suspend fun editMessage(messageId: String, newBody: String) {
        val clean = newBody.trim()
        if (clean.isNotEmpty()) db.messageDao().updateBody(messageId, clean)
    }

    suspend fun deleteMessage(messageId: String) {
        db.messageDao().deleteById(messageId)
    }

    suspend fun editGroupMessage(messageId: String, newBody: String) {
        val clean = newBody.trim()
        if (clean.isNotEmpty()) db.groupMessageDao().updateBody(messageId, clean)
    }

    suspend fun deleteGroupMessage(messageId: String) {
        db.groupMessageDao().deleteById(messageId)
    }

    suspend fun deleteTransfer(transferId: String) {
        db.transferItemDao().deleteForTransfer(transferId)
        db.transferDao().deleteByTransferId(transferId)
        db.messageDao().deleteByTransferId(transferId, "trmsg:$transferId")
    }

    companion object {
        fun encodeMemberIds(memberIds: List<String>): String =
            JSONArray(memberIds.distinct()).toString()

        fun parseMemberIds(json: String): List<String> = try {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
