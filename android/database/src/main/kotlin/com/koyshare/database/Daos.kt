package com.koyshare.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class DeviceLastMessage(
    val deviceId: String,
    val body: String,
    val messageType: String,
    val createdAt: Long,
)

@Dao
interface DeviceDao {
    @Query(
        """
        SELECT d.* FROM devices d
        LEFT JOIN (
            SELECT deviceId, MAX(createdAt) AS lastMsgAt
            FROM messages
            GROUP BY deviceId
        ) m ON d.id = m.deviceId
        ORDER BY COALESCE(m.lastMsgAt, 0) DESC,
                 (d.connectionStatus = 'online') DESC,
                 LOWER(d.deviceName) ASC,
                 d.id ASC
        """,
    )
    fun observeAll(): Flow<List<DeviceEntity>>

    @Query("SELECT * FROM devices WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DeviceEntity?

    @Query(
        """
        SELECT * FROM devices
        WHERE id != :newId
          AND connectionStatus = 'offline'
          AND LOWER(deviceName) = LOWER(:deviceName)
          AND LOWER(operatingSystem) = LOWER(:operatingSystem)
          AND networkAddress = :networkAddress
        """,
    )
    suspend fun findOfflineDuplicates(
        newId: String,
        deviceName: String,
        operatingSystem: String,
        networkAddress: String,
    ): List<DeviceEntity>

    @Query("SELECT * FROM devices WHERE trustStatus = 'trusted' ORDER BY deviceName ASC")
    suspend fun getTrusted(): List<DeviceEntity>

    @Query("SELECT * FROM devices ORDER BY lastSeen DESC")
    suspend fun getAll(): List<DeviceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(device: DeviceEntity)

    @Query("UPDATE devices SET trustStatus = :trustStatus, publicIdentity = CASE WHEN :fp != '' THEN :fp ELSE publicIdentity END WHERE id = :id")
    suspend fun updateTrust(id: String, trustStatus: String, fp: String = "")

    @Query("UPDATE devices SET connectionStatus = :status WHERE id = :id")
    suspend fun updateConnectionStatus(id: String, status: String)

    @Query("UPDATE devices SET connectionStatus = 'offline'")
    suspend fun markAllOffline()

    @Query("UPDATE devices SET deviceName = :name WHERE id = :id")
    suspend fun rename(id: String, name: String)

    @Query("DELETE FROM devices WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)
}

@Dao
interface ConversationDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(conversation: ConversationEntity)

    @Query("UPDATE conversations SET lastActivity = MAX(lastActivity, :ts) WHERE id = :id")
    suspend fun touch(id: String, ts: Long)

    @Query("DELETE FROM conversations WHERE deviceId IN (:deviceIds)")
    suspend fun deleteByDeviceIds(deviceIds: List<String>)
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt ASC LIMIT 300")
    fun observeForConversation(conversationId: String): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT m.deviceId, m.body, m.messageType, m.createdAt
        FROM messages m
        INNER JOIN (
            SELECT deviceId, MAX(createdAt) AS maxTs
            FROM messages
            GROUP BY deviceId
        ) latest ON m.deviceId = latest.deviceId AND m.createdAt = latest.maxTs
        """,
    )
    fun observeLatestPerDevice(): Flow<List<DeviceLastMessage>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: MessageEntity)

    @Query("UPDATE messages SET body = :body WHERE id = :id")
    suspend fun updateBody(id: String, body: String)

    @Query("UPDATE messages SET deviceId = :newId, conversationId = :newConvId WHERE deviceId = :oldId")
    suspend fun migrateDevice(oldId: String, newId: String, newConvId: String)

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM messages WHERE deviceId IN (:deviceIds)")
    suspend fun deleteByDeviceIds(deviceIds: List<String>)

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteForConversation(conversationId: String)

    @Query("DELETE FROM messages WHERE transferId = :transferId OR id = :msgId")
    suspend fun deleteByTransferId(transferId: String, msgId: String)

    @Query("SELECT * FROM messages WHERE deviceId = :deviceId AND direction = 'outgoing' AND messageType = 'text' AND status = 'pending' ORDER BY createdAt ASC")
    suspend fun getPendingOutgoingText(deviceId: String): List<MessageEntity>

    @Query("SELECT id FROM messages WHERE deviceId = :deviceId AND direction = 'incoming' AND messageType = 'text' AND status IN ('delivered', 'seen_pending') ORDER BY createdAt ASC")
    suspend fun getUnseenIncomingTextIds(deviceId: String): List<String>

    @Query("SELECT id FROM messages WHERE deviceId = :deviceId AND direction = 'incoming' AND messageType = 'text' AND status = 'seen_pending' ORDER BY createdAt ASC")
    suspend fun getSeenPendingIncomingTextIds(deviceId: String): List<String>

    @Query("SELECT COUNT(*) FROM messages WHERE deviceId = :deviceId AND messageType = 'text' AND ((direction = 'outgoing' AND status = 'pending') OR (direction = 'incoming' AND status = 'seen_pending'))")
    suspend fun countPendingSync(deviceId: String): Int

    @Query("UPDATE messages SET status = 'delivered' WHERE id IN (:ids) AND status = 'pending'")
    suspend fun markDelivered(ids: List<String>)

    @Query("UPDATE messages SET status = 'seen_pending' WHERE id IN (:ids) AND status = 'delivered'")
    suspend fun markSeenPending(ids: List<String>)

    @Query("UPDATE messages SET status = 'seen' WHERE id IN (:ids) AND status != 'seen'")
    suspend fun markSeen(ids: List<String>)

    @Query("SELECT * FROM messages ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getAllForBackup(limit: Int = 2000): List<MessageEntity>
}

@Dao
interface TransferDao {
    @Query("SELECT * FROM transfers ORDER BY createdAt DESC LIMIT 500")
    fun observeAll(): Flow<List<TransferEntity>>

    @Query("SELECT * FROM transfers WHERE sourceDevice = :deviceId OR destinationDevice = :deviceId ORDER BY createdAt DESC")
    fun observeForDevice(deviceId: String): Flow<List<TransferEntity>>

    @Query("SELECT * FROM transfers WHERE transferId = :transferId LIMIT 1")
    suspend fun getByTransferId(transferId: String): TransferEntity?

    @Query("SELECT * FROM transfers ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getAllForBackup(limit: Int = 1000): List<TransferEntity>

    @Query("UPDATE transfers SET sourceDevice = :newId WHERE sourceDevice = :oldId")
    suspend fun migrateSourceDevice(oldId: String, newId: String)

    @Query("UPDATE transfers SET destinationDevice = :newId WHERE destinationDevice = :oldId")
    suspend fun migrateDestinationDevice(oldId: String, newId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(transfer: TransferEntity)

    @Query("DELETE FROM transfers WHERE status IN ('completed', 'failed', 'cancelled', 'rejected')")
    suspend fun clearCompleted()

    @Query("DELETE FROM transfers")
    suspend fun clearAll()

    @Query("DELETE FROM transfers WHERE transferId = :transferId")
    suspend fun deleteByTransferId(transferId: String)
}

@Dao
interface TransferItemDao {
    @Query("SELECT * FROM transfer_items WHERE transferId = :transferId ORDER BY itemIndex ASC")
    suspend fun getForTransfer(transferId: String): List<TransferItemEntity>

    @Query(
        """
        SELECT ti.* FROM transfer_items ti
        INNER JOIN transfers t ON t.transferId = ti.transferId
        WHERE t.direction = 'incoming' AND ti.status = 'completed'
        ORDER BY ti.id DESC
        LIMIT 300
        """,
    )
    fun observeCompletedReceivedItems(): Flow<List<TransferItemEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<TransferItemEntity>)

    @Query("DELETE FROM transfer_items WHERE transferId = :transferId")
    suspend fun deleteForTransfer(transferId: String)
}

@Dao
interface DeviceGroupDao {
    @Query("SELECT * FROM device_groups ORDER BY updatedAt DESC, name ASC")
    fun observeAll(): Flow<List<DeviceGroupEntity>>

    @Query("SELECT * FROM device_groups WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DeviceGroupEntity?

    @Query("SELECT * FROM device_groups")
    suspend fun getAll(): List<DeviceGroupEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(group: DeviceGroupEntity)

    @Query("DELETE FROM device_groups WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("UPDATE device_groups SET updatedAt = MAX(updatedAt, :ts) WHERE id = :id")
    suspend fun touch(id: String, ts: Long)
}

@Dao
interface GroupMessageDao {
    @Query("SELECT * FROM group_messages WHERE groupId = :groupId ORDER BY createdAt ASC LIMIT 300")
    fun observeForGroup(groupId: String): Flow<List<GroupMessageEntity>>

    @Query("SELECT * FROM group_messages WHERE groupId = :groupId ORDER BY createdAt ASC LIMIT :limit")
    suspend fun getRecentForGroup(groupId: String, limit: Int = 50): List<GroupMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: GroupMessageEntity)

    @Query("UPDATE group_messages SET body = :body WHERE id = :id")
    suspend fun updateBody(id: String, body: String)

    @Query("DELETE FROM group_messages WHERE id = :id")
    suspend fun deleteById(id: String)
}
