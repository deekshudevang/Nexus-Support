package com.meshlink.app.mesh.repository

import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.MeshErrorCode
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.mesh.routing.ForwardTarget
import com.meshlink.app.mesh.routing.MeshRouter
import com.meshlink.app.mesh.routing.RoutingResult
import com.meshlink.app.mesh.transport.MeshtasticTransport
import com.meshlink.app.mesh.transport.SosBeaconAdvertiser
import com.meshlink.app.mesh.transport.SosBeaconAuthenticator
import com.meshlink.app.mesh.transport.SosBeaconCodec
import com.meshlink.app.mesh.transport.SosBeaconKeyStore
import com.meshlink.app.mesh.transport.SosNonceGenerator
import com.meshlink.app.mesh.util.NexusMeshLogger
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import timber.log.Timber

/**
 * Handles SOS construction, BLE beacon advertising/verification routing, and LoRa relay
 * fallback cleanly separated from connection lifecycle state in [NearbyRepositoryImpl].
 */
internal class NearbySosCoordinator(
    private val localDeviceId: String,
    private val meshRouter: MeshRouter,
    private val meshtasticTransport: MeshtasticTransport,
    private val sosBeaconAdvertiser: SosBeaconAdvertiser,
    private val sosNonceGenerator: SosNonceGenerator,
    private val sosBeaconKeyStore: SosBeaconKeyStore,
    private val sosBeaconAuthenticator: SosBeaconAuthenticator,
    private val meshLogger: NexusMeshLogger,
    private val scope: CoroutineScope,
    private val connectionStates: () -> Map<String, ConnectionState>,
    private val getConnectedPeers: () -> Map<String, String>,
    private val dispatchTarget: (ForwardTarget) -> Unit,
    private val handleRoutingResult: (RoutingResult, MeshPacket, String) -> Unit,
    private val emitIncomingPacket: suspend (MeshPacket) -> Unit,
    private val recordError: (MeshErrorCode, String, String?, String, Throwable?) -> Unit,
) {
    suspend fun processDetectedBeacon(beacon: SosBeaconCodec.SosBeacon) {
        when (val outcome = sosBeaconAuthenticator.verifyAndClassify(beacon)) {
            is SosBeaconAuthenticator.VerificationOutcome.Verified -> {
                val beaconJson = if (beacon.hasValidLocation && beacon.latitude != null && beacon.longitude != null) {
                    """{"emergencyType": "${beacon.emergencyType.name}", "severity": ${beacon.severity}, "lat": ${beacon.latitude}, "lon": ${beacon.longitude}, "verifiedBleBeacon": true}"""
                } else {
                    """{"emergencyType": "${beacon.emergencyType.name}", "severity": ${beacon.severity}, "verifiedBleBeacon": true}"""
                }.trimIndent()

                val domainPacket = MeshPacket(
                    senderId = outcome.deviceId,
                    receiverId = MeshPacket.BROADCAST_DEST,
                    content = beaconJson,
                    timestamp = System.currentTimeMillis(),
                    type = MeshPacket.PacketType.SOS,
                    messageId = if (beacon.nonce != null) {
                        "sos-${beacon.deviceIdHash}-${beacon.timestampDelta}-${beacon.nonce}"
                    } else {
                        "sos-${beacon.deviceIdHash}-${beacon.timestampDelta}"
                    },
                    originId = outcome.deviceId,
                    finalDestId = MeshPacket.BROADCAST_DEST,
                    hopCount = 0,
                    maxHops = 3,
                    priority = 100,
                    senderName = "${outcome.displayName} (Verified BLE)",
                )

                val result = meshRouter.route("sos-beacon-verified", domainPacket, getConnectedPeers())
                handleRoutingResult(result, domainPacket, "sos-beacon-verified")
            }
            is SosBeaconAuthenticator.VerificationOutcome.Quarantined -> {
                meshLogger.logEvent(
                    "BLE_BEACON_QUARANTINED",
                    "hash=${beacon.deviceIdHash} reason=${outcome.reason} listed=${outcome.acceptedIntoList}",
                )
            }
        }
    }

    fun sendSos(content: String) {
        scope.launch(Dispatchers.IO) {
            val nowMs = System.currentTimeMillis()
            val midnightMs = nowMs - (nowMs % 86_400_000L)
            val delta = ((nowMs - midnightMs) / 1000).toInt().coerceIn(0, 65535)
            val nonce = sosNonceGenerator.nextNonce()
            val deviceHash = SosBeaconCodec.crc32(localDeviceId.toByteArray())
            val generatedBeaconKey = "sos-$deviceHash-$delta-$nonce"

            var finalContent = content
            var beaconLat: Double? = null
            var beaconLon: Double? = null
            var emergencyType = SosBeaconCodec.EmergencyType.MEDICAL
            var severity = 5

            val trimmed = content.trim()
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                try {
                    val json = JSONObject(trimmed)
                    if (!json.has("beaconKey")) {
                        json.put("beaconKey", generatedBeaconKey)
                        finalContent = json.toString()
                    }
                    if (json.has("lat") || json.has("latitude")) {
                        val parsedLat = if (json.has("lat")) json.optDouble("lat", Double.NaN) else json.optDouble("latitude", Double.NaN)
                        if (!parsedLat.isNaN() && !parsedLat.isInfinite() && parsedLat in -90.0..90.0) {
                            beaconLat = parsedLat
                        }
                    }
                    if (json.has("lon") || json.has("longitude")) {
                        val parsedLon = if (json.has("lon")) json.optDouble("lon", Double.NaN) else json.optDouble("longitude", Double.NaN)
                        if (!parsedLon.isNaN() && !parsedLon.isInfinite() && parsedLon in -180.0..180.0) {
                            beaconLon = parsedLon
                        }
                    }
                    if (beaconLat == 0.0 && beaconLon == 0.0) {
                        beaconLat = null
                        beaconLon = null
                    }
                    if (beaconLat == null || beaconLon == null) {
                        beaconLat = null
                        beaconLon = null
                    }
                    if (json.has("emergencyType")) {
                        val typeStr = json.optString("emergencyType", "")
                        emergencyType = when (typeStr.uppercase()) {
                            "LOST" -> SosBeaconCodec.EmergencyType.LOST
                            "SECURITY" -> SosBeaconCodec.EmergencyType.SECURITY
                            "OTHER", "GEAR", "NONE" -> SosBeaconCodec.EmergencyType.OTHER
                            else -> SosBeaconCodec.EmergencyType.MEDICAL
                        }
                    }
                    if (json.has("severity")) {
                        val parsedSev = json.optInt("severity", 5)
                        if (parsedSev in 1..5) severity = parsedSev
                    }
                } catch (e: Exception) {
                    Timber.w(e, "NearbySosCoordinator: failed to parse JSON for SOS beacon advertising")
                }
            }

            val peers = getConnectedPeers()
            val result = meshRouter.buildSos(finalContent, peers)
            if (result is RoutingResult.Processed) {
                if (result.forwardTargets.isEmpty()) {
                    recordError(
                        MeshErrorCode.TRANSMISSION_FAILED,
                        "No connected peer right now — SOS queued for delivery when a peer connects.",
                        null,
                        "sendSos_no_peers",
                        null,
                    )
                }
                result.forwardTargets.forEach { dispatchTarget(it) }
            }

            val encoded = SosBeaconCodec.encode(
                deviceId = localDeviceId,
                latitude = beaconLat,
                longitude = beaconLon,
                emergencyType = emergencyType,
                severity = severity,
                nowMs = nowMs,
                nonce = nonce,
                authSecret = sosBeaconKeyStore.getOrCreateLocalSecret(),
            )
            sosBeaconAdvertiser.startAdvertising(encoded)
        }
    }

    fun sendSosViaLoRa(content: String) {
        scope.launch(Dispatchers.IO) {
            val sosUuid = runCatching {
                org.json.JSONObject(content).optString("uuid").takeIf { it.isNotBlank() }
            }.getOrNull() ?: "lora-${UUID.randomUUID()}"
            val loraPacket = MeshPacket(
                senderId = localDeviceId,
                receiverId = MeshPacket.BROADCAST_DEST,
                content = content,
                timestamp = System.currentTimeMillis(),
                type = MeshPacket.PacketType.SOS,
                messageId = sosUuid,
                originId = localDeviceId,
                finalDestId = MeshPacket.BROADCAST_DEST,
                hopCount = 0,
                maxHops = 3,
                priority = 100,
            )
            runCatching { meshtasticTransport.send(loraPacket) }
                .onFailure { Timber.w(it, "NearbySosCoordinator: Meshtastic LoRa send unavailable, using Nearby/BLE fallback") }
        }
        sendSos(content)
    }
}
