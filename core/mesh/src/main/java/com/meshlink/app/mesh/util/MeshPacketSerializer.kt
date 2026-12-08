package com.meshlink.app.mesh.util

import com.meshlink.app.domain.model.MeshPacket
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.util.UUID

const val MAX_PACKET_BYTES = 65_536 // 64 KB maximum packet frame size
const val MAX_ROUTE_HOPS = 32
const val MAX_JSON_NESTING_DEPTH = 64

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

fun MeshPacket.toBytes(): ByteArray {
    val histArray = JSONArray().also { arr -> routeHistory.take(MAX_ROUTE_HOPS).forEach { arr.put(it) } }
    val json = JSONObject().apply {
        put("messageId",    messageId)
        put("senderId",     senderId)
        put("receiverId",   receiverId)
        put("content",      content)
        put("timestamp",    timestamp)
        put("type",         type.name)
        // Phase 4 routing fields
        put("originId",     originId)
        put("finalDestId",  finalDestId)
        put("hopCount",     hopCount)
        put("maxHops",      maxHops.coerceAtMost(MAX_ROUTE_HOPS))
        put("priority",     priority)
        put("routeHistory", histArray)
        // User identity
        if (senderName.isNotEmpty()) put("senderName", senderName)
    }
    return json.toString().toByteArray(Charsets.UTF_8)
}

fun ByteArray.toMeshPacket(): MeshPacket? {
    if (size > MAX_PACKET_BYTES) {
        Timber.w("MeshPacket exceeds maximum frame size (%d > %d bytes); dropped for security", size, MAX_PACKET_BYTES)
        return null
    }
    if (exceedsJsonDepth(this)) {
        Timber.w("MeshPacket exceeds maximum JSON nesting depth (%d); dropped for security", MAX_JSON_NESTING_DEPTH)
        return null
    }
    return try {
        val json      = JSONObject(toString(Charsets.UTF_8))
        val histArray = json.optJSONArray("routeHistory")
        val history   = buildList {
            if (histArray != null) {
                val limit = histArray.length().coerceAtMost(MAX_ROUTE_HOPS)
                for (i in 0 until limit) {
                    val hop = histArray.optString(i, "")
                    if (hop.isNotEmpty()) add(hop)
                }
            }
        }
        val senderId  = json.getString("senderId")
        val receiverId = json.getString("receiverId")
        MeshPacket(
            messageId    = if (json.isNull("messageId")) UUID.randomUUID().toString() else json.optString("messageId", UUID.randomUUID().toString()),
            senderId     = senderId,
            receiverId   = receiverId,
            content      = json.getString("content"),
            timestamp    = json.getLong("timestamp"),
            type         = MeshPacket.PacketType.valueOf(json.optString("type", "CHAT")),
            // Phase 4 — fall back to Phase 3 values for backward compat with older peers
            originId     = if (json.isNull("originId")) senderId else json.optString("originId", senderId),
            finalDestId  = if (json.isNull("finalDestId")) receiverId else json.optString("finalDestId", receiverId),
            hopCount     = json.optInt("hopCount", 0).coerceAtLeast(0),
            maxHops      = json.optInt("maxHops", 7).coerceIn(0, MAX_ROUTE_HOPS),
            priority     = json.optInt("priority", 0),
            routeHistory = history,
            // User identity — backward compat: older peers won't send this field
            senderName   = if (json.isNull("senderName")) "" else json.optString("senderName", "")
        )
    } catch (e: Exception) {
        Timber.e(e, "Failed to deserialize MeshPacket")
        null
    }
}
