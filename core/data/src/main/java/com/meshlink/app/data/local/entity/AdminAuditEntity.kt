package com.meshlink.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "admin_audit_log",
    indices = [
        Index("timestamp")
    ]
)
data class AdminAuditEntity(
    @PrimaryKey
    val id: String,
    val timestamp: Long,
    val action: String,
    val detail: String,
    val actor: String,
    val prevHash: String = "",
    val entryHash: String = "",
    val signature: String = ""
)
