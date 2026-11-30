package com.meshlink.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "known_devices")
data class KnownDeviceEntity(
    @PrimaryKey val deviceId: String,
    val displayName: String,
    val publicKey: ByteArray,
    val lastSeen: Long,
    val lastLatitude: Double? = null,
    val lastLongitude: Double? = null,
    val isVerified: Boolean = false
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is KnownDeviceEntity) return false
        return deviceId == other.deviceId &&
            displayName == other.displayName &&
            publicKey.contentEquals(other.publicKey) &&
            lastSeen == other.lastSeen &&
            lastLatitude == other.lastLatitude &&
            lastLongitude == other.lastLongitude &&
            isVerified == other.isVerified
    }

    override fun hashCode(): Int {
        var result = deviceId.hashCode()
        result = 31 * result + displayName.hashCode()
        result = 31 * result + publicKey.contentHashCode()
        result = 31 * result + lastSeen.hashCode()
        result = 31 * result + (lastLatitude?.hashCode() ?: 0)
        result = 31 * result + (lastLongitude?.hashCode() ?: 0)
        result = 31 * result + isVerified.hashCode()
        return result
    }
}
