package com.meshlink.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.meshlink.app.data.local.entity.OfflineMapRegionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface OfflineMapRegionDao {

    @Query("SELECT * FROM offline_map_regions ORDER BY lastAccessedAt DESC")
    fun getAllRegionsFlow(): Flow<List<OfflineMapRegionEntity>>

    @Query("SELECT * FROM offline_map_regions WHERE status = 'READY' ORDER BY lastAccessedAt DESC")
    suspend fun getReadyRegions(): List<OfflineMapRegionEntity>

    @Query("SELECT * FROM offline_map_regions ORDER BY lastAccessedAt DESC")
    suspend fun getAllRegions(): List<OfflineMapRegionEntity>

    @Query("SELECT * FROM offline_map_regions WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): OfflineMapRegionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(region: OfflineMapRegionEntity)

    @Query("UPDATE offline_map_regions SET status = :status, downloadedBytes = :downloadedBytes, updatedAt = :updatedAt, errorMessage = :error WHERE id = :id")
    suspend fun updateProgress(
        id: String,
        status: String,
        downloadedBytes: Long,
        updatedAt: Long,
        error: String? = null
    )

    @Query("UPDATE offline_map_regions SET lastAccessedAt = :accessedAt WHERE id = :id")
    suspend fun touchLastAccessed(id: String, accessedAt: Long)

    @Query("DELETE FROM offline_map_regions WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT * FROM offline_map_regions WHERE status = 'READY' ORDER BY lastAccessedAt ASC")
    suspend fun getReadyOldestFirst(): List<OfflineMapRegionEntity>
}
