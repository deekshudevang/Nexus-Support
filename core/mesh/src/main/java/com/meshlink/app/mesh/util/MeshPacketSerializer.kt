package com.meshlink.app.mesh.util

import com.google.protobuf.ByteString
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.mesh.wire.NexusWireProtos.CompactSosPayload
import com.meshlink.app.mesh.wire.NexusWireProtos.NexusWirePacket
import com.meshlink.app.mesh.wire.NexusWireProtos.WireContentEncoding
import com.meshlink.app.mesh.wire.NexusWireProtos.WirePacketType
import com.meshlink.app.mesh.wire.NexusWireProtos.WireSosEmergencyType
import com.meshlink.app.mesh.wire.NexusWireProtos.WireSosStatus
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

const val MAX_PACKET_BYTES = 65_536 // 64 KB maximum packet frame size
const val MAX_ROUTE_HOPS = 32
const val MAX_JSON_NESTING_DEPTH = 64

/** Frame prefix byte (`'N'`) distinguishing binary Nexus wire frames from JSON (`'{'`). */
const val WIRE_MAGIC_BYTE: Byte = 0x4E
const val WIRE_VERSION_PROTO_V1_BYTE: Byte = 0x01
const val WIRE_FRAGMENT_V1_BYTE: Byte = 0xF1.toByte()

enum class WireVersion(val capabilityCode: Int) {
    /** Legacy UTF-8 JSON packet format (supported for read-compat during Phase 2). */
    JSON_V0(1),

    /** Compact Protobuf-lite v1 packet format prefixed with `[0x4E, 0x01]`. */
    PROTO_V1(2);

    companion object {
        fun highestSupported(offeredCodes: Collection<Int>): WireVersion {
            return if (offeredCodes.contains(PROTO_V1.capabilityCode)) PROTO_V1 else JSON_V0
        }
    }
}

data class DecodedWirePacket(
    val packet: MeshPacket,
    val wireVersion: WireVersion,
    val contentEncoding: WireContentEncoding,
    val rawContentBytes: ByteArray,
    val offeredWireVersions: Set<Int> = emptySet()
)

private fun exceedsJsonDepth(utf8Bytes: ByteArray, maxDepth: Int = MAX_JSON_NESTING_DEPTH): Boolean {
    var depth = 0
    var inString = false
    var escaped = false
    for (b in utf8Bytes) {
        val ch = b.toInt() and 0xFF
        if (inString) {
            if (escaped) {
                escaped = false
            } else if (ch == '\\'.code) {
                escaped = true
            } else if (ch == '"'.code) {
                inString = false
            }
            continue
        }
        when (ch) {
            '"'.code -> inString = true
            '{'.code, '['.code -> {
                depth++
                if (depth > maxDepth) return true
            }
            '}'.code, ']'.code -> {
                if (depth > 0) depth--
            }
        }
    }
    return false
}

fun MeshPacket.toBytes(wireVersion: WireVersion = WireVersion.PROTO_V1): ByteArray = when (wireVersion) {
    WireVersion.PROTO_V1 -> toCompactBytes()
    WireVersion.JSON_V0 -> toJsonBytes()
}

fun MeshPacket.toJsonBytes(advertisedWireVersions: List<Int>? = null): ByteArray {
    val histArray = JSONArray().also { arr -> routeHistory.take(MAX_ROUTE_HOPS).forEach { arr.put(it) } }
    val json = JSONObject().apply {
        put("messageId", messageId)
        put("senderId", senderId)
        put("receiverId", receiverId)
        put("content", content)
        put("timestamp", timestamp)
        put("type", type.name)
        // Phase 4 routing fields
        put("originId", originId)
        put("finalDestId", finalDestId)
        put("hopCount", hopCount)
        put("maxHops", maxHops.coerceAtMost(MAX_ROUTE_HOPS))
        put("priority", priority)
        put("routeHistory", histArray)
        // User identity
        if (senderName.isNotEmpty()) put("senderName", senderName)
        if (!advertisedWireVersions.isNullOrEmpty()) {
            put("wireCaps", JSONArray(advertisedWireVersions))
        }
    }
    return json.toString().toByteArray(Charsets.UTF_8)
}

fun MeshPacket.toCompactBytes(): ByteArray {
    if (type == MeshPacket.PacketType.SOS) {
        val sos = SosPacketData.fromJson(content)
        if (sos != null) {
            val compactSos = encodeCompactSosPayload(
                sos = sos,
                envelopeSenderId = originId.ifEmpty { senderId },
                envelopeMessageId = messageId,
                envelopeTimestampMs = timestamp
            )
            return encodeCompactEnvelope(
                packet = this,
                rawContent = compactSos,
                contentEncoding = WireContentEncoding.WIRE_ENCODING_COMPACT_SOS_PROTO
            )
        }
    }
    return encodeCompactEnvelope(
        packet = this,
        rawContent = content.toByteArray(Charsets.UTF_8),
        contentEncoding = WireContentEncoding.WIRE_ENCODING_UTF8_TEXT
    )
}

fun encodeCompactEnvelope(packet: MeshPacket, rawContent: ByteArray, contentEncoding: WireContentEncoding): ByteArray {
    val builder = NexusWirePacket.newBuilder()
        .setType(packet.type.toWireType())
        .setSenderId(packet.senderId)
        .setReceiverId(packet.receiverId)
        .setTimestampMs(packet.timestamp.coerceAtLeast(0L))
        .setContentEncoding(contentEncoding)
        .setRawContent(ByteString.copyFrom(rawContent))

    val parsedUuid = runCatching { UUID.fromString(packet.messageId) }.getOrNull()
    if (parsedUuid != null) {
        builder.messageIdBytes = ByteString.copyFrom(uuidToBytes(parsedUuid))
    } else {
        builder.messageIdText = packet.messageId
    }

    if (packet.originId.isNotEmpty() && packet.originId != packet.senderId) {
        builder.originId = packet.originId
    }
    if (packet.finalDestId.isNotEmpty() && packet.finalDestId != packet.receiverId) {
        builder.finalDestId = packet.finalDestId
    }
    val boundedHopCount = packet.hopCount.coerceAtLeast(0)
    if (boundedHopCount != 0) builder.hopCount = boundedHopCount

    val boundedMaxHops = packet.maxHops.coerceIn(0, MAX_ROUTE_HOPS)
    if (boundedMaxHops != 7) {
        builder.maxHopsStored = boundedMaxHops + 1
    }
    if (packet.priority != 0) builder.priority = packet.priority
    if (packet.routeHistory.isNotEmpty()) {
        builder.addAllRouteHistory(packet.routeHistory.take(MAX_ROUTE_HOPS))
    }
    if (packet.senderName.isNotEmpty()) builder.senderName = packet.senderName

    val protoBytes = builder.build().toByteArray()
    val framed = ByteArray(2 + protoBytes.size)
    framed[0] = WIRE_MAGIC_BYTE
    framed[1] = WIRE_VERSION_PROTO_V1_BYTE
    System.arraycopy(protoBytes, 0, framed, 2, protoBytes.size)
    return framed
}

fun encodeCompactSosPayload(
    sos: SosPacketData,
    envelopeSenderId: String? = null,
    envelopeMessageId: String? = null,
    envelopeTimestampMs: Long? = null
): ByteArray {
    val builder = CompactSosPayload.newBuilder()
        .setEmergencyType(sos.emergencyType.toWireEmergencyType())
        .setSeverity(sos.severity.coerceIn(1, 10))

    if (sos.uuid != envelopeMessageId) {
        val parsedUuid = runCatching { UUID.fromString(sos.uuid) }.getOrNull()
        if (parsedUuid != null) {
            builder.uuidBytes = ByteString.copyFrom(uuidToBytes(parsedUuid))
        } else {
            builder.uuidText = sos.uuid
        }
    }
    if (sos.senderId.isNotEmpty() && sos.senderId != envelopeSenderId) {
        builder.senderId = sos.senderId
    }
    if (sos.senderName.isNotEmpty()) builder.senderName = sos.senderName
    if (sos.hasValidLocation && sos.latitude != null && sos.longitude != null) {
        builder.hasLocation = true
        builder.latitudeE7 = (sos.latitude!! * 10_000_000.0).roundToInt()
        builder.longitudeE7 = (sos.longitude!! * 10_000_000.0).roundToInt()
    }
    if (sos.message.isNotEmpty()) builder.message = sos.message
    if (envelopeTimestampMs == null || sos.timestamp != envelopeTimestampMs) {
        builder.timestampMs = sos.timestamp.coerceAtLeast(0L)
    }
    if (sos.hopCount > 0) builder.hopCount = sos.hopCount
    if (sos.status != SosPacketData.SosStatus.PENDING) {
        builder.status = sos.status.toWireStatus()
    }
    if (!sos.beaconKey.isNullOrBlank()) {
        builder.beaconKey = sos.beaconKey!!
    }
    return builder.build().toByteArray()
}

fun decodeCompactSosPayload(bytes: ByteArray, fallbackUuid: String, fallbackSenderId: String, fallbackTimestampMs: Long): SosPacketData? {
    return try {
        val proto = CompactSosPayload.parseFrom(bytes)
        val uuid = when {
            proto.uuidBytes.size() == 16 -> bytesToUuid(proto.uuidBytes.toByteArray()).toString()
            proto.uuidText.isNotEmpty() -> proto.uuidText
            else -> fallbackUuid
        }
        val senderId = proto.senderId.ifEmpty { fallbackSenderId }
        val lat = if (proto.hasLocation) proto.latitudeE7 / 10_000_000.0 else null
        val lon = if (proto.hasLocation) proto.longitudeE7 / 10_000_000.0 else null
        val validCoords = lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)
        SosPacketData(
            uuid = uuid,
            senderId = senderId,
            senderName = proto.senderName,
            emergencyType = proto.emergencyType.toDomainEmergencyType(),
            severity = proto.severity.takeIf { it > 0 } ?: 3,
            latitude = if (validCoords) lat else null,
            longitude = if (validCoords) lon else null,
            message = proto.message,
            timestamp = proto.timestampMs.takeIf { it > 0L } ?: fallbackTimestampMs,
            hopCount = proto.hopCount,
            status = proto.status.toDomainSosStatus(),
            beaconKey = proto.beaconKey.takeIf { it.isNotBlank() }
        )
    } catch (e: Exception) {
        Timber.w(e, "Failed to parse CompactSosPayload")
        null
    }
}

fun ByteArray.toMeshPacket(): MeshPacket? = decodeWirePacket()?.packet

fun ByteArray.decodeWirePacket(): DecodedWirePacket? {
    if (isEmpty()) return null
    if (size > MAX_PACKET_BYTES) {
        Timber.w("MeshPacket exceeds maximum frame size (%d > %d bytes); dropped for security", size, MAX_PACKET_BYTES)
        return null
    }
    if (this[0] == WIRE_MAGIC_BYTE) {
        if (size < 2 || this[1] != WIRE_VERSION_PROTO_V1_BYTE) {
            Timber.w("Unsupported or truncated binary Nexus wire frame version=0x%02X", if (size >= 2) this[1].toInt() and 0xFF else 0)
            return null
        }
        return decodeProtobufV1(copyOfRange(2, size))
    }
    return decodeJsonV0()
}

private fun decodeProtobufV1(protoBytes: ByteArray): DecodedWirePacket? {
    return try {
        val wire = NexusWirePacket.parseFrom(protoBytes)
        val packetType = wire.type.toDomainPacketType() ?: return null
        val senderId = wire.senderId
        val receiverId = wire.receiverId
        if (senderId.isEmpty() && receiverId.isEmpty()) return null

        val messageId = when {
            wire.messageIdBytes.size() == 16 -> bytesToUuid(wire.messageIdBytes.toByteArray()).toString()
            wire.messageIdText.isNotEmpty() -> wire.messageIdText
            else -> return null
        }

        val originId = wire.originId.ifEmpty { senderId }
        val finalDestId = wire.finalDestId.ifEmpty { receiverId }
        val maxHops = if (wire.maxHopsStored == 0) 7 else (wire.maxHopsStored - 1).coerceIn(0, MAX_ROUTE_HOPS)
        val rawContent = wire.rawContent.toByteArray()

        val textContent = when (wire.contentEncoding) {
            WireContentEncoding.WIRE_ENCODING_COMPACT_SOS_PROTO -> {
                val sos = decodeCompactSosPayload(
                    bytes = rawContent,
                    fallbackUuid = messageId,
                    fallbackSenderId = originId,
                    fallbackTimestampMs = wire.timestampMs.toLong()
                ) ?: return null
                sos.toJson()
            }
            WireContentEncoding.WIRE_ENCODING_UTF8_TEXT -> String(rawContent, Charsets.UTF_8)
            // Binary crypto envelope bytes (`AES_GCM_COMPACT_SOS`, `AES_GCM_RAW`, `ECIES_RAW`)
            // are preserved intact in `rawContentBytes` for transport decryption.
            else -> ""
        }

        val packet = MeshPacket(
            messageId = messageId,
            senderId = senderId,
            receiverId = receiverId,
            content = textContent,
            timestamp = wire.timestampMs.toLong(),
            type = packetType,
            originId = originId,
            finalDestId = finalDestId,
            hopCount = wire.hopCount.coerceAtLeast(0),
            maxHops = maxHops,
            priority = wire.priority,
            routeHistory = wire.routeHistoryList.take(MAX_ROUTE_HOPS),
            senderName = wire.senderName
        )
        DecodedWirePacket(
            packet = packet,
            wireVersion = WireVersion.PROTO_V1,
            contentEncoding = wire.contentEncoding,
            rawContentBytes = rawContent,
            offeredWireVersions = setOf(WireVersion.JSON_V0.capabilityCode, WireVersion.PROTO_V1.capabilityCode)
        )
    } catch (e: Exception) {
        Timber.e(e, "Failed to deserialize Protobuf v1 MeshPacket")
        null
    }
}

private fun ByteArray.decodeJsonV0(): DecodedWirePacket? {
    if (exceedsJsonDepth(this)) {
        Timber.w("MeshPacket exceeds maximum JSON nesting depth (%d); dropped for security", MAX_JSON_NESTING_DEPTH)
        return null
    }
    return try {
        val json = JSONObject(toString(Charsets.UTF_8))
        val histArray = json.optJSONArray("routeHistory")
        val history = buildList {
            if (histArray != null) {
                val limit = histArray.length().coerceAtMost(MAX_ROUTE_HOPS)
                for (i in 0 until limit) {
                    val hop = histArray.optString(i, "")
                    if (hop.isNotEmpty()) add(hop)
                }
            }
        }
        val capsArray = json.optJSONArray("wireCaps")
        val offeredCaps = buildSet {
            if (capsArray != null) {
                for (i in 0 until capsArray.length().coerceAtMost(8)) {
                    val cap = capsArray.optInt(i, -1)
                    if (cap > 0) add(cap)
                }
            }
        }
        val senderId = json.getString("senderId")
        val receiverId = json.getString("receiverId")
        val packet = MeshPacket(
            messageId = if (json.isNull(
                    "messageId"
                )
            ) {
                UUID.randomUUID().toString()
            } else {
                json.optString("messageId", UUID.randomUUID().toString())
            },
            senderId = senderId,
            receiverId = receiverId,
            content = json.getString("content"),
            timestamp = json.getLong("timestamp"),
            type = MeshPacket.PacketType.valueOf(json.optString("type", "CHAT")),
            originId = if (json.isNull("originId")) senderId else json.optString("originId", senderId),
            finalDestId = if (json.isNull("finalDestId")) receiverId else json.optString("finalDestId", receiverId),
            hopCount = json.optInt("hopCount", 0).coerceAtLeast(0),
            maxHops = json.optInt("maxHops", 7).coerceIn(0, MAX_ROUTE_HOPS),
            priority = json.optInt("priority", 0),
            routeHistory = history,
            senderName = if (json.isNull("senderName")) "" else json.optString("senderName", "")
        )
        DecodedWirePacket(
            packet = packet,
            wireVersion = WireVersion.JSON_V0,
            contentEncoding = WireContentEncoding.WIRE_ENCODING_UTF8_TEXT,
            rawContentBytes = packet.content.toByteArray(Charsets.UTF_8),
            offeredWireVersions = offeredCaps.ifEmpty { setOf(WireVersion.JSON_V0.capabilityCode) }
        )
    } catch (e: Exception) {
        Timber.e(e, "Failed to deserialize JSON v0 MeshPacket")
        null
    }
}

private fun uuidToBytes(uuid: UUID): ByteArray {
    val buf = ByteBuffer.allocate(16)
    buf.putLong(uuid.mostSignificantBits)
    buf.putLong(uuid.leastSignificantBits)
    return buf.array()
}

private fun bytesToUuid(bytes: ByteArray): UUID {
    val buf = ByteBuffer.wrap(bytes)
    return UUID(buf.long, buf.long)
}

private fun MeshPacket.PacketType.toWireType(): WirePacketType = when (this) {
    MeshPacket.PacketType.CHAT -> WirePacketType.WIRE_CHAT
    MeshPacket.PacketType.HANDSHAKE -> WirePacketType.WIRE_HANDSHAKE
    MeshPacket.PacketType.ROUTED_CHAT -> WirePacketType.WIRE_ROUTED_CHAT
    MeshPacket.PacketType.ACK -> WirePacketType.WIRE_ACK
    MeshPacket.PacketType.BROADCAST -> WirePacketType.WIRE_BROADCAST
    MeshPacket.PacketType.SOS -> WirePacketType.WIRE_SOS
    MeshPacket.PacketType.HEARTBEAT -> WirePacketType.WIRE_HEARTBEAT
    MeshPacket.PacketType.LOCATION_SYNC -> WirePacketType.WIRE_LOCATION_SYNC
    MeshPacket.PacketType.STATUS_UPDATE -> WirePacketType.WIRE_STATUS_UPDATE
}

private fun WirePacketType.toDomainPacketType(): MeshPacket.PacketType? = when (this) {
    WirePacketType.WIRE_CHAT -> MeshPacket.PacketType.CHAT
    WirePacketType.WIRE_HANDSHAKE -> MeshPacket.PacketType.HANDSHAKE
    WirePacketType.WIRE_ROUTED_CHAT -> MeshPacket.PacketType.ROUTED_CHAT
    WirePacketType.WIRE_ACK -> MeshPacket.PacketType.ACK
    WirePacketType.WIRE_BROADCAST -> MeshPacket.PacketType.BROADCAST
    WirePacketType.WIRE_SOS -> MeshPacket.PacketType.SOS
    WirePacketType.WIRE_HEARTBEAT -> MeshPacket.PacketType.HEARTBEAT
    WirePacketType.WIRE_LOCATION_SYNC -> MeshPacket.PacketType.LOCATION_SYNC
    WirePacketType.WIRE_STATUS_UPDATE -> MeshPacket.PacketType.STATUS_UPDATE
    else -> null
}

private fun SosPacketData.EmergencyType.toWireEmergencyType(): WireSosEmergencyType = when (this) {
    SosPacketData.EmergencyType.MEDICAL -> WireSosEmergencyType.WIRE_EMERGENCY_MEDICAL
    SosPacketData.EmergencyType.FIRE -> WireSosEmergencyType.WIRE_EMERGENCY_FIRE
    SosPacketData.EmergencyType.FLOOD -> WireSosEmergencyType.WIRE_EMERGENCY_FLOOD
    SosPacketData.EmergencyType.EARTHQUAKE -> WireSosEmergencyType.WIRE_EMERGENCY_EARTHQUAKE
    SosPacketData.EmergencyType.SECURITY -> WireSosEmergencyType.WIRE_EMERGENCY_SECURITY
    SosPacketData.EmergencyType.TRAPPED -> WireSosEmergencyType.WIRE_EMERGENCY_TRAPPED
    SosPacketData.EmergencyType.LOST -> WireSosEmergencyType.WIRE_EMERGENCY_LOST
    SosPacketData.EmergencyType.OTHER -> WireSosEmergencyType.WIRE_EMERGENCY_OTHER
}

private fun WireSosEmergencyType.toDomainEmergencyType(): SosPacketData.EmergencyType = when (this) {
    WireSosEmergencyType.WIRE_EMERGENCY_MEDICAL -> SosPacketData.EmergencyType.MEDICAL
    WireSosEmergencyType.WIRE_EMERGENCY_FIRE -> SosPacketData.EmergencyType.FIRE
    WireSosEmergencyType.WIRE_EMERGENCY_FLOOD -> SosPacketData.EmergencyType.FLOOD
    WireSosEmergencyType.WIRE_EMERGENCY_EARTHQUAKE -> SosPacketData.EmergencyType.EARTHQUAKE
    WireSosEmergencyType.WIRE_EMERGENCY_SECURITY -> SosPacketData.EmergencyType.SECURITY
    WireSosEmergencyType.WIRE_EMERGENCY_TRAPPED -> SosPacketData.EmergencyType.TRAPPED
    WireSosEmergencyType.WIRE_EMERGENCY_LOST -> SosPacketData.EmergencyType.LOST
    else -> SosPacketData.EmergencyType.OTHER
}

private fun SosPacketData.SosStatus.toWireStatus(): WireSosStatus = when (this) {
    SosPacketData.SosStatus.PENDING -> WireSosStatus.WIRE_SOS_PENDING
    SosPacketData.SosStatus.SENT -> WireSosStatus.WIRE_SOS_SENT
    SosPacketData.SosStatus.DELIVERED -> WireSosStatus.WIRE_SOS_DELIVERED
    SosPacketData.SosStatus.ACKNOWLEDGED -> WireSosStatus.WIRE_SOS_ACKNOWLEDGED
    SosPacketData.SosStatus.FAILED -> WireSosStatus.WIRE_SOS_FAILED
    SosPacketData.SosStatus.EXPIRED -> WireSosStatus.WIRE_SOS_EXPIRED
    SosPacketData.SosStatus.CANCELLED -> WireSosStatus.WIRE_SOS_CANCELLED
    SosPacketData.SosStatus.RELAYED -> WireSosStatus.WIRE_SOS_RELAYED
    SosPacketData.SosStatus.RESPONDED -> WireSosStatus.WIRE_SOS_RESPONDED
}

private fun WireSosStatus.toDomainSosStatus(): SosPacketData.SosStatus = when (this) {
    WireSosStatus.WIRE_SOS_SENT -> SosPacketData.SosStatus.SENT
    WireSosStatus.WIRE_SOS_DELIVERED -> SosPacketData.SosStatus.DELIVERED
    WireSosStatus.WIRE_SOS_ACKNOWLEDGED -> SosPacketData.SosStatus.ACKNOWLEDGED
    WireSosStatus.WIRE_SOS_FAILED -> SosPacketData.SosStatus.FAILED
    WireSosStatus.WIRE_SOS_EXPIRED -> SosPacketData.SosStatus.EXPIRED
    WireSosStatus.WIRE_SOS_CANCELLED -> SosPacketData.SosStatus.CANCELLED
    WireSosStatus.WIRE_SOS_RELAYED -> SosPacketData.SosStatus.RELAYED
    WireSosStatus.WIRE_SOS_RESPONDED -> SosPacketData.SosStatus.RESPONDED
    else -> SosPacketData.SosStatus.PENDING
}
