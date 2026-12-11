package com.meshlink.app.mesh.routing

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import com.meshlink.app.crypto.cipher.EciesService
import com.meshlink.app.domain.message.MessageContentMapper
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.MeshPacket.PacketType
import com.meshlink.app.domain.model.Message
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.MessageRepository
import com.meshlink.app.domain.repository.SosRepository
import org.json.JSONObject
import timber.log.Timber

/**
 * Handles local decryption, Room persistence, coordinate extraction,
 * SOS alarm notifications, and control-packet state updates (ACK, HEARTBEAT, STATUS_UPDATE).
 *
 * Holds no mutable in-memory collections; invoked on [kotlinx.coroutines.Dispatchers.IO]
 * from [MeshRouter.route].
 */
internal class IncomingPacketProcessor(
    private val context: Context,
    private val myDeviceId: String,
    private val notificationManager: NotificationManager,
    private val routingTable: RoutingTable,
    private val eciesService: EciesService,
    private val messageRepository: MessageRepository,
    private val deviceRepository: DeviceRepository,
    private val sosRepository: SosRepository?,
    private val queueCoordinator: PendingQueueCoordinator,
    private val clock: () -> Long
) {
    suspend fun decryptAndPersist(packet: MeshPacket): Message? {
        return when (packet.type) {
            PacketType.CHAT -> {
                // Direct CHAT relies on caller fromEndpointId for session key lookup; unmapped here.
                Timber.w("MeshRouter: no session key for CHAT from ${packet.originId}")
                null
            }

            PacketType.ROUTED_CHAT -> {
                val plaintext = eciesService.decryptFromBase64(packet.content) ?: run {
                    Timber.w("MeshRouter: ECIES decrypt failed for msg=${packet.messageId}")
                    return null
                }
                persistAndReturn(packet, plaintext)
            }

            PacketType.BROADCAST,
            PacketType.SOS -> persistAndReturn(packet, packet.content.toByteArray(Charsets.UTF_8))

            PacketType.ACK -> {
                handleAckPacket(packet.content)
                null
            }

            PacketType.HEARTBEAT -> {
                handleHeartbeatPacket(packet)
                null
            }

            PacketType.LOCATION_SYNC -> {
                Timber.d("MeshRouter: Received LOCATION_SYNC payload size=${packet.content.length}")
                null
            }

            PacketType.STATUS_UPDATE -> {
                handleStatusUpdatePacket(packet.content)
                null
            }

            else -> null
        }
    }

    private suspend fun handleAckPacket(ackedMessageId: String) {
        messageRepository.updateMessageStatus(ackedMessageId, 2)
        sosRepository?.recordHopAck(ackedMessageId, clock())
        queueCoordinator.clearPendingForAck(ackedMessageId)
    }

    private suspend fun handleHeartbeatPacket(packet: MeshPacket) {
        try {
            val j = JSONObject(packet.content)
            val battery = j.optInt("battery", 100)
            val nArr = j.optJSONArray("neighbors")
            val neighbors = buildList {
                if (nArr != null) {
                    for (i in 0 until nArr.length()) {
                        add(nArr.getString(i))
                    }
                }
            }
            routingTable.updateLinks(packet.originId, neighbors, battery)
        } catch (e: Exception) {
            Timber.w(e, "Failed to parse heartbeat payload")
        }
    }

    private fun handleStatusUpdatePacket(content: String) {
        try {
            val status = content.toNodeStatusOrNull()
            if (status != null) {
                routingTable.updateNodeStatus(status)
                Timber.i("MeshRouter: Updated status for ${status.deviceId} role=${status.role}")
            }
        } catch (e: Exception) {
            Timber.w(e, "Failed to parse STATUS_UPDATE payload")
        }
    }

    private suspend fun persistAndReturn(packet: MeshPacket, plaintext: ByteArray): Message {
        val msg = Message(
            id = packet.messageId,
            senderId = packet.originId,
            receiverId = myDeviceId,
            // Stored as plaintext for UI display (at-rest = disk encryption)
            ciphertext = plaintext,
            timestamp = packet.timestamp,
            delivered = true,
            senderName = packet.senderName,
            routeHistory = packet.routeHistory,
            isSos = packet.type == PacketType.SOS
        )
        messageRepository.insertMessage(msg)

        val contentStr = String(plaintext, Charsets.UTF_8).trim()
        val coords = extractCoordinates(contentStr)
        if (coords != null) {
            updateSenderLocationIfValid(packet.originId, coords.first, coords.second)
        }

        if (packet.senderName.isNotEmpty()) {
            val existingDevice = deviceRepository.getDeviceById(packet.originId)
            if (existingDevice != null && existingDevice.displayName != packet.senderName) {
                deviceRepository.updateDisplayName(packet.originId, packet.senderName)
            }
        }

        if (msg.isSos) {
            handleSosDeliveryMetadata(packet, plaintext, contentStr, coords)
        }

        return msg
    }

    private fun extractCoordinates(contentStr: String): Pair<Double, Double>? {
        var lat: Double? = null
        var lon: Double? = null

        if (contentStr.startsWith("{") && contentStr.endsWith("}")) {
            val jsonCoords = extractCoordinatesFromJson(contentStr)
            lat = jsonCoords?.first
            lon = jsonCoords?.second
        }

        if (lat == null || lon == null) {
            val urlCoords = extractCoordinatesFromMapsUrl(contentStr)
            if (urlCoords != null) {
                lat = urlCoords.first
                lon = urlCoords.second
            }
        }

        return if (lat != null && lon != null) lat to lon else null
    }

    private fun extractCoordinatesFromJson(contentStr: String): Pair<Double?, Double?>? = try {
        val json = JSONObject(contentStr)
        var lat: Double? = null
        var lon: Double? = null
        if (json.has("lat") || json.has("latitude")) {
            val parsedLat = if (json.has("lat")) json.optDouble("lat", Double.NaN) else json.optDouble("latitude", Double.NaN)
            if (!parsedLat.isNaN()) lat = parsedLat
        }
        if (json.has("lon") || json.has("longitude")) {
            val parsedLon = if (json.has("lon")) json.optDouble("lon", Double.NaN) else json.optDouble("longitude", Double.NaN)
            if (!parsedLon.isNaN()) lon = parsedLon
        }
        lat to lon
    } catch (e: Exception) {
        Timber.w(e, "MeshRouter: failed to parse JSON payload for location")
        null
    }

    private fun extractCoordinatesFromMapsUrl(contentStr: String): Pair<Double, Double>? {
        val mapsUrlPrefix = "https://maps.google.com/?q="
        val urlIndex = contentStr.indexOf(mapsUrlPrefix)
        if (urlIndex == -1) return null
        return try {
            val coords = contentStr.substring(urlIndex + mapsUrlPrefix.length).split(" ")[0].split(",")
            if (coords.size < 2) return null
            val lat = coords[0].trim().toDoubleOrNull()
            val lon = coords[1].trim().toDoubleOrNull()
            if (lat != null && lon != null) lat to lon else null
        } catch (e: Exception) {
            Timber.w(e, "MeshRouter: failed to parse location coordinates from URL")
            null
        }
    }

    private suspend fun updateSenderLocationIfValid(originId: String, lat: Double, lon: Double) {
        val isValidLat = !lat.isNaN() && !lat.isInfinite() && lat in -90.0..90.0
        val isValidLon = !lon.isNaN() && !lon.isInfinite() && lon in -180.0..180.0
        val isNullIsland = lat == 0.0 && lon == 0.0

        when {
            isValidLat && isValidLon && !isNullIsland -> {
                deviceRepository.updateLocation(originId, lat, lon)
                Timber.i("MeshRouter: extracted valid location for $originId -> $lat, $lon")
            }
            isNullIsland -> Timber.i("MeshRouter: ignored placeholder 0.0, 0.0 location for $originId")
            else -> Timber.w("MeshRouter: rejected out-of-bounds location for $originId -> $lat, $lon")
        }
    }

    private suspend fun handleSosDeliveryMetadata(
        packet: MeshPacket,
        plaintext: ByteArray,
        contentStr: String,
        coords: Pair<Double, Double>?
    ) {
        val isUnverifiedBeacon = packet.senderName == SosBeaconCorrelator.UNVERIFIED_BEACON_SENDER
        if (!isUnverifiedBeacon && packet.originId != myDeviceId) {
            persistPeerSos(packet, contentStr, coords)
        }
        if (!isUnverifiedBeacon) {
            postSosNotification(packet, plaintext)
        }
    }

    private suspend fun persistPeerSos(packet: MeshPacket, contentStr: String, coords: Pair<Double, Double>?) {
        val parsed = SosPacketData.fromJson(contentStr)
        val peerSos = if (parsed != null) {
            parsed.copy(
                uuid = packet.messageId,
                senderId = packet.originId,
                senderName = parsed.senderName.ifBlank { packet.senderName.ifBlank { packet.originId } },
                latitude = coords?.first ?: parsed.latitude,
                longitude = coords?.second ?: parsed.longitude,
                hopCount = packet.hopCount + 1,
                timestamp = packet.timestamp,
                status = SosPacketData.SosStatus.RELAYED
            )
        } else {
            SosPacketData(
                uuid = packet.messageId,
                senderId = packet.originId,
                senderName = packet.senderName.ifBlank { packet.originId },
                emergencyType = SosPacketData.EmergencyType.OTHER,
                severity = 5,
                latitude = coords?.first,
                longitude = coords?.second,
                message = contentStr,
                timestamp = packet.timestamp,
                hopCount = packet.hopCount + 1,
                status = SosPacketData.SosStatus.RELAYED
            )
        }
        try {
            sosRepository?.enqueueSos(peerSos)
        } catch (t: Throwable) {
            Timber.w(t, "MeshRouter: failed to persist peer SOS into sos_packets")
        }
    }

    private fun postSosNotification(packet: MeshPacket, plaintext: ByteArray) {
        val sender = packet.senderName.ifEmpty { "Unknown Peer" }
        val text = MessageContentMapper.mapPreview(
            rawText = String(plaintext, Charsets.UTF_8),
            isSos = true,
            id = packet.messageId
        )
        try {
            val notification = Notification.Builder(context, "sos_channel")
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("EMERGENCY SOS: $sender")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_ALARM)
                .setAutoCancel(true)
                .build()
            notificationManager.notify(packet.originId.hashCode(), notification)
        } catch (t: Throwable) {
            Timber.w(t, "MeshRouter: unable to post system notification")
        }
    }
}
