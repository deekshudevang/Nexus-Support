package com.meshlink.app.mesh.repository

import android.util.Base64
import com.google.android.gms.nearby.connection.Payload
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.session.SessionKeyStore
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.Message
import com.meshlink.app.domain.model.MeshErrorCode
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.domain.repository.MessageRepository
import com.meshlink.app.domain.repository.UserProfileManager
import com.meshlink.app.mesh.routing.ForwardTarget
import com.meshlink.app.mesh.transport.MeshtasticTransport
import com.meshlink.app.mesh.transport.NearbyClient
import com.meshlink.app.mesh.transport.TransportType
import com.meshlink.app.mesh.util.NearbyErrorMapper
import com.meshlink.app.mesh.util.NexusMeshLogger
import com.meshlink.app.mesh.util.WireVersion
import com.meshlink.app.mesh.util.encodeCompactEnvelope
import com.meshlink.app.mesh.util.encodeCompactSosPayload
import com.meshlink.app.mesh.util.toBytes
import com.meshlink.app.mesh.util.toJsonBytes
import com.meshlink.app.mesh.wire.NexusWireProtos.WireContentEncoding
import javax.crypto.SecretKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Handles link-layer AES-256-GCM encryption/decryption and outbound packet delivery over
 * Nearby Connections or Meshtastic transports on behalf of [NearbyRepositoryImpl].
 */
internal class NearbyPacketDispatcher(
    private val nearbyClient: NearbyClient,
    private val localDeviceId: String,
    private val encryptionService: EncryptionService,
    private val sessionKeyStore: SessionKeyStore,
    private val messageRepository: MessageRepository,
    private val userProfileManager: UserProfileManager,
    private val meshtasticTransport: MeshtasticTransport,
    private val meshLogger: NexusMeshLogger,
    private val scope: CoroutineScope,
    private val connectionStateFor: (String) -> ConnectionState?,
    private val peerDeviceIdFor: (String) -> String?,
    private val recordError: (MeshErrorCode, String, String?, String, Throwable?) -> Unit,
    private val onPacketSent: () -> Unit,
    private val disconnectEndpoint: (String) -> Unit,
    private val wireVersionFor: (String) -> WireVersion = { WireVersion.PROTO_V1 },
    private val confirmPendingDispatched: suspend (pendingId: String, messageId: String) -> Unit = { _, _ -> },
) {
    private val inFlightPendingDispatches = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    companion object {
        // Google Play Services Nearby Connections Payload.Type.BYTES hard limit.
        const val MAX_NEARBY_PAYLOAD_BYTES = 32_768
    }

    private fun buildNearbyPayloadOrNull(endpointId: String, wireBytes: ByteArray): Payload? {
        if (wireBytes.size > MAX_NEARBY_PAYLOAD_BYTES) {
            recordError(
                MeshErrorCode.INVALID_OR_OVERSIZED_PACKET,
                "Message exceeds Nearby 32 KB limit ($MAX_NEARBY_PAYLOAD_BYTES bytes). Shorten details and retry.",
                endpointId,
                "size=${wireBytes.size}",
                null,
            )
            return null
        }
        return Payload.fromBytes(wireBytes)
    }

    fun decryptLinkPayload(
        endpointId: String,
        base64Ciphertext: String,
        sessionKey: SecretKey,
    ): String? {
        val encryptedBytes = try {
            Base64.decode(base64Ciphertext, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            meshLogger.logEvent("DECRYPT_FAILED", "ep=$endpointId invalid_base64")
            recordError(
                MeshErrorCode.DECRYPTION_FAILED,
                "Failed to decode encrypted message from peer.",
                endpointId,
                "invalid_base64",
                e,
            )
            return null
        }
        val plaintext = encryptionService.decrypt(encryptedBytes, sessionKey)
        if (plaintext == null) {
            meshLogger.logEvent("DECRYPT_FAILED", "ep=$endpointId bad_gcm_tag")
            recordError(
                MeshErrorCode.DECRYPTION_FAILED,
                "Security check failed: tampered or undecryptable SOS packet rejected.",
                endpointId,
                "gcm_auth_failed",
                null,
            )
            return null
        }
        return String(plaintext, Charsets.UTF_8)
    }

    fun dispatchTarget(target: ForwardTarget) {
        if (target.transportType == TransportType.MESHTASTIC || target.endpointId == "meshtastic") {
            scope.launch(Dispatchers.IO) {
                meshtasticTransport.send(target.packet)
            }
        } else {
            dispatchToNearby(target)
        }
    }

    fun dispatchToNearby(target: ForwardTarget) {
        val (endpointId, packet) = target
        val pendingId = target.pendingMessageId
        if (pendingId != null && !inFlightPendingDispatches.add(pendingId)) {
            Timber.d("dispatchToNearby: skipping duplicate in-flight pendingId=$pendingId")
            return
        }
        val state = connectionStateFor(endpointId)
        if (state != ConnectionState.CONNECTED && state != ConnectionState.AUTHENTICATED) {
            if (pendingId != null) inFlightPendingDispatches.remove(pendingId)
            Timber.w("dispatchToNearby: skipping $endpointId — state=$state")
            return
        }

        val sessionKey = sessionKeyStore.getSessionKey(endpointId)
        if (sessionKey == null) {
            if (pendingId != null) inFlightPendingDispatches.remove(pendingId)
            recordError(
                MeshErrorCode.UNAUTHENTICATED_PEER,
                "Cannot send packet: secure session not established.",
                endpointId,
                "type=${packet.type}",
                null,
            )
            return
        }

        val wireVer = wireVersionFor(endpointId)
        val wireBytes: ByteArray = if (wireVer == WireVersion.PROTO_V1) {
            if (packet.type == MeshPacket.PacketType.SOS) {
                val sos = SosPacketData.fromJson(packet.content)
                if (sos != null) {
                    val compactPlain = encodeCompactSosPayload(
                        sos = sos,
                        envelopeSenderId = packet.originId.ifEmpty { packet.senderId },
                        envelopeMessageId = packet.messageId,
                        envelopeTimestampMs = packet.timestamp,
                    )
                    val encryptedBytes = encryptionService.encrypt(compactPlain, sessionKey)
                    encodeCompactEnvelope(
                        packet = packet,
                        rawContent = encryptedBytes,
                        contentEncoding = WireContentEncoding.WIRE_ENCODING_AES_GCM_COMPACT_SOS,
                    )
                } else {
                    val encryptedBytes = encryptionService.encrypt(packet.content.toByteArray(Charsets.UTF_8), sessionKey)
                    encodeCompactEnvelope(
                        packet = packet,
                        rawContent = encryptedBytes,
                        contentEncoding = WireContentEncoding.WIRE_ENCODING_AES_GCM_RAW,
                    )
                }
            } else if (packet.type == MeshPacket.PacketType.ACK) {
                val encryptedBytes = encryptionService.encrypt(packet.content.toByteArray(Charsets.UTF_8), sessionKey)
                encodeCompactEnvelope(
                    packet = packet,
                    rawContent = encryptedBytes,
                    contentEncoding = WireContentEncoding.WIRE_ENCODING_AES_GCM_RAW,
                )
            } else {
                packet.toBytes(WireVersion.PROTO_V1)
            }
        } else {
            val legacyWirePacket = if (packet.type == MeshPacket.PacketType.SOS || packet.type == MeshPacket.PacketType.ACK) {
                val encryptedBytes = encryptionService.encrypt(packet.content.toByteArray(Charsets.UTF_8), sessionKey)
                val encryptedBase64 = Base64.encodeToString(encryptedBytes, Base64.NO_WRAP)
                packet.copy(content = encryptedBase64)
            } else {
                packet
            }
            legacyWirePacket.toJsonBytes()
        }

        val payload = buildNearbyPayloadOrNull(endpointId, wireBytes)
        if (payload == null) {
            if (pendingId != null) inFlightPendingDispatches.remove(pendingId)
            return
        }
        nearbyClient.sendPayload(
            endpointId = endpointId,
            payload = payload,
            onSuccess = {
                if (pendingId != null) {
                    scope.launch(Dispatchers.IO) {
                        try {
                            confirmPendingDispatched(pendingId, packet.messageId)
                        } finally {
                            inFlightPendingDispatches.remove(pendingId)
                        }
                    }
                }
                when (packet.type) {
                    MeshPacket.PacketType.SOS -> meshLogger.logEvent("SOS_SENT", "ep=$endpointId msgId=${packet.messageId}")
                    MeshPacket.PacketType.ACK -> meshLogger.logEvent("ACK_SENT", "ep=$endpointId ackFor=${packet.content}")
                    else -> Timber.d("Forwarded ${packet.type} msgId=${packet.messageId} hop=${packet.hopCount} -> $endpointId")
                }
                onPacketSent()
            },
            onFailure = { e ->
                if (pendingId != null) {
                    inFlightPendingDispatches.remove(pendingId)
                }
                val (code, userMsg) = NearbyErrorMapper.mapException(e)
                recordError(code, userMsg, endpointId, "sendPayload_${packet.type}", e)
                if (packet.type != MeshPacket.PacketType.HEARTBEAT) {
                    disconnectEndpoint(endpointId)
                }
            },
        )
    }

    fun sendDirectEncryptedPacket(
        endpointId: String,
        packet: MeshPacket,
        onTransportFailure: () -> Unit,
    ) {
        val state = connectionStateFor(endpointId)
        if (state != ConnectionState.CONNECTED && state != ConnectionState.AUTHENTICATED) {
            Timber.w("sendPacket: dropping — state=$state for $endpointId")
            return
        }
        val peerDeviceId = peerDeviceIdFor(endpointId) ?: run {
            Timber.e("sendPacket: no peerDeviceId for $endpointId despite CONNECTED state")
            return
        }
        scope.launch(Dispatchers.IO) {
            val sessionKey = sessionKeyStore.getSessionKey(endpointId) ?: return@launch
            val plaintextBytes = packet.content.toByteArray(Charsets.UTF_8)
            val encryptedBytes = encryptionService.encrypt(plaintextBytes, sessionKey)
            val encryptedContent = Base64.encodeToString(encryptedBytes, Base64.NO_WRAP)
            val localDisplayName = userProfileManager.getDisplayName()
            val securePacket = packet.copy(
                content = encryptedContent,
                originId = localDeviceId,
                finalDestId = peerDeviceId,
                senderName = localDisplayName,
            )
            val payload = buildNearbyPayloadOrNull(
                endpointId,
                securePacket.toBytes(wireVersionFor(endpointId))
            ) ?: return@launch
            messageRepository.insertMessage(
                Message(
                    id = securePacket.messageId,
                    senderId = localDeviceId,
                    receiverId = peerDeviceId,
                    ciphertext = plaintextBytes,
                    timestamp = securePacket.timestamp,
                    delivered = false,
                    senderName = localDisplayName,
                )
            )
            nearbyClient.sendPayload(
                endpointId = endpointId,
                payload = payload,
                onSuccess = { onPacketSent() },
                onFailure = { e ->
                    val (code, msg) = NearbyErrorMapper.mapException(e)
                    recordError(code, msg, endpointId, "sendPacket", e)
                    disconnectEndpoint(endpointId)
                    onTransportFailure()
                },
            )
        }
    }
}
