package com.meshlink.app.mesh.util

import com.meshlink.app.crypto.cipher.EciesService
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.mesh.wire.NexusWireProtos.WireContentEncoding
import io.mockk.every
import io.mockk.mockk
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactWireProtocolTest {

    @Test
    fun `canonical SOS packet under Protobuf v1 meets 180 byte budget unencrypted and AES-GCM encrypted`() {
        val uuid = "550e8400-e29b-41d4-a716-446655440000"
        val senderId = "a1b2c3d4e5f60718"
        val sos = SosPacketData(
            uuid = uuid,
            senderId = senderId,
            senderName = "Alice",
            emergencyType = SosPacketData.EmergencyType.MEDICAL,
            severity = 5,
            latitude = 12.9716000,
            longitude = 77.5946000,
            message = "Trapped stairwell F2",
            timestamp = 1_750_000_000_000L,
            hopCount = 0,
            status = SosPacketData.SosStatus.PENDING
        )
        val packet = MeshPacket(
            messageId = uuid,
            senderId = senderId,
            receiverId = MeshPacket.BROADCAST_DEST,
            content = sos.toJson(),
            timestamp = 1_750_000_000_000L,
            type = MeshPacket.PacketType.SOS,
            originId = senderId,
            finalDestId = MeshPacket.BROADCAST_DEST,
            hopCount = 0,
            maxHops = 7,
            priority = 10,
            senderName = "Alice"
        )

        val legacyJsonBytes = packet.toJsonBytes()
        val compactBytes = packet.toCompactBytes()

        assertTrue(
            "Compact SOS packet (${compactBytes.size} B) must fit <= 180 bytes (legacy JSON was ${legacyJsonBytes.size} B)",
            compactBytes.size <= 180
        )
        assertTrue(
            "Compact SOS (${compactBytes.size} B) must significantly beat legacy JSON (${legacyJsonBytes.size} B)",
            compactBytes.size * 3 < legacyJsonBytes.size
        )

        // AES-256-GCM encrypted link SOS must ALSO stay <= 180 bytes on the wire!
        val encService = EncryptionService()
        val sessionKey = SecretKeySpec(ByteArray(32) { (it + 1).toByte() }, "AES")
        val compactSosBytes = encodeCompactSosPayload(
            sos = sos,
            envelopeSenderId = senderId,
            envelopeMessageId = uuid,
            envelopeTimestampMs = packet.timestamp
        )
        val cipherEnvelope = encService.encrypt(compactSosBytes, sessionKey)
        val encryptedWire = encodeCompactEnvelope(
            packet = packet,
            rawContent = cipherEnvelope,
            contentEncoding = WireContentEncoding.WIRE_ENCODING_AES_GCM_COMPACT_SOS
        )
        assertTrue(
            "AES-GCM encrypted compact SOS (${encryptedWire.size} B) must also meet <= 180 byte budget",
            encryptedWire.size <= 180
        )

        // Decode + decrypt preserves untouched AES-GCM envelope semantics & exact domain SOS
        val decoded = encryptedWire.decodeWirePacket()
        assertNotNull(decoded)
        assertEquals(WireVersion.PROTO_V1, decoded!!.wireVersion)
        assertEquals(WireContentEncoding.WIRE_ENCODING_AES_GCM_COMPACT_SOS, decoded.contentEncoding)
        val decryptedPlain = encService.decrypt(decoded.rawContentBytes, sessionKey)
        assertNotNull(decryptedPlain)
        val restoredSos = decodeCompactSosPayload(
            bytes = decryptedPlain!!,
            fallbackUuid = decoded.packet.messageId,
            fallbackSenderId = decoded.packet.originId,
            fallbackTimestampMs = decoded.packet.timestamp
        )
        assertNotNull(restoredSos)
        assertEquals(sos.uuid, restoredSos!!.uuid)
        assertEquals(sos.senderId, restoredSos.senderId)
        assertEquals(sos.emergencyType, restoredSos.emergencyType)
        assertEquals(sos.severity, restoredSos.severity)
        assertEquals(sos.latitude!!, restoredSos.latitude!!, 1e-6)
        assertEquals(sos.longitude!!, restoredSos.longitude!!, 1e-6)
        assertEquals(sos.message, restoredSos.message)
    }

    @Test
    fun `explicit version negotiation keeps JSON read-compat and rejects unknown binary wire versions`() {
        val pkt = MeshPacket(
            messageId = "11111111-2222-3333-4444-555555555555",
            senderId = "node-a",
            receiverId = "node-b",
            content = "Supply convoy ETA 15m",
            timestamp = 1_750_000_111_000L,
            type = MeshPacket.PacketType.CHAT,
            senderName = "Relay"
        )

        // JSON_V0 round-trip with advertised capability negotiation
        val jsonWire = pkt.toJsonBytes(advertisedWireVersions = listOf(1, 2))
        assertEquals('{'.code.toByte(), jsonWire[0])
        val decodedJson = jsonWire.decodeWirePacket()
        assertNotNull(decodedJson)
        assertEquals(WireVersion.JSON_V0, decodedJson!!.wireVersion)
        assertEquals(setOf(1, 2), decodedJson.offeredWireVersions)
        assertEquals(WireVersion.PROTO_V1, WireVersion.highestSupported(decodedJson.offeredWireVersions))
        assertEquals(pkt.content, decodedJson.packet.content)

        // Legacy JSON-only peer (no wireCaps) negotiates JSON_V0 cleanly
        val legacyWire = pkt.toJsonBytes()
        val decodedLegacy = legacyWire.decodeWirePacket()!!
        assertEquals(setOf(1), decodedLegacy.offeredWireVersions)
        assertEquals(WireVersion.JSON_V0, WireVersion.highestSupported(decodedLegacy.offeredWireVersions))

        // Unknown binary Nexus version must fail closed (null), never silently downgrade
        val badVersion = byteArrayOf(WIRE_MAGIC_BYTE, 0x7F, 0x01, 0x02, 0x03)
        assertNull(badVersion.decodeWirePacket())
        assertNull(badVersion.toMeshPacket())
    }

    @Test
    fun `preserves Tink-style ECIES envelope semantics without alteration`() {
        val kpg = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val receiverKeys = kpg.generateKeyPair()
        val keyProvider = mockk<KeyProvider>().apply {
            every { keyPair } returns receiverKeys
            every { publicKeyBytes } returns receiverKeys.public.encoded
            every { computeSharedSecret(any()) } answers {
                val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(firstArg<ByteArray>()))
                KeyAgreement.getInstance("ECDH").apply {
                    init(receiverKeys.private)
                    doPhase(pub, true)
                }.generateSecret()
            }
        }
        val ecies = EciesService(keyProvider, EncryptionService())
        val rawEnvelope = ecies.encrypt("Confidential medical info".toByteArray(Charsets.UTF_8), receiverKeys.public.encoded)

        val routed = MeshPacket(
            messageId = "ecies-msg-1",
            senderId = "hop-1",
            receiverId = "hop-2",
            content = "",
            timestamp = 1_750_000_200_000L,
            type = MeshPacket.PacketType.ROUTED_CHAT,
            originId = "alice",
            finalDestId = "bob",
            hopCount = 1,
            maxHops = 5,
            routeHistory = listOf("hop-1")
        )
        val wire = encodeCompactEnvelope(routed, rawEnvelope, WireContentEncoding.WIRE_ENCODING_ECIES_RAW)
        val decoded = wire.decodeWirePacket()!!
        assertEquals(WireContentEncoding.WIRE_ENCODING_ECIES_RAW, decoded.contentEncoding)
        assertArrayEquals(rawEnvelope, decoded.rawContentBytes)
        val plaintext = ecies.decrypt(decoded.rawContentBytes)
        assertEquals("Confidential medical info", String(plaintext!!, Charsets.UTF_8))
    }

    @Test
    fun `golden wire vectors decode and encode deterministically byte-for-byte`() {
        // Canonical golden CHAT vector
        val chatPkt = MeshPacket(
            messageId = "00010203-0405-0607-0809-0a0b0c0d0e0f",
            senderId = "node-a",
            receiverId = "node-b",
            content = "ok",
            timestamp = 1750000000000L,
            type = MeshPacket.PacketType.CHAT,
            hopCount = 0,
            maxHops = 7,
            priority = 0
        )
        val chatHex = chatPkt.toCompactBytes().toHex()
        // Golden CHAT frame pinned verbatim:
        val expectedChatHex = "4e0108011210000102030405060708090a0b0c0d0e0f22066e6f64652d612a066e6f64652d624080b883a1f7327a026f6b"
        assertEquals(expectedChatHex, chatHex)
        assertEquals(chatPkt, expectedChatHex.fromHex().toMeshPacket())

        // Canonical golden ACK vector
        val ackPkt = MeshPacket(
            messageId = "ack-99",
            senderId = "node-b",
            receiverId = "node-a",
            content = "00010203-0405-0607-0809-0a0b0c0d0e0f",
            timestamp = 1750000001000L,
            type = MeshPacket.PacketType.ACK,
            hopCount = 0,
            maxHops = 7,
            priority = 5
        )
        val ackHex = ackPkt.toCompactBytes().toHex()
        val expectedAckHex = "4e0108041a0661636b2d393922066e6f64652d622a066e6f64652d6140e8bf83a1f732580a7a24" +
            "30303031303230332d303430352d303630372d303830392d306130623063306430653066"
        assertEquals(expectedAckHex, ackHex)
        assertEquals(ackPkt, expectedAckHex.fromHex().toMeshPacket())

        // Canonical golden SOS vector (GPS + medical alert, <= 180 B)
        val sosUuid = "550e8400-e29b-41d4-a716-446655440000"
        val sosData = SosPacketData(
            uuid = sosUuid,
            senderId = "victim-1",
            emergencyType = SosPacketData.EmergencyType.MEDICAL,
            severity = 5,
            latitude = 12.9716,
            longitude = 77.5946,
            message = "SOS",
            timestamp = 1750000000000L,
            hopCount = 0,
            status = SosPacketData.SosStatus.PENDING
        )
        val sosPkt = MeshPacket(
            messageId = sosUuid,
            senderId = "victim-1",
            receiverId = "*",
            content = sosData.toJson(),
            timestamp = 1750000000000L,
            type = MeshPacket.PacketType.SOS,
            maxHops = 7,
            priority = 10
        )
        val sosCompact = sosPkt.toCompactBytes()
        assertTrue("Golden SOS compact size=${sosCompact.size} B", sosCompact.size <= 180)
        val expectedSosHex = "4e0108061210550e8400e29b41d4a716446655440000220876696374696d2d312a012a4080b883" +
            "a1f732581470017a1628013005380140c0bcda7b48a0fcffe3055203534f53"
        assertEquals(expectedSosHex, sosCompact.toHex())
        val restoredSosPkt = expectedSosHex.fromHex().toMeshPacket()!!
        val restoredSos = SosPacketData.fromJson(restoredSosPkt.content)!!
        assertEquals(sosUuid, restoredSos.uuid)
        assertEquals(12.9716, restoredSos.latitude!!, 1e-6)
        assertEquals(77.5946, restoredSos.longitude!!, 1e-6)
        assertEquals("SOS", restoredSos.message)
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.fromHex(): ByteArray = ByteArray(length / 2) { i ->
        substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }
}
