package com.meshlink.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.meshlink.app.data.local.entity.SosPacketEntity
import kotlinx.coroutines.flow.Flow

/**
 * DAO for structured SOS packet storage.
 * Inspired by RESCUE-MESH's SosPacketDao.
 */
@Dao
interface SosPacketDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(packet: SosPacketEntity)

    @Query("SELECT * FROM sos_packets ORDER BY timestamp DESC")
    fun getAll(): Flow<List<SosPacketEntity>>

    @Query("SELECT * FROM sos_packets ORDER BY timestamp DESC")
    suspend fun getAllPacketsBlocking(): List<SosPacketEntity>

    @Query("SELECT * FROM sos_packets WHERE emergencyType = :type ORDER BY timestamp DESC")
    fun getByEmergencyType(type: String): Flow<List<SosPacketEntity>>

    @Query("SELECT * FROM sos_packets WHERE senderId = :senderId ORDER BY timestamp DESC")
    fun getBySender(senderId: String): Flow<List<SosPacketEntity>>

    @Query("UPDATE sos_packets SET status = :status WHERE uuid = :uuid")
    suspend fun updateStatus(uuid: String, status: String)

    @Query("UPDATE sos_packets SET status = :status WHERE uuid = :uuid AND status NOT IN ('DELIVERED', 'ACKNOWLEDGED', 'RESPONDED')")
    suspend fun updateStatusIfNotTerminal(uuid: String, status: String)

    @Query(
        "UPDATE sos_packets SET latitude = :latitude, longitude = :longitude, message = :message, cloudSynced = 0 " +
            "WHERE uuid = :uuid AND status NOT IN ('CANCELLED', 'EXPIRED')"
    )
    suspend fun updateCoordinatesIfActive(uuid: String, latitude: Double, longitude: Double, message: String): Int

    @Query(
        "UPDATE sos_packets SET " +
            "hopAckAt = COALESCE(hopAckAt, :timestampMs), " +
            "status = CASE WHEN status IN ('PENDING', 'SENT', 'FAILED') THEN 'ACKNOWLEDGED' ELSE status END " +
            "WHERE uuid = :uuid"
    )
    suspend fun recordHopAck(uuid: String, timestampMs: Long): Int

    @Query(
        "UPDATE sos_packets SET " +
            "gatewayAckAt = COALESCE(gatewayAckAt, :timestampMs), " +
            "cloudSynced = 1, " +
            "status = CASE WHEN status IN ('PENDING', 'SENT', 'RELAYED', 'FAILED', 'ACKNOWLEDGED') THEN 'DELIVERED' ELSE status END " +
            "WHERE uuid = :uuid"
    )
    suspend fun recordGatewayAck(uuid: String, timestampMs: Long): Int

    @Query(
        "UPDATE sos_packets SET " +
            "responderAckAt = COALESCE(responderAckAt, :timestampMs), " +
            "cloudSynced = 1, " +
            "status = CASE WHEN status NOT IN ('CANCELLED', 'EXPIRED') THEN 'RESPONDED' ELSE status END " +
            "WHERE uuid = :uuid"
    )
    suspend fun recordResponderAck(uuid: String, timestampMs: Long): Int

    @Query("SELECT * FROM sos_packets WHERE senderId = :senderId AND responderAckAt IS NULL AND status NOT IN ('CANCELLED', 'EXPIRED')")
    suspend fun getAwaitingResponderAck(senderId: String): List<SosPacketEntity>

    @Query("DELETE FROM sos_packets WHERE timestamp < :cutoffTimestamp")
    suspend fun deleteOlderThan(cutoffTimestamp: Long)

    @Query("SELECT * FROM sos_packets WHERE uuid = :uuid LIMIT 1")
    suspend fun getByUuid(uuid: String): SosPacketEntity?

    @Query(
        "SELECT * FROM sos_packets WHERE senderId = :senderId " +
            "AND (status = 'PENDING' OR status = 'SENT' OR (status = 'FAILED' AND cloudSynced = 0)) " +
            "ORDER BY timestamp DESC LIMIT 1"
    )
    suspend fun getActiveLocal(senderId: String): SosPacketEntity?

    @Query(
        "SELECT * FROM sos_packets WHERE senderId = :senderId " +
            "AND (status = 'PENDING' OR status = 'SENT' OR (status = 'FAILED' AND cloudSynced = 0)) " +
            "ORDER BY timestamp DESC LIMIT 1"
    )
    fun getActiveLocalFlow(senderId: String): Flow<SosPacketEntity?>

    @Query("DELETE FROM sos_packets WHERE uuid = :uuid")
    suspend fun deleteByUuid(uuid: String)

    @Query("SELECT COUNT(*) FROM sos_packets")
    suspend fun getTotalCount(): Int

    @Query(
        "DELETE FROM sos_packets WHERE uuid IN (" +
            "SELECT uuid FROM sos_packets " +
            "WHERE cloudSynced = 1 AND status NOT IN ('PENDING', 'SENT') " +
            "ORDER BY timestamp ASC LIMIT :count)"
    )
    suspend fun deleteOldest(count: Int)

    @Query("SELECT COUNT(*) FROM sos_packets WHERE status = 'PENDING' OR status = 'RELAYED'")
    fun getActiveCount(): Flow<Int>

    @Query("UPDATE sos_packets SET cloudSynced = 1 WHERE uuid = :uuid")
    suspend fun markCloudSynced(uuid: String)

    @Query(
        "SELECT COUNT(*) FROM sos_packets " +
            "WHERE cloudSynced = 0 AND status != 'DELIVERED' AND status != 'RESPONDED' " +
            "AND status != 'CANCELLED' AND status != 'EXPIRED'"
    )
    fun getPendingCloudSyncCountFlow(): Flow<Int>
}
