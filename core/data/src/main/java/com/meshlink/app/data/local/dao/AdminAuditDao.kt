package com.meshlink.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.meshlink.app.data.local.entity.AdminAuditEntity
import kotlinx.coroutines.flow.Flow

/**
 * Strictly append-only administrative audit log DAO.
 * Deletes and silent replacements are prohibited to preserve forensic integrity.
 */
@Dao
interface AdminAuditDao {
    @Query("SELECT * FROM admin_audit_log ORDER BY timestamp DESC LIMIT :limit")
    fun getRecent(limit: Int = 100): Flow<List<AdminAuditEntity>>

    @Query("SELECT * FROM admin_audit_log WHERE action = :action ORDER BY timestamp DESC LIMIT :limit")
    fun getByAction(action: String, limit: Int = 100): Flow<List<AdminAuditEntity>>

    @Query("SELECT * FROM admin_audit_log ORDER BY timestamp DESC LIMIT 1")
    suspend fun getLatestEntry(): AdminAuditEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entry: AdminAuditEntity)

    @Query("SELECT * FROM admin_audit_log ORDER BY timestamp ASC")
    suspend fun getAllEntries(): List<AdminAuditEntity>
}
