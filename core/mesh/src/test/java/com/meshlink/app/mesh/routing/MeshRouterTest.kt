package com.meshlink.app.mesh.routing

import android.app.NotificationManager
import android.content.Context
import com.meshlink.app.crypto.cipher.EciesService
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.session.SessionKeyStore
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.MessageRepository
import com.meshlink.app.domain.repository.PendingMessageRepository
import com.meshlink.app.domain.repository.UserProfileManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MeshRouterTest {

    private lateinit var meshRouter: MeshRouter
    private val routingTable: RoutingTable = RoutingTable("DEVICE_A")
    private val seenMessageCache: SeenMessageCache = SeenMessageCache()
    private val encryptionService: EncryptionService = mockk()
    private val eciesService: EciesService = mockk()
    private val sessionKeyStore: SessionKeyStore = mockk()
    private val messageRepository: MessageRepository = mockk(relaxed = true)
    private val deviceRepository: DeviceRepository = mockk(relaxed = true)
    private val pendingMessageRepository: PendingMessageRepository = mockk(relaxed = true)
    private val userProfileManager: UserProfileManager = mockk(relaxed = true)
    private val context: Context = mockk(relaxed = true)
    private val notificationManager: NotificationManager = mockk(relaxed = true)

    private val myDeviceId = "DEVICE_A"

    @Before
    fun setup() {
        every { context.getSystemService(Context.NOTIFICATION_SERVICE) } returns notificationManager

        meshRouter = MeshRouter(
            context = context,
            myDeviceId = myDeviceId,
            routingTable = routingTable,
            seenMessageCache = seenMessageCache,
            encryptionService = encryptionService,
            eciesService = eciesService,
            sessionKeyStore = sessionKeyStore,
            messageRepository = messageRepository,
            deviceRepository = deviceRepository,
            pendingMessageRepository = pendingMessageRepository,
            userProfileManager = userProfileManager
        )
    }

    @Test
    fun `route drops packet if TTL is exceeded`() = runTest {
        val packet = MeshPacket(
            senderId = "DEVICE_B",
            receiverId = "DEVICE_C",
            content = "Hello",
            timestamp = 1000L,
            // TTL limit reached
            hopCount = 7,
            maxHops = 7
        )

        val result = meshRouter.route("endpoint_b", packet, emptyMap())
        assertEquals("Packet should be dropped due to TTL", RoutingResult.Drop, result)
    }

    @Test
    fun `route drops duplicate packets using seenMessageCache`() = runTest {
        val packet = MeshPacket(
            senderId = "DEVICE_B",
            receiverId = "DEVICE_C",
            content = "Hello",
            timestamp = 1000L,
            messageId = "MSG_123"
        )

        // First route should process it
        val result1 = meshRouter.route("endpoint_b", packet, emptyMap())
        assertTrue("First packet should be processed", result1 is RoutingResult.Processed)

        // Second route with same messageId should be dropped
        val result2 = meshRouter.route("endpoint_b", packet, emptyMap())
        assertEquals("Duplicate packet should be dropped", RoutingResult.Drop, result2)
    }

    @Test
    fun `route generates ACK when receiving SOS from another peer`() = runTest {
        val sosPacket = MeshPacket(
            senderId = "DEVICE_B",
            receiverId = MeshPacket.BROADCAST_DEST,
            content = "SOS EMERGENCY",
            timestamp = 1000L,
            type = MeshPacket.PacketType.SOS,
            messageId = "SOS_EMERGENCY_123",
            originId = "DEVICE_B",
            finalDestId = MeshPacket.BROADCAST_DEST,
            hopCount = 0,
            maxHops = 10,
            priority = 10
        )

        val connectedPeers = mapOf("ep_b" to "DEVICE_B")
        val result = meshRouter.route("ep_b", sosPacket, connectedPeers)

        assertTrue("SOS packet should be processed", result is RoutingResult.Processed)
        val processed = result as RoutingResult.Processed

        // Verify that an ACK forward target was generated back to DEVICE_B
        val ackTarget = processed.forwardTargets.firstOrNull { it.packet.type == MeshPacket.PacketType.ACK }
        org.junit.Assert.assertNotNull("Peer should generate ACK for incoming SOS", ackTarget)
        assertEquals("ACK content should be SOS messageId", "SOS_EMERGENCY_123", ackTarget!!.packet.content)
        assertEquals("ACK receiverId should be origin peer", "DEVICE_B", ackTarget.packet.receiverId)
        assertEquals("ACK priority should be emergency high", 10, ackTarget.packet.priority)
    }

    @Test
    fun `route handles incoming ACK by updating message repository status to 2`() = runTest {
        val ackPacket = MeshPacket(
            senderId = "DEVICE_B",
            receiverId = myDeviceId,
            content = "SOS_ORIGINAL_ID_456",
            timestamp = 1000L,
            type = MeshPacket.PacketType.ACK,
            messageId = "ACK_789",
            originId = "DEVICE_B",
            finalDestId = myDeviceId
        )

        val result = meshRouter.route("ep_b", ackPacket, mapOf("ep_b" to "DEVICE_B"))

        assertTrue(result is RoutingResult.Processed)
        io.mockk.coVerify { messageRepository.updateMessageStatus("SOS_ORIGINAL_ID_456", 2) }
    }

    @Test
    fun `buildSos inserts message with status 1 and enqueues to pending store-and-forward queue`() = runTest {
        val content = """{"uuid":"SOS_UUID_TEST","message":"Need medical assistance"}"""
        val result = meshRouter.buildSos(content, emptyMap())

        assertTrue(result is RoutingResult.Processed)
        io.mockk.coVerify {
            messageRepository.insertMessage(match { it.id == "SOS_UUID_TEST" && it.status == 1 && it.isSos })
            pendingMessageRepository.enqueue(match { it.packetJson.contains("SOS_UUID_TEST") })
        }
    }

    @Test
    fun `route incoming SOS extracts GPS coordinates from JSON content and updates device location`() = runTest {
        val sosPacket = MeshPacket(
            senderId = "DEVICE_B",
            receiverId = "*",
            content = """{"emergencyType":"MEDICAL","severity":5,"lat":12.9716,"lon":77.5946}""",
            timestamp = 1000L,
            type = MeshPacket.PacketType.SOS,
            messageId = "SOS_LOC_123",
            originId = "DEVICE_B",
            finalDestId = MeshPacket.BROADCAST_DEST
        )

        val result = meshRouter.route("ep_b", sosPacket, mapOf("ep_b" to "DEVICE_B"))
        assertTrue(result is RoutingResult.Processed)
        io.mockk.coVerify { deviceRepository.updateLocation("DEVICE_B", 12.9716, 77.5946) }
    }

    @Test
    fun `route incoming SOS ignores placeholder 0_0 coordinates and out of bounds coordinates`() = runTest {
        val placeholderPacket = MeshPacket(
            senderId = "DEVICE_C",
            receiverId = "*",
            content = """{"emergencyType":"FIRE","severity":3,"lat":0.0,"lon":0.0}""",
            timestamp = 1000L,
            type = MeshPacket.PacketType.SOS,
            messageId = "SOS_LOC_PLACEHOLDER",
            originId = "DEVICE_C",
            finalDestId = MeshPacket.BROADCAST_DEST
        )

        meshRouter.route("ep_c", placeholderPacket, mapOf("ep_c" to "DEVICE_C"))
        io.mockk.coVerify(exactly = 0) { deviceRepository.updateLocation("DEVICE_C", any(), any()) }

        val oobPacket = MeshPacket(
            senderId = "DEVICE_D",
            receiverId = "*",
            content = """{"emergencyType":"LOST","severity":3,"lat":95.0,"lon":200.0}""",
            timestamp = 1000L,
            type = MeshPacket.PacketType.SOS,
            messageId = "SOS_LOC_OOB",
            originId = "DEVICE_D",
            finalDestId = MeshPacket.BROADCAST_DEST
        )

        meshRouter.route("ep_d", oobPacket, mapOf("ep_d" to "DEVICE_D"))
        io.mockk.coVerify(exactly = 0) { deviceRepository.updateLocation("DEVICE_D", any(), any()) }
    }

    @Test
    fun `route incoming SOS from beacon and mesh creates single authoritative ACK and alerts`() = runTest {
        val deviceBHash = com.meshlink.app.mesh.transport.SosBeaconCodec.crc32("DEVICE_B".toByteArray())
        val beaconId = "sos-$deviceBHash-500-1"
        // Beacon alert arrives first
        val beaconPacket = MeshPacket(
            senderId = deviceBHash.toString(),
            receiverId = MeshPacket.BROADCAST_DEST,
            content = """{"emergencyType":"MEDICAL","severity":5,"lat":12.9716,"lon":77.5946}""",
            timestamp = 1000L,
            type = MeshPacket.PacketType.SOS,
            messageId = beaconId,
            originId = deviceBHash.toString(),
            finalDestId = MeshPacket.BROADCAST_DEST,
            priority = 100
        )

        val beaconResult = meshRouter.route("sos-beacon", beaconPacket, mapOf("ep_b" to "DEVICE_B"))
        assertTrue(beaconResult is RoutingResult.Processed)
        val beaconTargets = (beaconResult as RoutingResult.Processed).forwardTargets
        // Beacon is unauthenticated: NO ACK, NO relay targets
        assertEquals(0, beaconTargets.size)

        // Structured authenticated SOS arrives from same sender over mesh carrying matching beaconKey
        val meshSosPacket = MeshPacket(
            senderId = "DEVICE_B",
            receiverId = MeshPacket.BROADCAST_DEST,
            content = "{\"uuid\":\"SOS-UUID-AUTH-999\",\"senderId\":\"DEVICE_B\",\"emergencyType\":\"MEDICAL\"," +
                "\"severity\":5,\"latitude\":12.9716,\"longitude\":77.5946,\"message\":\"Help!\"," +
                "\"beaconKey\":\"$beaconId\"}",
            timestamp = 1010L,
            type = MeshPacket.PacketType.SOS,
            messageId = "SOS-UUID-AUTH-999",
            originId = "DEVICE_B",
            finalDestId = MeshPacket.BROADCAST_DEST,
            priority = 10
        )

        val meshResult = meshRouter.route("ep_b", meshSosPacket, mapOf("ep_b" to "DEVICE_B"))
        assertTrue(meshResult is RoutingResult.Processed)
        val meshTargets = (meshResult as RoutingResult.Processed).forwardTargets

        // Mesh SOS generates verified ACK targeting DEVICE_B with exact SOS messageId
        val ackTarget = meshTargets.firstOrNull { it.packet.type == MeshPacket.PacketType.ACK }
        org.junit.Assert.assertNotNull(ackTarget)
        assertEquals("SOS-UUID-AUTH-999", ackTarget!!.packet.content)
        assertEquals("DEVICE_B", ackTarget.packet.receiverId)

        // Verify beacon was persisted as unverified, then deleted when merged into authenticated SOS
        io.mockk.coVerify { messageRepository.insertMessage(match { it.id == beaconId }) }
        io.mockk.coVerify { messageRepository.insertMessage(match { it.id == "SOS-UUID-AUTH-999" }) }
        io.mockk.coVerify { messageRepository.deleteMessage(beaconId) }
    }

    @Test
    fun `route incoming SOS reverse arrival - mesh SOS arrives first then beacon arrives second links cleanly`() = runTest {
        val deviceBHash = com.meshlink.app.mesh.transport.SosBeaconCodec.crc32("DEVICE_B".toByteArray())
        val beaconId = "sos-$deviceBHash-500-1"

        // 1. Mesh SOS arrives first
        val meshSosPacket = MeshPacket(
            senderId = "DEVICE_B",
            receiverId = MeshPacket.BROADCAST_DEST,
            content = "{\"uuid\":\"SOS-UUID-REVERSE-1\",\"senderId\":\"DEVICE_B\",\"emergencyType\":\"FIRE\"," +
                "\"severity\":4,\"latitude\":13.0,\"longitude\":77.6,\"message\":\"Fire in sector 4\"," +
                "\"beaconKey\":\"$beaconId\"}",
            timestamp = 1000L,
            type = MeshPacket.PacketType.SOS,
            messageId = "SOS-UUID-REVERSE-1",
            originId = "DEVICE_B",
            finalDestId = MeshPacket.BROADCAST_DEST,
            priority = 10
        )

        val meshResult = meshRouter.route("ep_b", meshSosPacket, mapOf("ep_b" to "DEVICE_B"))
        assertTrue("Mesh SOS should be processed", meshResult is RoutingResult.Processed)
        io.mockk.coVerify { messageRepository.insertMessage(match { it.id == "SOS-UUID-REVERSE-1" }) }

        // 2. Beacon arrives second
        val beaconPacket = MeshPacket(
            senderId = deviceBHash.toString(),
            receiverId = MeshPacket.BROADCAST_DEST,
            content = """{"emergencyType":"FIRE","severity":4,"lat":13.0,"lon":77.6}""",
            timestamp = 1020L,
            type = MeshPacket.PacketType.SOS,
            messageId = beaconId,
            originId = deviceBHash.toString(),
            finalDestId = MeshPacket.BROADCAST_DEST,
            priority = 100
        )

        val beaconResult = meshRouter.route("sos-beacon", beaconPacket, mapOf("ep_b" to "DEVICE_B"))
        assertTrue("Beacon result should be processed", beaconResult is RoutingResult.Processed)
        val processedBeacon = beaconResult as RoutingResult.Processed

        // Verified: linked to existing authenticated alert -> localMessage is null, no ACK, no forwarding
        org.junit.Assert.assertNull("Beacon should link to existing auth alert and produce null localMessage", processedBeacon.localMessage)
        assertEquals("Beacon should have 0 forward targets", 0, processedBeacon.forwardTargets.size)
        // Beacon should NOT be inserted as duplicate message
        io.mockk.coVerify(exactly = 0) { messageRepository.insertMessage(match { it.id == beaconId }) }
    }

    @Test
    fun `buildSos persists priority 10 and flushPendingQueue prioritizes SOS ahead of low-priority chat`() = runTest {
        val stored = mutableListOf<com.meshlink.app.domain.model.PendingMessage>()
        coEvery { pendingMessageRepository.getAllPending() } answers {
            stored.sortedWith(compareByDescending<com.meshlink.app.domain.model.PendingMessage> { it.priority }.thenBy { it.enqueuedAt })
        }
        coEvery { pendingMessageRepository.enqueue(any()) } answers {
            stored.add(firstArg())
            Unit
        }
        coEvery { pendingMessageRepository.remove(any()) } answers {
            val id = firstArg<String>()
            stored.removeAll { it.id == id }
            Unit
        }

        // Seed low-priority queued chat packet (priority 0)
        stored.add(
            com.meshlink.app.domain.model.PendingMessage(
                id = "low-prio-1",
                packetJson = "{\"messageId\":\"low-1\",\"senderId\":\"DEVICE_A\",\"receiverId\":\"DEVICE_Z\"," +
                    "\"content\":\"hello\",\"timestamp\":1000,\"type\":\"CHAT\",\"originId\":\"DEVICE_A\"," +
                    "\"finalDestId\":\"DEVICE_Z\",\"hopCount\":0,\"maxHops\":7,\"routeHistory\":[],\"priority\":0}",
                targetDeviceId = "DEVICE_Z",
                enqueuedAt = 1000L,
                expiresAt = System.currentTimeMillis() + 60_000L,
                priority = 0
            )
        )

        // Now build SOS (must persist priority = 10 both on PendingMessage and inner JSON)
        meshRouter.buildSos("""{"uuid":"SOS-P10-FIRST","message":"Urgent rescue"}""", emptyMap())
        val sosEntry = stored.first { it.packetJson.contains("SOS-P10-FIRST") }
        assertEquals(10, sosEntry.priority)
        assertTrue(sosEntry.packetJson.contains("\"priority\":10"))

        val flushed = meshRouter.flushPendingQueue(mapOf("ep_z" to "DEVICE_Z"))
        assertTrue(flushed.size >= 2)
        assertEquals("SOS-P10-FIRST", flushed.first().packet.messageId)
        assertEquals(10, flushed.first().packet.priority)
    }

    @Test
    fun `enqueuePending evicts lowest-priority oldest entry at capacity and preserves P10 SOS`() = runTest {
        val stored = mutableListOf<com.meshlink.app.domain.model.PendingMessage>()
        for (i in 0 until 100) {
            stored.add(
                com.meshlink.app.domain.model.PendingMessage(
                    id = "chat-$i",
                    packetJson = "{\"messageId\":\"msg-$i\",\"senderId\":\"DEVICE_A\",\"receiverId\":\"DEST\"," +
                        "\"content\":\"c\",\"timestamp\":${1000L + i},\"type\":\"CHAT\"}",
                    targetDeviceId = "DEST",
                    enqueuedAt = 1000L + i,
                    expiresAt = System.currentTimeMillis() + 60_000L,
                    priority = if (i == 0) 0 else 2
                )
            )
        }
        coEvery { pendingMessageRepository.getAllPending() } answers { stored.toList() }
        coEvery { pendingMessageRepository.enqueue(any()) } answers {
            stored.add(firstArg())
            Unit
        }
        coEvery { pendingMessageRepository.remove(any()) } answers {
            val id = firstArg<String>()
            stored.removeAll { it.id == id }
            Unit
        }

        meshRouter.buildSos("""{"uuid":"SOS-PREEMPT-999","message":"Critical SOS"}""", emptyMap())

        assertTrue("Queue must remain bounded <= 100", stored.size <= 100)
        assertTrue("Lowest-priority entry chat-0 must be evicted first", stored.none { it.id == "chat-0" })
        assertTrue("P10 SOS must be retained in queue", stored.any { it.packetJson.contains("SOS-PREEMPT-999") })
    }

    @Test
    fun `enqueuePending filled with P10 SOS allows emergency overflow for new SOS and drops non-SOS`() = runTest {
        val stored = mutableListOf<com.meshlink.app.domain.model.PendingMessage>()
        for (i in 0 until 100) {
            stored.add(
                com.meshlink.app.domain.model.PendingMessage(
                    id = "sos-existing-$i",
                    packetJson = "{\"messageId\":\"sos-msg-$i\",\"senderId\":\"DEVICE_$i\",\"receiverId\":\"*\"," +
                        "\"content\":\"sos\",\"timestamp\":${1000L + i},\"type\":\"SOS\",\"priority\":10}",
                    targetDeviceId = "*",
                    enqueuedAt = 1000L + i,
                    expiresAt = System.currentTimeMillis() + 60_000L,
                    priority = 10
                )
            )
        }
        coEvery { pendingMessageRepository.getAllPending() } answers { stored.toList() }
        coEvery { pendingMessageRepository.enqueue(any()) } answers {
            stored.add(firstArg())
            Unit
        }
        coEvery { pendingMessageRepository.remove(any()) } answers {
            val id = firstArg<String>()
            stored.removeAll { it.id == id }
            Unit
        }

        // Regular low-priority chat must be dropped when queue is full of P10 SOS entries
        val nonUrgentChat = MeshPacket(
            senderId = "DEVICE_B",
            receiverId = "DEST",
            originId = "DEVICE_B",
            finalDestId = "DEST",
            content = "non-urgent chat",
            timestamp = 2000L,
            type = MeshPacket.PacketType.CHAT,
            messageId = "low-chat-drop-1",
            priority = 0
        )
        meshRouter.route("ep_in", nonUrgentChat, emptyMap())
        assertEquals(100, stored.size)
        assertTrue(stored.none { it.packetJson.contains("non-urgent chat") })

        // New P10 SOS must overflow rather than evict an existing P10 SOS
        meshRouter.buildSos("""{"uuid":"SOS-OVERFLOW-101","message":"Urgent overflow SOS"}""", emptyMap())
        assertEquals(101, stored.size)
        assertTrue("Oldest existing P10 SOS must remain", stored.any { it.id == "sos-existing-0" })
        assertTrue("Incoming P10 SOS must also be queued", stored.any { it.packetJson.contains("SOS-OVERFLOW-101") })
    }

    @Test
    fun `flushPendingQueue defers deletion for targeted packet until confirmPendingDispatched is invoked`() = runTest {
        val stored = mutableListOf(
            com.meshlink.app.domain.model.PendingMessage(
                id = "pend-defer-1",
                packetJson = "{\"messageId\":\"msg-defer-1\",\"senderId\":\"DEVICE_A\",\"receiverId\":\"DEVICE_Z\"," +
                    "\"content\":\"hi\",\"timestamp\":1000,\"type\":\"CHAT\",\"originId\":\"DEVICE_A\"," +
                    "\"finalDestId\":\"DEVICE_Z\",\"hopCount\":0,\"maxHops\":7,\"routeHistory\":[],\"priority\":0}",
                targetDeviceId = "DEVICE_Z",
                enqueuedAt = 1000L,
                expiresAt = System.currentTimeMillis() + 60_000L,
                priority = 0
            )
        )
        coEvery { pendingMessageRepository.getAllPending() } answers { stored.toList() }
        coEvery { pendingMessageRepository.remove(any()) } answers {
            val id = firstArg<String>()
            stored.removeAll { it.id == id }
            Unit
        }

        val flushed = meshRouter.flushPendingQueue(mapOf("ep_z" to "DEVICE_Z"))
        assertEquals(1, flushed.size)
        assertEquals("pend-defer-1", flushed.first().pendingMessageId)
        assertEquals("Row must remain until transport dispatch succeeds", 1, stored.size)

        meshRouter.confirmPendingDispatched("pend-defer-1", "msg-defer-1")
        assertTrue("Row must be removed after confirmPendingDispatched", stored.isEmpty())
        io.mockk.coVerify { messageRepository.updateMessageStatus("msg-defer-1", 1) }
    }

    @Test
    fun `simulated 3-hop chain relays SOS, avoids loops, and drops when maxHops reached`() = runTest {
        // Pure in-memory unit simulation (NOT hardware verified multi-hop)
        val routerB = MeshRouter(
            context = context,
            myDeviceId = "NODE_B",
            routingTable = RoutingTable("NODE_B"),
            seenMessageCache = SeenMessageCache(),
            encryptionService = encryptionService,
            eciesService = eciesService,
            sessionKeyStore = sessionKeyStore,
            messageRepository = messageRepository,
            deviceRepository = deviceRepository,
            pendingMessageRepository = pendingMessageRepository,
            userProfileManager = userProfileManager
        )
        val routerC = MeshRouter(
            context = context,
            myDeviceId = "NODE_C",
            routingTable = RoutingTable("NODE_C"),
            seenMessageCache = SeenMessageCache(),
            encryptionService = encryptionService,
            eciesService = eciesService,
            sessionKeyStore = sessionKeyStore,
            messageRepository = messageRepository,
            deviceRepository = deviceRepository,
            pendingMessageRepository = pendingMessageRepository,
            userProfileManager = userProfileManager
        )

        val originSos = MeshPacket(
            senderId = "NODE_A",
            receiverId = MeshPacket.BROADCAST_DEST,
            content = """{"uuid":"SIM-3HOP-1","message":"3-hop sim"}""",
            timestamp = 1000L,
            type = MeshPacket.PacketType.SOS,
            messageId = "SIM-3HOP-1",
            originId = "NODE_A",
            finalDestId = MeshPacket.BROADCAST_DEST,
            hopCount = 0,
            maxHops = 3,
            priority = 10
        )

        val resB = routerB.route("ep_a", originSos, mapOf("ep_a" to "NODE_A", "ep_c" to "NODE_C")) as RoutingResult.Processed
        val relayToC = resB.forwardTargets.first { it.endpointId == "ep_c" }.packet
        assertEquals(1, relayToC.hopCount)
        assertTrue(relayToC.routeHistory.contains("NODE_B"))

        val resC = routerC.route("ep_b", relayToC, mapOf("ep_b" to "NODE_B", "ep_d" to "NODE_D")) as RoutingResult.Processed
        val relayToD = resC.forwardTargets.first { it.endpointId == "ep_d" }.packet
        assertEquals(2, relayToD.hopCount)
        assertEquals(listOf("NODE_B", "NODE_C"), relayToD.routeHistory)

        // Loop back to B must drop because NODE_B is already in routeHistory
        assertEquals(RoutingResult.Drop, routerB.route("ep_c", relayToD, mapOf("ep_a" to "NODE_A")))

        // Exceeding maxHops drops cleanly
        val expiredPacket = relayToD.copy(messageId = "SIM-3HOP-EXPIRED", hopCount = 3, maxHops = 3)
        assertEquals(RoutingResult.Drop, routerB.route("ep_c", expiredPacket, mapOf("ep_d" to "NODE_D")))
    }

    @Test
    fun `relayed SOS with 0 downstream peers persists to pending_messages and flushes when new peer connects`() = runTest {
        val stored = mutableListOf<com.meshlink.app.domain.model.PendingMessage>()
        coEvery { pendingMessageRepository.getAllPending() } answers { stored.toList() }
        coEvery { pendingMessageRepository.enqueue(any()) } answers {
            stored.add(firstArg())
            Unit
        }

        val incomingSos = MeshPacket(
            senderId = "NODE_ORIGIN",
            receiverId = MeshPacket.BROADCAST_DEST,
            content = "{\"uuid\":\"SOS-MULE-001\",\"senderId\":\"NODE_ORIGIN\",\"emergencyType\":\"TRAPPED\"," +
                "\"severity\":5,\"message\":\"Hold and relay\"}",
            timestamp = 1000L,
            type = MeshPacket.PacketType.SOS,
            messageId = "SOS-MULE-001",
            originId = "NODE_ORIGIN",
            finalDestId = MeshPacket.BROADCAST_DEST,
            hopCount = 0,
            maxHops = 7,
            routeHistory = listOf("NODE_ORIGIN"),
            priority = 10
        )

        // Only upstream peer ep_origin is connected -> 0 downstream forward targets right now
        val result = meshRouter.route("ep_origin", incomingSos, mapOf("ep_origin" to "NODE_ORIGIN"))
        assertTrue(result is RoutingResult.Processed)
        val processed = result as RoutingResult.Processed
        assertTrue(processed.forwardTargets.none { it.packet.type == MeshPacket.PacketType.SOS })

        val persisted = stored.firstOrNull { it.packetJson.contains("SOS-MULE-001") }
        assertTrue("Relayed SOS with 0 downstream peers must be queued in pending_messages", persisted != null)
        assertEquals(10, persisted?.priority)

        // Later a downstream peer NODE_GATEWAY connects -> flushPendingQueue yields the carried SOS
        val flushed = meshRouter.flushPendingQueue(mapOf("ep_gw" to "NODE_GATEWAY"))
        val forwardedTarget = flushed.firstOrNull { it.endpointId == "ep_gw" && it.packet.messageId == "SOS-MULE-001" }
        assertTrue("Carried SOS must flush to newly connected downstream peer", forwardedTarget != null)
        assertTrue(forwardedTarget!!.packet.routeHistory.contains(myDeviceId))
        assertEquals("NODE_ORIGIN", forwardedTarget.packet.originId)
    }
}
