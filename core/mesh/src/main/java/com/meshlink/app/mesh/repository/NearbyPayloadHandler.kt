package com.meshlink.app.mesh.repository

import android.util.Base64
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.session.SessionKeyStore
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.MeshErrorCode
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.LocationSyncManager
import com.meshlink.app.domain.repository.MessageRepository
import com.meshlink.app.mesh.routing.MeshRouter
import com.meshlink.app.mesh.routing.RoutingResult
import com.meshlink.app.mesh.transport.SosBeaconKeyStore
import com.meshlink.app.mesh.util.DecodedWirePacket
import com.meshlink.app.mesh.util.MAX_PACKET_BYTES
import com.meshlink.app.mesh.util.NexusMeshLogger
import com.meshlink.app.mesh.util.WireFragmenter
import com.meshlink.app.mesh.util.WireReassembler
import com.meshlink.app.mesh.util.decodeCompactSosPayload
import com.meshlink.app.mesh.util.decodeWirePacket
import com.meshlink.app.mesh.wire.NexusWireProtos.WireContentEncoding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.SecretKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import timber.log.Timber

internal data class NearbyPayloadDeps(
    val localDeviceId: String,
    val encryptionService: EncryptionService,
    val sessionKeyStore: SessionKeyStore,
    val meshRouter: MeshRouter,
    val messageRepository: MessageRepository,
    val deviceRepository: DeviceRepository,
    val locationSyncManager: LocationSyncManager,
    val sosBeaconKeyStore: SosBeaconKeyStore,
    val packetDispatcher: NearbyPacketDispatcher,
    val handshakeCoordinator: NearbyHandshakeCoordinator,
    val meshLogger: NexusMeshLogger,
    val scope: CoroutineScope,
    val preSessionLock: Any,
    val preSessionBuffers: MutableMap<String, ArrayDeque<DecodedWirePacket>>,
    val replayingPreSessionEndpoints: MutableSet<String>,
    val maxPreSessionBufferSize: Int,
    val lastSeenTimestamps: MutableMap<String, Long>,
    val connectionStateFor: (String) -> ConnectionState?,
    val peerDeviceIdFor: (String) -> String?,
    val getConnectedPeers: () -> Map<String, String>,
    val recordError: (MeshErrorCode, String, String?, String, Throwable?) -> Unit,
    val refreshDiagnostics: () -> Unit,
    val onMessageReceivedIncrement: () -> Unit,
    val emitIncomingPacket: suspend (MeshPacket) -> Unit
)

/**
 * Handles inbound Nearby payloads, bounded fragment reassembly, zero-trust session/pre-session
 * gating, link-layer AES-GCM decryption, mesh routing dispatch, and direct chat handling.
 */
internal class NearbyPayloadHandler(
    private val deps: NearbyPayloadDeps
) {
    private val wireReassembler = WireReassembler()
    private val routedDispatcher = Dispatchers.IO.limitedParallelism(1)

    @Volatile
    var lastReceivedSosSummary: String? = null
        private set

    fun clearSource(endpointId: String) {
        wireReassembler.clearSource(endpointId)
    }

    fun handleTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
        if (update.status == PayloadTransferUpdate.Status.SUCCESS) {
            deps.lastSeenTimestamps[endpointId] = System.currentTimeMillis()
            Timber.v("Payload delivered to $endpointId payloadId=${update.payloadId}")
        }
    }

    fun handleIncomingPayload(endpointId: String, payload: Payload) {
        deps.lastSeenTimestamps[endpointId] = System.currentTimeMillis()
        val incomingBytes = validatePayloadBytes(endpointId, payload) ?: return
        val bytes = reassembleIfFragmented(endpointId, incomingBytes) ?: return

        val decodedWire = bytes.decodeWirePacket()
        if (decodedWire == null) {
            deps.meshLogger.logEvent("MALFORMED_DROPPED", "ep=$endpointId malformed_wire")
            deps.recordError(
                MeshErrorCode.INVALID_OR_OVERSIZED_PACKET,
                "Rejected malformed packet from peer.",
                endpointId,
                "malformed_wire",
                null
            )
            return
        }
        val packet = decodedWire.packet

        if (packet.type == MeshPacket.PacketType.HANDSHAKE) {
            deps.handshakeCoordinator.handleHandshake(endpointId, packet, decodedWire.offeredWireVersions)
            return
        }

        // Zero-trust gate: synchronized(preSessionLock) coordinates HANDSHAKING buffering vs
        // markEndpointAuthenticated transition so packets arriving around handshake completion
        // or while pre-session replay is draining are queued FIFO and never processed out of order.
        val activeSessionKey: SecretKey = synchronized(deps.preSessionLock) {
            val connState = deps.connectionStateFor(endpointId)
            val sessionKey = deps.sessionKeyStore.getSessionKey(endpointId)
            val mustBuffer = connState == ConnectionState.HANDSHAKING || endpointId in deps.replayingPreSessionEndpoints
            if (mustBuffer) {
                val queue = deps.preSessionBuffers.getOrPut(endpointId) { ArrayDeque() }
                if (queue.size < deps.maxPreSessionBufferSize) {
                    queue.addLast(decodedWire)
                    deps.meshLogger.logEvent("HANDSHAKE_BUFFER", "ep=$endpointId type=${packet.type} queued=${queue.size}")
                } else {
                    deps.recordError(
                        MeshErrorCode.UNAUTHENTICATED_PEER,
                        "Pre-session packet buffer full for handshaking peer.",
                        endpointId,
                        "type=${packet.type}",
                        null
                    )
                }
                return
            } else if ((connState == ConnectionState.CONNECTED || connState == ConnectionState.AUTHENTICATED) && sessionKey != null) {
                sessionKey
            } else {
                deps.recordError(
                    MeshErrorCode.UNAUTHENTICATED_PEER,
                    "Rejected packet from unauthenticated node.",
                    endpointId,
                    "type=${packet.type}",
                    null
                )
                return
            }
        }

        processAuthenticatedPacket(endpointId, decodedWire, activeSessionKey)
    }

    private fun validatePayloadBytes(endpointId: String, payload: Payload): ByteArray? {
        if (payload.type != Payload.Type.BYTES) {
            deps.recordError(
                MeshErrorCode.INVALID_OR_OVERSIZED_PACKET,
                "Ignored unsupported non-byte Nearby payload.",
                endpointId,
                "payloadType=${payload.type}",
                null
            )
            return null
        }
        val incomingBytes = payload.asBytes()
        if (incomingBytes == null || incomingBytes.size > MAX_PACKET_BYTES) {
            deps.meshLogger.logEvent("MALFORMED_DROPPED", "ep=$endpointId oversized=${incomingBytes?.size ?: -1}")
            deps.recordError(
                MeshErrorCode.INVALID_OR_OVERSIZED_PACKET,
                "Rejected oversized or empty packet from peer.",
                endpointId,
                "bytes=${incomingBytes?.size ?: 0}",
                null
            )
            return null
        }
        return incomingBytes
    }

    private fun reassembleIfFragmented(endpointId: String, incomingBytes: ByteArray): ByteArray? {
        if (!WireFragmenter.isFragmentFrame(incomingBytes)) return incomingBytes
        return when (val fragRes = wireReassembler.accept(endpointId, incomingBytes)) {
            WireReassembler.Result.Incomplete -> null
            is WireReassembler.Result.Rejected -> {
                deps.meshLogger.logEvent("FRAGMENT_DROPPED", "ep=$endpointId reason=${fragRes.reason}")
                deps.recordError(
                    MeshErrorCode.INVALID_OR_OVERSIZED_PACKET,
                    "Rejected malformed fragmented packet from peer.",
                    endpointId,
                    fragRes.reason,
                    null
                )
                null
            }
            is WireReassembler.Result.Complete -> fragRes.payload
        }
    }

    fun processAuthenticatedPacket(endpointId: String, decodedWire: DecodedWirePacket, sessionKey: SecretKey) {
        val packet = decodedWire.packet
        if (packet.type == MeshPacket.PacketType.STATUS_UPDATE && packet.content.startsWith("ENC1:")) {
            handleEncryptedBeaconKeyExchange(endpointId, packet, sessionKey)
            return
        }

        val effectivePacket = if (packet.type == MeshPacket.PacketType.SOS || packet.type == MeshPacket.PacketType.ACK) {
            val decryptedStr = decryptSosOrAckContent(endpointId, decodedWire, sessionKey) ?: return
            deps.meshLogger.logEvent("DECRYPT_OK", "ep=$endpointId type=${packet.type} msgId=${packet.messageId}")
            packet.copy(content = decryptedStr)
        } else {
            packet
        }

        when (effectivePacket.type) {
            MeshPacket.PacketType.CHAT,
            MeshPacket.PacketType.ROUTED_CHAT,
            MeshPacket.PacketType.ACK,
            MeshPacket.PacketType.BROADCAST,
            MeshPacket.PacketType.SOS,
            MeshPacket.PacketType.STATUS_UPDATE,
            MeshPacket.PacketType.HEARTBEAT -> handleRoutedPacket(endpointId, effectivePacket)
            MeshPacket.PacketType.LOCATION_SYNC -> {
                handleRoutedPacket(endpointId, effectivePacket)
                deps.scope.launch {
                    deps.locationSyncManager.processIncomingSync(
                        effectivePacket.content,
                        deps.peerDeviceIdFor(endpointId)
                    )
                }
            }
            MeshPacket.PacketType.HANDSHAKE -> Unit
        }
    }

    private fun handleEncryptedBeaconKeyExchange(endpointId: String, packet: MeshPacket, sessionKey: SecretKey) {
        val decryptedJson = deps.packetDispatcher.decryptLinkPayload(
            endpointId,
            packet.content.removePrefix("ENC1:"),
            sessionKey
        ) ?: return
        try {
            val obj = JSONObject(decryptedJson)
            val secretB64 = obj.optString("beaconAuthSecret", "")
            if (secretB64.isNotBlank()) {
                val peerId = deps.peerDeviceIdFor(endpointId) ?: packet.senderId
                val peerName = obj.optString("displayName", "").ifBlank { peerId }
                val secretBytes = Base64.decode(secretB64, Base64.NO_WRAP)
                deps.sosBeaconKeyStore.registerPeerBeaconSecret(peerId, peerName, secretBytes)
                Timber.i("Registered authenticated BLE beacon secret for peer=$peerId")
            }
        } catch (e: Exception) {
            Timber.w(e, "Failed to parse encrypted beacon key exchange from $endpointId")
        }
        deps.handshakeCoordinator.onPeerSessionConfirmed(endpointId)
    }

    private fun decryptSosOrAckContent(endpointId: String, decodedWire: DecodedWirePacket, sessionKey: SecretKey): String? {
        val packet = decodedWire.packet
        return when (decodedWire.contentEncoding) {
            WireContentEncoding.WIRE_ENCODING_AES_GCM_COMPACT_SOS -> {
                val plaintext = decryptWireRawBytes(endpointId, decodedWire.rawContentBytes, sessionKey) ?: return null
                decodeCompactSosPayload(
                    bytes = plaintext,
                    fallbackUuid = packet.messageId,
                    fallbackSenderId = packet.originId,
                    fallbackTimestampMs = packet.timestamp
                )?.toJson()
            }
            WireContentEncoding.WIRE_ENCODING_AES_GCM_RAW -> {
                val plaintext = decryptWireRawBytes(endpointId, decodedWire.rawContentBytes, sessionKey) ?: return null
                String(plaintext, Charsets.UTF_8)
            }
            else -> deps.packetDispatcher.decryptLinkPayload(endpointId, packet.content, sessionKey)
        }
    }

    private fun decryptWireRawBytes(endpointId: String, rawBytes: ByteArray, sessionKey: SecretKey): ByteArray? {
        return deps.encryptionService.decrypt(rawBytes, sessionKey) ?: run {
            deps.meshLogger.logEvent("DECRYPT_FAILED", "ep=$endpointId bad_gcm_tag")
            deps.recordError(
                MeshErrorCode.DECRYPTION_FAILED,
                "Security check failed: tampered or undecryptable SOS packet rejected.",
                endpointId,
                "gcm_auth_failed",
                null
            )
            null
        }
    }

    private fun handleRoutedPacket(fromEndpointId: String, packet: MeshPacket) {
        deps.scope.launch(routedDispatcher) {
            if (packet.type == MeshPacket.PacketType.CHAT &&
                packet.hopCount == 0 && packet.finalDestId == deps.localDeviceId
            ) {
                handleDirectChat(fromEndpointId, packet)
                return@launch
            }

            val peers = deps.getConnectedPeers()
            val result = deps.meshRouter.route(fromEndpointId, packet, peers)
            handleRoutingResult(result, packet, fromEndpointId)
        }
    }

    fun handleRoutingResult(result: RoutingResult, packet: MeshPacket, from: String) {
        when (result) {
            is RoutingResult.Drop -> logDroppedRoutedPacket(packet, from)
            is RoutingResult.Processed -> {
                if (packet.type == MeshPacket.PacketType.SOS && packet.originId != deps.localDeviceId) {
                    deps.onMessageReceivedIncrement()
                    val parsed = SosPacketData.fromJson(packet.content)
                    val gpsLabel = if (parsed?.hasValidLocation == true) "GPS" else "no GPS"
                    val timeLabel = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(packet.timestamp))
                    val senderLabel = packet.senderName.ifBlank { packet.originId.take(8) }
                    val severity = parsed?.severity ?: 5
                    val emergencyType = parsed?.emergencyType?.name ?: "SOS"
                    lastReceivedSosSummary = "$emergencyType sev=$severity from $senderLabel ($gpsLabel) @ $timeLabel"
                    deps.meshLogger.logEvent("SOS_RECEIVED", "ep=$from msgId=${packet.messageId} from=${packet.originId}")
                    deps.refreshDiagnostics()
                } else if (packet.type == MeshPacket.PacketType.ACK && packet.finalDestId == deps.localDeviceId) {
                    deps.onMessageReceivedIncrement()
                    deps.meshLogger.logEvent("ACK_RECEIVED", "ep=$from ackFor=${packet.content}")
                    deps.refreshDiagnostics()
                    deps.scope.launch { deps.emitIncomingPacket(packet) }
                }

                result.localMessage?.let { msg ->
                    if (packet.type != MeshPacket.PacketType.SOS) {
                        deps.onMessageReceivedIncrement()
                        deps.refreshDiagnostics()
                    }
                    deps.scope.launch {
                        deps.emitIncomingPacket(
                            packet.copy(content = String(msg.ciphertext, Charsets.UTF_8))
                        )
                    }
                }
                result.forwardTargets.forEach { target -> deps.packetDispatcher.dispatchTarget(target) }
            }
            else -> Unit
        }
    }

    private fun logDroppedRoutedPacket(packet: MeshPacket, from: String) {
        if (packet.type != MeshPacket.PacketType.SOS &&
            packet.type != MeshPacket.PacketType.CHAT &&
            packet.type != MeshPacket.PacketType.ACK
        ) {
            return
        }
        val reason = when {
            packet.routeHistory.contains(deps.localDeviceId) -> "loop"
            packet.hopCount >= packet.maxHops -> "ttl"
            else -> "replay"
        }
        if (reason == "replay") {
            deps.meshLogger.logEvent("REPLAY_DROPPED", "ep=$from type=${packet.type} msgId=${packet.messageId}")
            deps.recordError(
                MeshErrorCode.REPLAYED_MESSAGE,
                "Dropped duplicate or replayed ${packet.type.name} packet.",
                from,
                "msgId=${packet.messageId}",
                null
            )
        } else {
            deps.meshLogger.logEvent("PACKET_DROPPED", "ep=$from reason=$reason msgId=${packet.messageId}")
        }
        deps.refreshDiagnostics()
    }

    private suspend fun handleDirectChat(fromEndpointId: String, packet: MeshPacket) {
        if (!deps.sessionKeyStore.isNewMessage(packet.messageId)) {
            deps.meshLogger.logEvent("REPLAY_DROPPED", "ep=$fromEndpointId type=CHAT msgId=${packet.messageId}")
            deps.recordError(MeshErrorCode.REPLAYED_MESSAGE, "Dropped duplicate chat message.", fromEndpointId, packet.messageId, null)
            return
        }

        val sessionKey = deps.sessionKeyStore.getSessionKey(fromEndpointId) ?: run {
            deps.recordError(MeshErrorCode.UNAUTHENTICATED_PEER, "No session key for peer.", fromEndpointId, "", null)
            return
        }

        val encryptedBytes = try {
            Base64.decode(packet.content, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            Timber.w(e, "Malformed Base64 CHAT payload from $fromEndpointId")
            deps.recordError(MeshErrorCode.DECRYPTION_FAILED, "Malformed Base64 payload from peer.", fromEndpointId, "", null)
            return
        }
        val plaintext = deps.encryptionService.decrypt(encryptedBytes, sessionKey) ?: run {
            deps.meshLogger.logEvent("DECRYPT_FAILED", "ep=$fromEndpointId type=CHAT")
            deps.recordError(MeshErrorCode.DECRYPTION_FAILED, "Failed to decrypt message from peer.", fromEndpointId, "", null)
            return
        }

        val plaintextStr = String(plaintext, Charsets.UTF_8)
        deps.messageRepository.insertMessage(
            com.meshlink.app.domain.model.Message(
                id = packet.messageId,
                senderId = packet.originId,
                receiverId = deps.localDeviceId,
                ciphertext = plaintext,
                timestamp = packet.timestamp,
                delivered = true,
                senderName = packet.senderName,
                routeHistory = packet.routeHistory
            )
        )

        if (packet.senderName.isNotEmpty()) {
            val existingDevice = deps.deviceRepository.getDeviceById(packet.originId)
            if (existingDevice != null && existingDevice.displayName != packet.senderName) {
                deps.deviceRepository.updateDisplayName(packet.originId, packet.senderName)
            }
        }

        deps.onMessageReceivedIncrement()
        deps.refreshDiagnostics()
        deps.emitIncomingPacket(packet.copy(content = plaintextStr))
    }
}
