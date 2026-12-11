package com.meshlink.app.domain.message

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.meshlink.app.domain.model.Message
import com.meshlink.app.domain.model.SosPacketData
import java.util.Locale

/**
 * Pure, crash-safe parser/mapper from persistence [Message] records to typed [MessageUiModel].
 *
 * Guarantees:
 * - Never throws on malformed/corrupt/oversized inputs.
 * - Never returns raw JSON `{...}` for known or unknown structured payloads.
 * - Bounded LRU parse cache avoids repeated JSON deserialization during Compose recompositions.
 */
object MessageContentMapper {

    const val MAX_PARSE_BYTES = 32_768
    private const val CACHE_CAPACITY = 256

    private data class CacheKey(
        val id: String,
        val contentHash: Int,
        val status: Int,
        val delivered: Boolean,
        val isSos: Boolean,
        val isOutgoing: Boolean,
        val timestamp: Long
    )

    private val cacheLock = Any()
    private val parseCache = object : LinkedHashMap<CacheKey, MessageUiModel>(CACHE_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, MessageUiModel>?): Boolean = size > CACHE_CAPACITY
    }

    fun clearCache() {
        synchronized(cacheLock) { parseCache.clear() }
    }

    fun map(message: Message, localDeviceId: String): MessageUiModel {
        val isOutgoing = localDeviceId.isNotBlank() && message.senderId == localDeviceId
        val key = CacheKey(
            id = message.id,
            contentHash = message.ciphertext.contentHashCode(),
            status = message.status,
            delivered = message.delivered,
            isSos = message.isSos,
            isOutgoing = isOutgoing,
            timestamp = message.timestamp
        )
        synchronized(cacheLock) {
            parseCache[key]?.let { return it }
        }
        val mapped = mapUncached(message, isOutgoing)
        synchronized(cacheLock) {
            parseCache[key] = mapped
        }
        return mapped
    }

    fun mapPreview(rawText: String, isSos: Boolean = false, id: String = "preview"): String {
        val synthetic = Message(
            id = id,
            senderId = "",
            receiverId = "",
            ciphertext = rawText.toByteArray(Charsets.UTF_8),
            timestamp = 0L,
            delivered = false,
            isSos = isSos
        )
        return mapUncached(synthetic, isOutgoing = false).previewText()
    }

    private fun mapUncached(message: Message, isOutgoing: Boolean): MessageUiModel {
        val deliveryState = DeliveryState.fromMessageFlags(message.status, message.delivered)

        if (message.ciphertext.isEmpty()) {
            return MessageUiModel.Unknown(
                id = message.id,
                senderId = message.senderId,
                senderName = message.senderName,
                receiverId = message.receiverId,
                timestamp = message.timestamp,
                deliveryState = deliveryState,
                routeHistory = message.routeHistory,
                isOutgoing = isOutgoing,
                fallbackMessage = "Empty message",
                debugPayloadSummary = "0 bytes"
            )
        }

        if (message.ciphertext.size > MAX_PARSE_BYTES) {
            return MessageUiModel.Unknown(
                id = message.id,
                senderId = message.senderId,
                senderName = message.senderName,
                receiverId = message.receiverId,
                timestamp = message.timestamp,
                deliveryState = deliveryState,
                routeHistory = message.routeHistory,
                isOutgoing = isOutgoing,
                fallbackMessage = "Message too large to display (${message.ciphertext.size / 1024} KB)",
                debugPayloadSummary = "Payload size ${message.ciphertext.size} B exceeds $MAX_PARSE_BYTES B limit"
            )
        }

        val raw = runCatching { String(message.ciphertext, Charsets.UTF_8) }.getOrElse {
            return MessageUiModel.Unknown(
                id = message.id,
                senderId = message.senderId,
                senderName = message.senderName,
                receiverId = message.receiverId,
                timestamp = message.timestamp,
                deliveryState = deliveryState,
                routeHistory = message.routeHistory,
                isOutgoing = isOutgoing,
                fallbackMessage = "Corrupted or unreadable message",
                debugPayloadSummary = "UTF-8 decode error"
            )
        }

        if (isMostlyBinaryControl(raw)) {
            return MessageUiModel.Unknown(
                id = message.id,
                senderId = message.senderId,
                senderName = message.senderName,
                receiverId = message.receiverId,
                timestamp = message.timestamp,
                deliveryState = deliveryState,
                routeHistory = message.routeHistory,
                isOutgoing = isOutgoing,
                fallbackMessage = "Corrupted or unreadable message",
                debugPayloadSummary = "Binary/non-printable payload (${message.ciphertext.size} B)"
            )
        }

        val trimmed = raw.trim()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return parseStructuredJson(trimmed, message, deliveryState, isOutgoing, depth = 0)
        }

        if (message.isSos) {
            return MessageUiModel.Sos(
                id = message.id,
                senderId = message.senderId,
                senderName = message.senderName,
                receiverId = message.receiverId,
                timestamp = message.timestamp,
                deliveryState = deliveryState,
                routeHistory = message.routeHistory,
                isOutgoing = isOutgoing,
                emergencyType = SosPacketData.EmergencyType.OTHER,
                severity = 5,
                latitude = null,
                longitude = null,
                message = trimmed,
                hopCount = message.routeHistory.size,
                sosStatus = if (deliveryState == DeliveryState.ACKNOWLEDGED) {
                    SosPacketData.SosStatus.ACKNOWLEDGED
                } else {
                    SosPacketData.SosStatus.SENT
                }
            )
        }

        return MessageUiModel.Chat(
            id = message.id,
            senderId = message.senderId,
            senderName = message.senderName,
            receiverId = message.receiverId,
            timestamp = message.timestamp,
            deliveryState = deliveryState,
            routeHistory = message.routeHistory,
            isOutgoing = isOutgoing,
            text = raw
        )
    }

    private fun parseStructuredJson(
        trimmed: String,
        message: Message,
        deliveryState: DeliveryState,
        isOutgoing: Boolean,
        depth: Int
    ): MessageUiModel {
        val parsedElement: JsonElement = try {
            JsonParser.parseString(trimmed)
        } catch (t: Throwable) {
            return unknownFallback(message, deliveryState, isOutgoing, "Unsupported message", "Malformed JSON: ${t.javaClass.simpleName}")
        }

        if (parsedElement.isJsonArray) {
            return parseJsonArray(parsedElement.asJsonArray, message, deliveryState, isOutgoing)
        }
        if (!parsedElement.isJsonObject) {
            return unknownFallback(message, deliveryState, isOutgoing, "Unsupported message", "JSON non-object root")
        }

        val obj = parsedElement.asJsonObject
        val rawType = (
            obj.optString("type")
                ?: obj.optString("event_type")
                ?: obj.optString("packetType")
            )
            ?.uppercase(Locale.US)
            ?.trim()

        // Unwrap MeshPacket wrapper `{ "type": "...", "content": "..." }` cleanly (bounded recursion depth)
        val nestedContent = obj.optString("content")?.trim()
        if (depth < 2 && !nestedContent.isNullOrEmpty() && !rawType.isNullOrEmpty()) {
            if (nestedContent.startsWith("{") || nestedContent.startsWith("[")) {
                val inner = parseStructuredJson(nestedContent, message, deliveryState, isOutgoing, depth + 1)
                if (inner !is MessageUiModel.Unknown) return inner
            } else if (rawType == "CHAT" || rawType == "ROUTED_CHAT" || rawType == "BROADCAST") {
                return MessageUiModel.Chat(
                    id = message.id,
                    senderId = message.senderId,
                    senderName = obj.optString("senderName") ?: message.senderName,
                    receiverId = message.receiverId,
                    timestamp = message.timestamp,
                    deliveryState = deliveryState,
                    routeHistory = message.routeHistory,
                    isOutgoing = isOutgoing,
                    text = nestedContent,
                    isBroadcast = rawType == "BROADCAST"
                )
            } else if (rawType == "ACK") {
                return MessageUiModel.Ack(
                    id = message.id,
                    senderId = message.senderId,
                    senderName = message.senderName,
                    receiverId = message.receiverId,
                    timestamp = message.timestamp,
                    deliveryState = deliveryState,
                    routeHistory = message.routeHistory,
                    isOutgoing = isOutgoing,
                    acknowledgedMessageId = nestedContent,
                    statusLabel = "Acknowledged"
                )
            }
        }

        return when {
            rawType == "SOS" || rawType == "SOS.RECEIVED" || rawType == "INCIDENT.CREATED" ->
                buildSosFromJson(obj, trimmed, message, deliveryState, isOutgoing)

            rawType == "CHAT" || rawType == "ROUTED_CHAT" -> {
                val chatText = obj.optString("text") ?: obj.optString("message") ?: obj.optString("content")
                if (!chatText.isNullOrBlank()) {
                    MessageUiModel.Chat(
                        id = message.id,
                        senderId = message.senderId,
                        senderName = obj.optString("senderName") ?: message.senderName,
                        receiverId = message.receiverId,
                        timestamp = message.timestamp,
                        deliveryState = deliveryState,
                        routeHistory = message.routeHistory,
                        isOutgoing = isOutgoing,
                        text = sanitizePlainText(chatText)
                    )
                } else {
                    unknownFallback(message, deliveryState, isOutgoing, "Unsupported message", "CHAT JSON missing text")
                }
            }

            rawType == "BROADCAST" -> {
                val text = obj.optString("message") ?: obj.optString("text") ?: obj.optString("content")
                if (!text.isNullOrBlank()) {
                    MessageUiModel.Chat(
                        id = message.id,
                        senderId = message.senderId,
                        senderName = obj.optString("senderName") ?: message.senderName,
                        receiverId = message.receiverId,
                        timestamp = message.timestamp,
                        deliveryState = deliveryState,
                        routeHistory = message.routeHistory,
                        isOutgoing = isOutgoing,
                        text = sanitizePlainText(text),
                        isBroadcast = true
                    )
                } else {
                    MessageUiModel.System(
                        id = message.id,
                        senderId = message.senderId,
                        senderName = message.senderName,
                        receiverId = message.receiverId,
                        timestamp = message.timestamp,
                        deliveryState = deliveryState,
                        routeHistory = message.routeHistory,
                        isOutgoing = isOutgoing,
                        kind = MessageUiModel.SystemKind.BROADCAST_NOTICE,
                        title = "Broadcast Notice",
                        detail = "Mesh broadcast alert"
                    )
                }
            }

            rawType == "ACK" || obj.has("ackMessageId") || obj.has("ack_message_id") -> {
                val ackId = obj.optString("ackMessageId")
                    ?: obj.optString("ack_message_id")
                    ?: obj.optString("messageId")
                    ?: obj.optString("uuid")
                    ?: ""
                val st = obj.optString("status")?.lowercase(Locale.US)?.replaceFirstChar { it.uppercase() } ?: "Acknowledged"
                MessageUiModel.Ack(
                    id = message.id,
                    senderId = message.senderId,
                    senderName = message.senderName,
                    receiverId = message.receiverId,
                    timestamp = message.timestamp,
                    deliveryState = deliveryState,
                    routeHistory = message.routeHistory,
                    isOutgoing = isOutgoing,
                    acknowledgedMessageId = ackId,
                    statusLabel = st
                )
            }

            rawType == "HANDSHAKE" || rawType == "SYSTEM" -> {
                val event = obj.optString("event") ?: obj.optString("message") ?: "Session verified"
                val peer = obj.optString("senderName") ?: message.senderName
                val detail = if (peer.isNotBlank()) "$event ($peer)" else event
                MessageUiModel.System(
                    id = message.id,
                    senderId = message.senderId,
                    senderName = peer,
                    receiverId = message.receiverId,
                    timestamp = message.timestamp,
                    deliveryState = deliveryState,
                    routeHistory = message.routeHistory,
                    isOutgoing = isOutgoing,
                    kind = MessageUiModel.SystemKind.HANDSHAKE,
                    title = if (rawType == "HANDSHAKE") "Security Handshake" else "Mesh Notice",
                    detail = sanitizePlainText(detail)
                )
            }

            rawType == "HEARTBEAT" || (obj.has("battery") && obj.has("neighbors")) -> {
                val battery = obj.optInt("battery")
                val neighborsCount = obj.get("neighbors")?.takeIf { it.isJsonArray }?.asJsonArray?.size() ?: 0
                val batPart = if (battery != null) "Battery $battery%" else "Heartbeat"
                val linkPart = "$neighborsCount peer link${if (neighborsCount == 1) "" else "s"}"
                MessageUiModel.System(
                    id = message.id,
                    senderId = message.senderId,
                    senderName = message.senderName,
                    receiverId = message.receiverId,
                    timestamp = message.timestamp,
                    deliveryState = deliveryState,
                    routeHistory = message.routeHistory,
                    isOutgoing = isOutgoing,
                    kind = MessageUiModel.SystemKind.HEARTBEAT,
                    title = "Node Heartbeat",
                    detail = "$batPart, $linkPart"
                )
            }

            rawType == "ASSIGNMENT" || rawType == "ASSIGNMENT.DISPATCHED" ||
                obj.has("assignment_id") || obj.has("callsign") ||
                (obj.has("incident_id") && obj.has("responder_id")) -> {
                buildAssignmentFromJson(obj, message, deliveryState, isOutgoing)
            }

            rawType == "STATUS_UPDATE" || rawType == "INCIDENT.STATUS_CHANGED" ||
                (obj.has("from_status") && obj.has("to_status")) ||
                (obj.has("deviceId") && obj.has("role")) -> {
                buildStatusSystemFromJson(obj, message, deliveryState, isOutgoing)
            }

            rawType == "LOCATION_SYNC" || rawType == "LOCATION" ||
                (
                    (obj.has("latitude") || obj.has("lat")) && (obj.has("longitude") || obj.has("lon")) &&
                        !obj.has("emergencyType") && !obj.has("severity")
                    ) -> {
                buildLocationFromJson(obj, message, deliveryState, isOutgoing)
            }

            message.isSos || obj.has("emergencyType") || obj.has("emergency_type") ||
                (obj.has("severity") && (obj.has("uuid") || obj.has("beaconKey"))) -> {
                buildSosFromJson(obj, trimmed, message, deliveryState, isOutgoing)
            }

            else -> {
                val keys = obj.keySet().take(5).joinToString(", ")
                unknownFallback(
                    message,
                    deliveryState,
                    isOutgoing,
                    "Unsupported message",
                    "Keys: [$keys] (${trimmed.length} chars)"
                )
            }
        }
    }

    private fun parseJsonArray(arr: JsonArray, message: Message, deliveryState: DeliveryState, isOutgoing: Boolean): MessageUiModel {
        val count = arr.size()
        if (count == 0) {
            return unknownFallback(message, deliveryState, isOutgoing, "Unsupported message", "Empty JSON array")
        }
        val firstObj = arr.get(0)?.takeIf { it.isJsonObject }?.asJsonObject
        val lat = firstObj?.optCoordinate("latitude", "lat")
        val lon = firstObj?.optCoordinate("longitude", "lon")
        if (lat != null && lon != null) {
            val coordsText = String.format(Locale.US, "%.4f, %.4f", lat, lon)
            val summary = if (count == 1) "Location update: $coordsText" else "$count location points synced (latest $coordsText)"
            return MessageUiModel.Location(
                id = message.id,
                senderId = message.senderId,
                senderName = message.senderName,
                receiverId = message.receiverId,
                timestamp = message.timestamp,
                deliveryState = deliveryState,
                routeHistory = message.routeHistory,
                isOutgoing = isOutgoing,
                latitude = lat,
                longitude = lon,
                pointCount = count,
                accuracyMeters = firstObj.optDouble("accuracy"),
                summary = summary
            )
        }
        return unknownFallback(message, deliveryState, isOutgoing, "Unsupported message", "JSON array ($count items)")
    }

    private fun buildSosFromJson(
        obj: JsonObject,
        rawJson: String,
        message: Message,
        deliveryState: DeliveryState,
        isOutgoing: Boolean
    ): MessageUiModel.Sos {
        val parsed = SosPacketData.fromJson(rawJson)
        val eTypeStr = obj.optString("emergencyType") ?: obj.optString("emergency_type")
        val eType = parsed?.emergencyType ?: runCatching {
            SosPacketData.EmergencyType.valueOf((eTypeStr ?: "OTHER").uppercase(Locale.US))
        }.getOrDefault(SosPacketData.EmergencyType.OTHER)
        val sev = (obj.optInt("severity") ?: parsed?.severity ?: 3).coerceIn(1, 10)
        val lat = obj.optCoordinate("latitude", "lat") ?: parsed?.latitude
        val lon = obj.optCoordinate("longitude", "lon") ?: parsed?.longitude
        val body = sanitizePlainText(obj.optString("message") ?: parsed?.message ?: "")
        val hops = obj.optInt("hopCount") ?: obj.optInt("hop_count") ?: parsed?.hopCount ?: message.routeHistory.size
        val sosStatus = SosPacketData.SosStatus.fromString(obj.optString("status") ?: parsed?.status?.name)
        val senderName = obj.optString("senderName") ?: parsed?.senderName ?: message.senderName

        return MessageUiModel.Sos(
            id = message.id,
            senderId = obj.optString("senderId") ?: message.senderId,
            senderName = senderName,
            receiverId = message.receiverId,
            timestamp = message.timestamp,
            deliveryState = deliveryState,
            routeHistory = message.routeHistory,
            isOutgoing = isOutgoing,
            emergencyType = eType,
            severity = sev,
            latitude = lat,
            longitude = lon,
            message = body,
            hopCount = hops,
            sosStatus = sosStatus
        )
    }

    private fun buildAssignmentFromJson(
        obj: JsonObject,
        message: Message,
        deliveryState: DeliveryState,
        isOutgoing: Boolean
    ): MessageUiModel.Assignment {
        val assignId = obj.optString("assignment_id") ?: obj.optString("id") ?: message.id
        val incId = obj.optString("incident_id") ?: obj.optString("sos_id") ?: ""
        val callsign = obj.optString("callsign") ?: obj.optString("responder_name")
        val priority = obj.optInt("priority") ?: 3
        val status = obj.optString("status") ?: "DISPATCHED"
        val title = obj.optString("title") ?: "Dispatch Assignment"
        val notes = sanitizePlainText(obj.optString("notes") ?: obj.optString("message") ?: "")
        val lat = obj.optCoordinate("latitude", "lat")
        val lon = obj.optCoordinate("longitude", "lon")

        return MessageUiModel.Assignment(
            id = message.id,
            senderId = message.senderId,
            senderName = obj.optString("senderName") ?: message.senderName,
            receiverId = message.receiverId,
            timestamp = message.timestamp,
            deliveryState = deliveryState,
            routeHistory = message.routeHistory,
            isOutgoing = isOutgoing,
            assignmentId = assignId,
            incidentId = incId,
            callsign = callsign,
            priority = priority,
            status = status,
            title = sanitizePlainText(title),
            notes = notes,
            latitude = lat,
            longitude = lon
        )
    }

    private fun buildStatusSystemFromJson(
        obj: JsonObject,
        message: Message,
        deliveryState: DeliveryState,
        isOutgoing: Boolean
    ): MessageUiModel.System {
        val fromStatus = obj.optString("from_status")
        val toStatus = obj.optString("to_status")
        val role = obj.optString("role")
        val status = obj.optString("status")
        val battery = obj.optInt("batteryLevel") ?: obj.optInt("battery_level")
        val reason = obj.optString("reason") ?: obj.optString("notes")

        val detail = when {
            !fromStatus.isNullOrBlank() && !toStatus.isNullOrBlank() ->
                listOfNotNull("Status $fromStatus -> $toStatus", reason?.takeIf { it.isNotBlank() }).joinToString(" | ")
            !role.isNullOrBlank() -> {
                val base = listOfNotNull(
                    role.uppercase(Locale.US),
                    status?.takeIf { it.isNotBlank() },
                    battery?.let { "$it% battery" }
                ).joinToString(" | ")
                sanitizePlainText(base)
            }
            else -> sanitizePlainText(status ?: reason ?: "Status updated")
        }

        return MessageUiModel.System(
            id = message.id,
            senderId = message.senderId,
            senderName = message.senderName,
            receiverId = message.receiverId,
            timestamp = message.timestamp,
            deliveryState = deliveryState,
            routeHistory = message.routeHistory,
            isOutgoing = isOutgoing,
            kind = MessageUiModel.SystemKind.STATUS_UPDATE,
            title = "Status Update",
            detail = detail
        )
    }

    private fun buildLocationFromJson(
        obj: JsonObject,
        message: Message,
        deliveryState: DeliveryState,
        isOutgoing: Boolean
    ): MessageUiModel.Location {
        val lat = obj.optCoordinate("latitude", "lat")
        val lon = obj.optCoordinate("longitude", "lon")
        val accuracy = obj.optDouble("accuracy")
        val valid = lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0 && (lat != 0.0 || lon != 0.0)
        val summary = if (valid) {
            val accSuffix = accuracy?.let { String.format(Locale.US, " (+/-%.0fm)", it) } ?: ""
            String.format(Locale.US, "Location shared: %.4f, %.4f%s", lat, lon, accSuffix)
        } else {
            "Location update (GPS unavailable)"
        }
        return MessageUiModel.Location(
            id = message.id,
            senderId = message.senderId,
            senderName = message.senderName,
            receiverId = message.receiverId,
            timestamp = message.timestamp,
            deliveryState = deliveryState,
            routeHistory = message.routeHistory,
            isOutgoing = isOutgoing,
            latitude = if (valid) lat else null,
            longitude = if (valid) lon else null,
            pointCount = if (valid) 1 else 0,
            accuracyMeters = accuracy,
            summary = summary
        )
    }

    private fun unknownFallback(
        message: Message,
        deliveryState: DeliveryState,
        isOutgoing: Boolean,
        fallbackMessage: String,
        debugSummary: String
    ) = MessageUiModel.Unknown(
        id = message.id,
        senderId = message.senderId,
        senderName = message.senderName,
        receiverId = message.receiverId,
        timestamp = message.timestamp,
        deliveryState = deliveryState,
        routeHistory = message.routeHistory,
        isOutgoing = isOutgoing,
        fallbackMessage = fallbackMessage,
        debugPayloadSummary = debugSummary
    )

    private fun sanitizePlainText(value: String): String = value.trim().let { if (it.startsWith("{") || it.startsWith("[")) "" else it }

    private fun isMostlyBinaryControl(text: String): Boolean {
        if (text.isEmpty()) return false
        var weird = 0
        val sampleLen = minOf(text.length, 512)
        for (i in 0 until sampleLen) {
            val ch = text[i]
            val code = ch.code
            val isControl = code < 0x20 && ch != '\n' && ch != '\r' && ch != '\t'
            if (isControl || ch == '\uFFFD') weird++
        }
        return weird * 5 > sampleLen
    }

    private fun JsonObject.optString(key: String): String? {
        val el = get(key) ?: return null
        if (el.isJsonNull || !el.isJsonPrimitive) return null
        return runCatching { el.asString }.getOrNull()
    }

    private fun JsonObject.optInt(key: String): Int? {
        val el = get(key) ?: return null
        if (el.isJsonNull || !el.isJsonPrimitive) return null
        return runCatching { el.asInt }.getOrNull()
    }

    private fun JsonObject.optDouble(key: String): Double? {
        val el = get(key) ?: return null
        if (el.isJsonNull || !el.isJsonPrimitive) return null
        return runCatching { el.asDouble }.getOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() }
    }

    private fun JsonObject.optCoordinate(primary: String, fallback: String): Double? = optDouble(primary) ?: optDouble(fallback)
}
