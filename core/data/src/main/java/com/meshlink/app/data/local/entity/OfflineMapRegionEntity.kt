package com.meshlink.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "offline_map_regions",
    indices = [
        Index(value = ["status"]),
        Index(value = ["lastAccessedAt"])
    ]
)
data class OfflineMapRegionEntity(
    @PrimaryKey val id: String,              // e.g. cell_162_969_r20
    val cellId: String,                      // e.g. cell_162_969
    val displayName: String,                 // e.g. My Area (20 km) or Central Zone
    val radiusKm: Int,
    val status: String,                      // QUEUED | BUILDING | DOWNLOADING | PAUSED | READY | FAILED
    val bboxMinLat: Double,
    val bboxMinLon: Double,
    val bboxMaxLat: Double,
    val bboxMaxLon: Double,
    val fileName: String,
    @ColumnInfo(defaultValue = "0")
    val sizeBytes: Long = 0L,
    @ColumnInfo(defaultValue = "0")
    val downloadedBytes: Long = 0L,
    val sha256: String? = null,
    val etag: String? = null,
    val dataVersion: String = "india-v1",
    val createdAt: Long,
    val updatedAt: Long,
    val lastAccessedAt: Long,
    val expiresAt: Long? = null,
    val errorMessage: String? = null
)
