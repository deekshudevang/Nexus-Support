package com.meshlink.app.domain.model

data class QuarantinedSosBeacon(
    val id: String,
    val deviceIdHash: Int,
    val emergencyType: String,
    val severity: Int,
    val latitude: Double?,
    val longitude: Double?,
    val receivedAtMs: Long,
    val reason: String,
    val label: String = "Quarantined (Unauthenticated BLE)"
)
