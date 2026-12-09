package com.meshlink.app.mesh.repository

import android.util.Base64
import com.google.android.gms.nearby.connection.Payload
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.session.HandshakeManager
import com.meshlink.app.crypto.session.SessionKeyStore
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.KnownDevice
import com.meshlink.app.domain.model.MeshErrorCode
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.LocationSyncManager
import com.meshlink.app.domain.repository.UserProfileManager
import com.meshlink.app.mesh.routing.ForwardTarget
import com.meshlink.app.mesh.routing.MeshRouter
import com.meshlink.app.mesh.routing.RoutingTable
import com.meshlink.app.mesh.transport.NearbyClient
import com.meshlink.app.mesh.transport.SosBeaconKeyStore
import com.meshlink.app.mesh.util.NearbyErrorMapper
import com.meshlink.app.mesh.util.NexusMeshLogger
import com.meshlink.app.mesh.util.WireVersion
import com.meshlink.app.mesh.util.toBytes
import com.meshlink.app.mesh.util.toJsonBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import timber.log.Timber

/**
 * Orchestrates ECDH handshake packet transmission, session key establishment, SAS token
 * derivation, encrypted BLE beacon secret exchange, and pending mesh queue flushing.
 */
internal class NearbyHandshakeCoordinator(
    private val nearbyClient: NearbyClient,
    private val localDeviceId: String,
    private val handshakeManager: HandshakeManager,
    private val encryptionService: EncryptionService,
    private val sessionKeyStore: SessionKeyStore,
    private val meshRouter: MeshRouter,
    private val routingTable: RoutingTable,
    private val deviceRepository: DeviceRepository,
    private val locationSyncManager: LocationSyncManager,
    private val userProfileManager: UserProfileManager,
    private val sosBeaconKeyStore: SosBeaconKeyStore,
    private val meshLogger: NexusMeshLogger,
    private val scope: CoroutineScope,
    private val cancelTimeout: (String) -> Unit,
    private val markEndpointAuthenticated: (String, String, String) -> Unit,
    private val displayNameForEndpoint: (String) -> String?,
    private val getConnectedPeers: () -> Map<String, String>,
    private val dispatchToNearby: (ForwardTarget) -> Unit,
    private val recordError: (MeshErrorCode, String, String?, String, Throwable?) -> Unit,
    private val refreshDiagnostics: () -> Unit,
    private val disconnectEndpoint: (String) -> Unit,
) {
    private val peerWireVersions = java.util.concurrent.ConcurrentHashMap<String, WireVersion>()

    fun negotiatedWireVersion(endpointId: String): WireVersion =
        peerWireVersions[endpointId] ?: WireVersion.JSON_V0

    fun sendHandshakePacket(endpointId: String) {
        val packet = handshakeManager.createHandshakePacket(localDeviceId, endpointId)
        val payload = Payload.fromBytes(
            packet.toJsonBytes(
                advertisedWireVersions = listOf(
                    WireVersion.JSON_V0.capabilityCode,
                    WireVersion.PROTO_V1.capabilityCode,
                )
            )
        )
        nearbyClient.sendPayload(
            endpointId = endpointId,
            payload = payload,
            onSuccess = { Timber.d("Handshake sent to $endpointId") },
            onFailure = { e ->
                val (code, msg) = NearbyErrorMapper.mapException(e)
                recordError(code, msg, endpointId, "sendHandshake", e)
            },
        )
    }

    private val confirmedEndpoints = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun clearPeerConfirmation(endpointId: String) {
        confirmedEndpoints.remove(endpointId)
        peerWireVersions.remove(endpointId)
    }

    fun clearAllConfirmations() {
        confirmedEndpoints.clear()
        peerWireVersions.clear()
    }

    fun onPeerSessionConfirmed(endpointId: String) {
        confirmedEndpoints.add(endpointId)
        scope.launch(Dispatchers.IO) {
            val confirmedPeers = getConnectedPeers().filterKeys { confirmedEndpoints.contains(it) }
            if (confirmedPeers.isEmpty()) return@launch
            val pending = meshRouter.flushPendingQueue(confirmedPeers)
            pending.forEach { target -> dispatchToNearby(target) }
            meshLogger.logEvent("SESSION_CONFIRMED_FLUSH", "ep=$endpointId flushed=${pending.size}")
            refreshDiagnostics()
        }
    }

    fun handleHandshake(
        endpointId: String,
        packet: MeshPacket,
        offeredWireVersions: Set<Int> = setOf(WireVersion.JSON_V0.capabilityCode),
    ) {
        Timber.d("HANDSHAKE received from $endpointId (peerId=${packet.senderId}, wireCaps=$offeredWireVersions)")
        val negotiated = WireVersion.highestSupported(offeredWireVersions)
        peerWireVersions.compute(endpointId) { _, existing ->
            if (existing == WireVersion.PROTO_V1) WireVersion.PROTO_V1 else negotiated
        }
        scope.launch(Dispatchers.IO) {
            val success = handshakeManager.processHandshake(endpointId, packet.senderId, packet.content)
            cancelTimeout(endpointId)
            if (success) {
                routingTable.addLink(localDeviceId, packet.senderId)

                val peerPubKeyBytes = Base64.decode(packet.content, Base64.NO_WRAP)
                val sas = handshakeManager.computeSAS(peerPubKeyBytes)
                markEndpointAuthenticated(endpointId, packet.senderId, sas)

                val existingDevice = deviceRepository.getDeviceById(packet.senderId)
                deviceRepository.upsertDevice(
                    KnownDevice(
                        deviceId = packet.senderId,
                        displayName = displayNameForEndpoint(endpointId)
                            ?: existingDevice?.displayName
                            ?: packet.senderId,
                        publicKey = peerPubKeyBytes,
                        lastSeen = System.currentTimeMillis(),
                        lastLatitude = existingDevice?.lastLatitude,
                        lastLongitude = existingDevice?.lastLongitude,
                        isVerified = existingDevice?.isVerified ?: false,
                    )
                )

                locationSyncManager.onPeerConnected(packet.senderId)
                sessionKeyStore.getSessionKey(endpointId)?.let { sessionKey ->
                    try {
                        val beaconJson = JSONObject().apply {
                            put("beaconAuthSecret", Base64.encodeToString(sosBeaconKeyStore.getOrCreateLocalSecret(), Base64.NO_WRAP))
                            put("displayName", userProfileManager.getDisplayName())
                        }.toString()
                        val encBytes = encryptionService.encrypt(beaconJson.toByteArray(Charsets.UTF_8), sessionKey)
                        val keyPacket = MeshPacket(
                            senderId = localDeviceId,
                            receiverId = packet.senderId,
                            content = "ENC1:" + Base64.encodeToString(encBytes, Base64.NO_WRAP),
                            timestamp = System.currentTimeMillis(),
                            type = MeshPacket.PacketType.STATUS_UPDATE,
                            originId = localDeviceId,
                            finalDestId = packet.senderId,
                        )
                        nearbyClient.sendPayload(
                            endpointId = endpointId,
                            payload = Payload.fromBytes(keyPacket.toBytes(negotiatedWireVersion(endpointId))),
                            onSuccess = { Timber.d("Shared encrypted BLE beacon secret with ${packet.senderId}") },
                            onFailure = { e -> Timber.w(e, "Failed to share BLE beacon secret with ${packet.senderId}") },
                        )
                    } catch (e: Exception) {
                        Timber.w(e, "Failed encrypting BLE beacon secret for ${packet.senderId}")
                    }
                }
                meshLogger.logEvent("HANDSHAKE_OK", "ep=$endpointId peer=${packet.senderId} sas=$sas")
                refreshDiagnostics()
            } else {
                meshLogger.logEvent("HANDSHAKE_FAILED", "ep=$endpointId peer=${packet.senderId}")
                recordError(
                    MeshErrorCode.DECRYPTION_FAILED,
                    "Security handshake failed for peer (key mismatch or invalid key).",
                    endpointId,
                    "handshake_failed",
                    null,
                )
                disconnectEndpoint(endpointId)
            }
        }
    }
}
