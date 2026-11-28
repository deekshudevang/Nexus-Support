package com.meshlink.app.domain.message

import com.meshlink.app.domain.model.SosPacketData
import java.util.Locale

enum class DeliveryState {
    QUEUED,
    SENT,
    DELIVERED,
    ACKNOWLEDGED,
    FAILED;

    companion object {
        fun fromMessageFlags(status: Int, delivered: Boolean): DeliveryState = when {
            status < 0 -> FAILED
            status >= 2 -> ACKNOWLEDGED
            delivered -> DELIVERED
            status == 1 -> SENT
            else -> QUEUED
        }
    }
}

sealed interface MessageUiModel {
    val id: String
    val senderId: String
    val senderName: String
    val receiverId: String
    val timestamp: Long
    val deliveryState: DeliveryState
    val routeHistory: List<String>
    val isOutgoing: Boolean

    fun previewText(): String

    data class Chat(
        override val id: String,
        override val senderId: String,
        override val senderName: String,
        override val receiverId: String,
        override val timestamp: Long,
        override val deliveryState: DeliveryState,
        override val routeHistory: List<String>,
        override val isOutgoing: Boolean,
        val text: String,
        val isBroadcast: Boolean = false
    ) : MessageUiModel {
        override fun previewText(): String =
            if (isBroadcast) "Broadcast: ${text.trim()}".trim() else text.ifBlank { "Empty message" }
    }

    data class Sos(
        override val id: String,
        override val senderId: String,
        override val senderName: String,
        override val receiverId: String,
        override val timestamp: Long,
        override val deliveryState: DeliveryState,
        override val routeHistory: List<String>,
        override val isOutgoing: Boolean,
        val emergencyType: SosPacketData.EmergencyType,
        val severity: Int,
        val latitude: Double?,
        val longitude: Double?,
        val message: String,
        val hopCount: Int,
        val sosStatus: SosPacketData.SosStatus
    ) : MessageUiModel {
        val hasValidLocation: Boolean
            get() = latitude != null && longitude != null &&
                !latitude.isNaN() && !latitude.isInfinite() &&
                !longitude.isNaN() && !longitude.isInfinite() &&
                latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
                (latitude != 0.0 || longitude != 0.0)

        fun formattedLocation(): String = if (hasValidLocation) {
            String.format(Locale.US, "%.4f, %.4f", latitude, longitude)
        } else {
            "No location"
        }

        override fun previewText(): String {
            val detail = message.trim()
            return if (detail.isNotEmpty()) {
                "SOS ${emergencyType.name} (Sev $severity): $detail"
            } else {
                "SOS ${emergencyType.name} Alert (Sev $severity)"
            }
        }
    }

    data class Ack(
        override val id: String,
        override val senderId: String,
        override val senderName: String,
        override val receiverId: String,
        override val timestamp: Long,
        override val deliveryState: DeliveryState,
        override val routeHistory: List<String>,
        override val isOutgoing: Boolean,
        val acknowledgedMessageId: String,
        val statusLabel: String
    ) : MessageUiModel {
        override fun previewText(): String =
            if (acknowledgedMessageId.isNotBlank()) {
                "Delivery $statusLabel (${acknowledgedMessageId.take(8)})"
            } else {
                "Delivery $statusLabel"
            }
    }

    enum class SystemKind {
        HANDSHAKE,
        HEARTBEAT,
        STATUS_UPDATE,
        BROADCAST_NOTICE,
        INFO
    }

    data class System(
        override val id: String,
        override val senderId: String,
        override val senderName: String,
        override val receiverId: String,
        override val timestamp: Long,
        override val deliveryState: DeliveryState,
        override val routeHistory: List<String>,
        override val isOutgoing: Boolean,
        val kind: SystemKind,
        val title: String,
        val detail: String
    ) : MessageUiModel {
        override fun previewText(): String =
            if (detail.isNotBlank()) "$title: $detail" else title
    }

    data class Location(
        override val id: String,
        override val senderId: String,
        override val senderName: String,
        override val receiverId: String,
        override val timestamp: Long,
        override val deliveryState: DeliveryState,
        override val routeHistory: List<String>,
        override val isOutgoing: Boolean,
        val latitude: Double?,
        val longitude: Double?,
        val pointCount: Int,
        val accuracyMeters: Double?,
        val summary: String
    ) : MessageUiModel {
        val hasValidCoordinates: Boolean
            get() = latitude != null && longitude != null &&
                !latitude.isNaN() && !latitude.isInfinite() &&
                !longitude.isNaN() && !longitude.isInfinite() &&
                latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
                (latitude != 0.0 || longitude != 0.0)

        override fun previewText(): String = summary
    }

    data class Assignment(
        override val id: String,
        override val senderId: String,
        override val senderName: String,
        override val receiverId: String,
        override val timestamp: Long,
        override val deliveryState: DeliveryState,
        override val routeHistory: List<String>,
        override val isOutgoing: Boolean,
        val assignmentId: String,
        val incidentId: String,
        val callsign: String?,
        val priority: Int,
        val status: String,
        val title: String,
        val notes: String,
        val latitude: Double?,
        val longitude: Double?
    ) : MessageUiModel {
        override fun previewText(): String {
            val unit = callsign?.takeIf { it.isNotBlank() } ?: "Responder"
            val notePart = notes.trim().takeIf { it.isNotEmpty() }?.let { " - $it" } ?: ""
            return "Dispatch $unit ($status)$notePart"
        }
    }

    data class Unknown(
        override val id: String,
        override val senderId: String,
        override val senderName: String,
        override val receiverId: String,
        override val timestamp: Long,
        override val deliveryState: DeliveryState,
        override val routeHistory: List<String>,
        override val isOutgoing: Boolean,
        val fallbackMessage: String = "Unsupported message",
        val debugPayloadSummary: String? = null
    ) : MessageUiModel {
        override fun previewText(): String = fallbackMessage
    }
}
