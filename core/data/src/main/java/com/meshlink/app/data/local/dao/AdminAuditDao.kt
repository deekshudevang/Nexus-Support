package com.meshlink.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.meshlink.app.data.local.entity.AdminAuditEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AdminAuditDao {
    @Query("SELECT * FROM admin_audit_log ORDER BY timestamp DESC LIMIT :limit")
    fun getRecent(limit: Int = 100): Flow<List<AdminAuditEntity>>

    @Query("SELECT * FROM admin_audit_log WHERE action = :action ORDER BY timestamp DESC LIMIT :limit")
    fun getByAction(action: String, limit: Int = 100): Flow<List<AdminAuditEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: AdminAuditEntity)

    @Query("SELECT * FROM admin_audit_log ORDER BY timestamp DESC")
    suspend fun getAllEntries(): List<AdminAuditEntity>

    @Query("DELETE FROM admin_audit_log WHERE timestamp < :cutoffTimestamp")
    suspend fun deleteOlderThan(cutoffTimestamp: Long): Int
}
