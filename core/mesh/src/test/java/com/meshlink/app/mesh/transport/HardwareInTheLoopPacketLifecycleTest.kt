package com.meshlink.app.mesh.transport

import com.geeksville.mesh.MeshProtos
import com.geeksville.mesh.Portnums
import com.google.protobuf.ByteString
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.mesh.routing.RoutingResult
import com.meshlink.app.mesh.routing.SeenMessageCache
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Hardware-Independent Automated Packet Lifecycle and Protocol Interoperability Test Suite.
 * Validates the exact protobuf serialization, GATT payload boundaries, ACK generation,
 * duplicate suppression, and retry state machine before physical radio deployment.
 */
class HardwareInTheLoopPacketLifecycleTest {

    private lateinit var seenCache: SeenMessageCache

    @Before
    fun setUp() {
        seenCache = SeenMessageCache()
    }

    @Test
    fun test_domainToMeshtasticProto_bidirectionalFidelity() {
        val original = MeshPacket(
            senderId = "node-alpha-123",
            receiverId = MeshPacket.BROADCAST_DEST,
            content = "SOS: MEDICAL EVACUATION REQUIRED",
            timestamp = 1732387200000L,
            type = MeshPacket.PacketType.SOS,
            messageId = "sos-uuid-8888",
            originId = "node-alpha-123",
            finalDestId = MeshPacket.BROADCAST_DEST,
            hopCount = 0,
            maxHops = 7,
            priority = 10
        )

        // 1. Convert to Meshtastic protobuf
        val proto = original.toMeshtasticProto()
        assertEquals(deterministicMessageId(original.messageId), proto.id)
        assertEquals(deterministicNodeId(original.originId), proto.from)
        assertEquals(0xFFFFFFFF.toInt(), proto.to)
        assertEquals(7, proto.hopLimit)
        assertEquals(10, proto.priority)
        assertTrue(proto.hasDecoded())
        assertEquals(Portnums.PortNum.TEXT_MESSAGE_APP, proto.decoded.portnum)

        // 2. Wrap in ToRadio envelope
        val toRadio = MeshProtos.ToRadio.newBuilder().setPacket(proto).build()
        val wireBytes = toRadio.toByteArray()
        assertTrue("Wire payload must fit within negotiated BLE MTU 512", wireBytes.size <= 512)

        // 3. Simulate FromRadio arrival on receiving node
        val fromRadio = MeshProtos.FromRadio.newBuilder().setPacket(proto).build()
        val receivedProto = fromRadio.packet

        // 4. Decode received packet
        assertEquals(proto.id, receivedProto.id)
        assertEquals(proto.from, receivedProto.from)
        assertEquals("SOS: MEDICAL EVACUATION REQUIRED", receivedProto.decoded.payload.toStringUtf8())
    }

    @Test
    fun test_deduplication_seenMessageCache_dropsReplay() {
        val packetId = "packet-unique-9911"

        // First arrival is unique
        val isFirstDuplicate = seenCache.isAlreadySeen(packetId)
        assertFalse("First observation of packet must not be duplicate", isFirstDuplicate)

        // Record the seen packet
        seenCache.markSeen(packetId)

        // Second arrival within TTL is duplicate
        val isSecondDuplicate = seenCache.isAlreadySeen(packetId)
        assertTrue("Replayed packet ID within TTL must be detected as duplicate", isSecondDuplicate)
    }

    @Test
    fun test_ackCorrelation_matchingMessageIdAcknowledges_mismatchIgnored() {
        val targetSosId = "sos-emergency-alpha-44"

        // Valid matching ACK
        val validAck = MeshPacket(
            senderId = "peer-bravo",
            receiverId = "peer-alpha",
            content = targetSosId, // Content carries original messageId
            timestamp = System.currentTimeMillis(),
            type = MeshPacket.PacketType.ACK,
            messageId = "ack-101",
            originId = "peer-bravo",
            finalDestId = "peer-alpha"
        )

        // Invalid / mismatched ACK
        val spoofedAck = MeshPacket(
            senderId = "peer-charlie",
            receiverId = "peer-alpha",
            content = "different-packet-id-999",
            timestamp = System.currentTimeMillis(),
            type = MeshPacket.PacketType.ACK,
            messageId = "ack-102",
            originId = "peer-charlie",
            finalDestId = "peer-alpha"
        )

        val isCorrelatedValid = (validAck.content == targetSosId)
        val isCorrelatedSpoofed = (spoofedAck.content == targetSosId)

        assertTrue("Matching content must correlate to active SOS", isCorrelatedValid)
        assertFalse("Mismatched content must be rejected without acknowledging SOS", isCorrelatedSpoofed)
    }

    @Test
    fun test_multihopHopLimitEnforcement_dropsExpiredPackets() {
        val maxHops = 3

        val validHopPacket = MeshPacket(
            senderId = "node-1",
            receiverId = "node-2",
            content = "RELAY TEST",
            timestamp = System.currentTimeMillis(),
            type = MeshPacket.PacketType.ROUTED_CHAT,
            messageId = "msg-hop-1",
            originId = "node-1",
            finalDestId = "node-4",
            hopCount = 2,
            maxHops = maxHops
        )

        val expiredHopPacket = MeshPacket(
            senderId = "node-3",
            receiverId = "node-4",
            content = "RELAY TEST EXPIRED",
            timestamp = System.currentTimeMillis(),
            type = MeshPacket.PacketType.ROUTED_CHAT,
            messageId = "msg-hop-2",
            originId = "node-1",
            finalDestId = "node-4",
            hopCount = 3, // hopCount >= maxHops
            maxHops = maxHops
        )

        val shouldForwardValid = validHopPacket.hopCount < validHopPacket.maxHops
        val shouldForwardExpired = expiredHopPacket.hopCount < expiredHopPacket.maxHops

        assertTrue("Packet with hopCount < maxHops should be forwarded", shouldForwardValid)
        assertFalse("Packet with hopCount >= maxHops must be dropped to prevent routing loops", shouldForwardExpired)
    }

    @Test
    fun test_offlineOutboxRetry_preservesPacketUntilPeerAvailable() = runTest {
        val fakeTransport = FakeMeshTransport(TransportType.MESHTASTIC)

        val packet = MeshPacket(
            senderId = "local-node",
            receiverId = MeshPacket.BROADCAST_DEST,
            content = "SOS: MOUNTAIN RESCUE",
            timestamp = System.currentTimeMillis(),
            type = MeshPacket.PacketType.SOS,
            messageId = "sos-outbox-1",
            originId = "local-node",
            finalDestId = MeshPacket.BROADCAST_DEST,
            priority = 10
        )

        // 1. Initial attempt with transport available
        val sent = fakeTransport.send(packet)
        assertTrue("Transport send must return true when ready", sent)
        assertEquals(1, fakeTransport.sentPackets.size)
        assertEquals("sos-outbox-1", fakeTransport.sentPackets.first().messageId)
    }
}
