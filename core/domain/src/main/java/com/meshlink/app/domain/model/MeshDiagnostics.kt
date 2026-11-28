package com.meshlink.app.domain.model

/**
 * Pending Nearby Connections approval surfaced to the user so neither side
 * auto-accepts in release builds without verifying the peer and auth token.
 */
data class PendingConnectionRequest(
    val endpointId: String,
    val endpointName: String,
    val authDigits: String,
    val isIncoming: Boolean,
    val timestampMs: Long
)

enum class MeshErrorCode {
    BLUETOOTH_OFF,
    WIFI_OFF,
    LOCATION_OFF,
    PERMISSIONS_MISSING,
    PERMISSIONS_PERMANENTLY_DENIED,
    PLAY_SERVICES_UNAVAILABLE,
    DEVICE_NOT_DISCOVERED,
    CONNECTION_REJECTED,
    CONNECTION_TIMEOUT,
    HANDSHAKE_TIMEOUT,
    CONNECTION_LOST,
    TRANSMISSION_FAILED,
    DECRYPTION_FAILED,
    INVALID_OR_OVERSIZED_PACKET,
    REPLAYED_MESSAGE,
    UNAUTHENTICATED_PEER,
    ADVERTISING_FAILED,
    DISCOVERY_FAILED,
    UNKNOWN
}

data class MeshErrorEvent(
    val timestampMs: Long,
    val code: MeshErrorCode,
    val userMessage: String,
    val endpointId: String? = null,
    val detail: String = ""
)

data class MeshDiagnosticsSnapshot(
    val localDeviceId: String = "",
    val localDisplayName: String = "",
    val isAdvertising: Boolean = false,
    val isDiscovering: Boolean = false,
    val messagesSentCount: Int = 0,
    val messagesReceivedCount: Int = 0,
    val lastReceivedSosSummary: String? = null,
    val recentErrors: List<MeshErrorEvent> = emptyList(),
    val recentLogs: List<String> = emptyList()
)
