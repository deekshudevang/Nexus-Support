package com.meshlink.app.mesh.routing

import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.Message
import com.meshlink.app.domain.model.NodeRole
import com.meshlink.app.domain.model.NodeStatus
import com.meshlink.app.mesh.transport.TransportType
import java.util.UUID
import org.json.JSONObject
import timber.log.Timber

/** Represents what [NearbyRepositoryImpl] should do after [MeshRouter] processes a packet. */
sealed class RoutingResult {
    /** Silently discard — duplicate or TTL exceeded. */
    object Drop : RoutingResult()

    /** Normal outcome: optional local delivery + zero or more forward targets. */
    data class Processed(
        // non-null = emit to UI
        val localMessage: Message?,
        // list of Nearby sends to execute
        val forwardTargets: List<ForwardTarget>
    ) : RoutingResult()

    /** Enqueued for store-and-forward delivery. */
    data class Queued(val messageId: String) : RoutingResult()

    /** Destination unknown and no public key available — cannot encrypt or queue. */
    data class UnknownDestination(val deviceId: String) : RoutingResult()
}

data class ForwardTarget(
    val endpointId: String,
    val packet: MeshPacket,
    val transportType: TransportType = TransportType.NEARBY,
    val pendingMessageId: String? = null
)

internal fun MeshPacket.toWireJson(): String {
    val sb = StringBuilder()
    sb.append("""{"messageId":"$messageId","senderId":"$senderId","receiverId":"$receiverId",""")
    sb.append(""""content":"${content.replace("\\", "\\\\").replace("\"", "\\\"")}",""")
    sb.append(""""timestamp":$timestamp,"type":"${type.name}",""")
    sb.append(""""originId":"$originId","finalDestId":"$finalDestId",""")
    sb.append(""""hopCount":$hopCount,"maxHops":$maxHops,"priority":$priority,""")
    val hist = routeHistory.joinToString(",") { "\"$it\"" }
    sb.append(""""routeHistory":[$hist],""")
    sb.append(""""senderName":"${senderName.replace("\\", "\\\\").replace("\"", "\\\"")}"}""")
    return sb.toString()
}

internal fun String.toMeshPacketOrNull(): MeshPacket? = try {
    val j = JSONObject(this)
    val histArray = j.optJSONArray("routeHistory")
    val history = buildList {
        if (histArray != null) {
            for (i in 0 until histArray.length()) {
                add(histArray.getString(i))
            }
        }
    }
    val type = MeshPacket.PacketType.valueOf(j.optString("type", "CHAT"))
    val defaultPriority = if (type == MeshPacket.PacketType.SOS) 10 else 0
    MeshPacket(
        messageId = j.optString("messageId", UUID.randomUUID().toString()),
        senderId = j.getString("senderId"),
        receiverId = j.getString("receiverId"),
        content = j.getString("content"),
        timestamp = j.getLong("timestamp"),
        type = type,
        originId = j.optString("originId", j.getString("senderId")),
        finalDestId = j.optString("finalDestId", j.getString("receiverId")),
        hopCount = j.optInt("hopCount", 0),
        maxHops = j.optInt("maxHops", 7),
        priority = j.optInt("priority", defaultPriority),
        routeHistory = history,
        senderName = j.optString("senderName", "")
    )
} catch (e: Exception) {
    Timber.d(e, "Ignoring malformed MeshPacket JSON")
    null
}

internal fun String.toNodeStatusOrNull(): NodeStatus? = try {
    val j = JSONObject(this)
    val role = try {
        NodeRole.valueOf(j.optString("role", "SURVIVOR"))
    } catch (_: Exception) {
        NodeRole.SURVIVOR
    }
    NodeStatus(
        deviceId = j.getString("deviceId"),
        displayName = j.optString("displayName", ""),
        role = role,
        batteryLevel = j.optInt("batteryLevel", 100),
        hasWater = j.optBoolean("hasWater", false),
        hasFood = j.optBoolean("hasFood", false),
        hasMedKit = j.optBoolean("hasMedKit", false),
        needsHelp = j.optBoolean("needsHelp", false),
        personCount = j.optInt("personCount", 1),
        latitude = j.optDouble("latitude", 0.0),
        longitude = j.optDouble("longitude", 0.0),
        timestamp = j.optLong("timestamp", System.currentTimeMillis())
    )
} catch (e: Exception) {
    Timber.d(e, "Ignoring malformed NodeStatus JSON")
    null
}
