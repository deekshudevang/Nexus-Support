package com.meshlink.app.mesh.routing

import android.app.NotificationManager
import android.content.Context
import com.meshlink.app.crypto.cipher.EciesService
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.session.SessionKeyStore
import com.meshlink.app.domain.model.KnownDevice
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.MeshPacket.PacketType
import com.meshlink.app.domain.model.NodeRole
import com.meshlink.app.domain.model.NodeStatus
import com.meshlink.app.domain.model.PendingMessage
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.MessageRepository
import com.meshlink.app.domain.repository.PendingMessageRepository
import com.meshlink.app.domain.repository.SosRepository
import com.meshlink.app.domain.repository.UserProfileManager
import com.meshlink.app.mesh.transport.SosBeaconCodec
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import javax.crypto.SecretKey
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MeshRouterCharacterizationTest {

    private lateinit var context: Context
    private lateinit var notificationManager: NotificationManager
    private lateinit var routingTable: RoutingTable
    private lateinit var seenMessageCache: SeenMessageCache
    private lateinit var seenBeaconCache: SeenMessageCache
    private lateinit var encryptionService: EncryptionService
    private lateinit var eciesService: EciesService
    private lateinit var sessionKeyStore: SessionKeyStore
    private lateinit var messageRepository: MessageRepository
    private lateinit var deviceRepository: DeviceRepository
    private lateinit var pendingMessageRepository: PendingMessageRepository
    private lateinit var userProfileManager: UserProfileManager
    private lateinit var sosRepository: SosRepository

    private var nowMs: Long = 10_000_000L
    private val replayDrops = mutableListOf<MeshPacket>()
    private val myDeviceId = "LOCAL_NODE_A"

    @Before
    fun setUp() {
        nowMs = 10_000_000L
        replayDrops.clear()
        context = mockk(relaxed = true)
        notificationManager = mockk(relaxed = true)
        every { context.getSystemService(Context.NOTIFICATION_SERVICE) } returns notificationManager

        routingTable = RoutingTable(myDeviceId)
        seenMessageCache = SeenMessageCache()
        seenBeaconCache = SeenMessageCache()
        encryptionService = mockk(relaxed = true)
        eciesService = mockk(relaxed = true)
        sessionKeyStore = mockk(relaxed = true)
        messageRepository = mockk(relaxed = true)
        deviceRepository = mockk(relaxed = true)
        pendingMessageRepository = mockk(relaxed = true)
        userProfileManager = mockk(relaxed = true)
        every { userProfileManager.getDisplayName() } returns "Responder Alpha"
        sosRepository = mockk(relaxed = true)
    }

    private fun buildRouter(): MeshRouter = MeshRouter(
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
        userProfileManager = userProfileManager,
        seenBeaconCache = seenBeaconCache,
        clock = { nowMs },
        sosRepository = sosRepository,
        onReplayDropped = { replayDrops.add(it) }
    )

    @Test
    fun `beacon path enforces per-source and global rate limits and tags unverified sender`() = runTest {
        val router = buildRouter()
        val srcHash = 424242
        val firstBeacon = MeshPacket(
            senderId = srcHash.toString(),
            receiverId = MeshPacket.BROADCAST_DEST,
            content = """{"emergencyType":"MEDICAL","severity":5}""",
            timestamp = nowMs,
            type = PacketType.SOS,
            messageId = "sos-$srcHash-10-1",
            originId = srcHash.toString(),
            finalDestId = MeshPacket.BROADCAST_DEST,
            priority = 100
        )

        val firstRes = router.route("sos-beacon", firstBeacon, mapOf("ep1" to "PEER_1"))
        assertTrue(firstRes is RoutingResult.Processed)
        val processed = firstRes as RoutingResult.Processed
        assertEquals("Unverified Nearby SOS", processed.localMessage?.senderName)
        assertTrue("Beacons must never forward or generate ACKs", processed.forwardTargets.isEmpty())

        // Second beacon from same source within 2000ms must be dropped
        nowMs += 500L
        val rapidBeacon = firstBeacon.copy(messageId = "sos-$srcHash-11-2")
        assertEquals(RoutingResult.Drop, router.route("sos-beacon", rapidBeacon, emptyMap()))

        // Advance past global window and hit MAX_BEACONS_PER_MINUTE_GLOBAL across distinct hashes
        nowMs += 65_000L
        for (idx in 0 until MeshRouter.MAX_BEACONS_PER_MINUTE_GLOBAL) {
            val h = 900_000 + idx
            val pkt = firstBeacon.copy(senderId = h.toString(), originId = h.toString(), messageId = "sos-$h-1-$idx")
            val r = router.route("sos-beacon", pkt, emptyMap())
            assertTrue("Expected beacon #$idx within minute budget to process", r is RoutingResult.Processed)
        }

        val overLimitHash = 999_999
        val overLimit = firstBeacon.copy(
            senderId = overLimitHash.toString(),
            originId = overLimitHash.toString(),
            messageId = "sos-$overLimitHash-1-99"
        )
        assertEquals(RoutingResult.Drop, router.route("sos-beacon", overLimit, emptyMap()))
    }

    @Test
    fun `duplicate authenticated packet triggers onReplayDropped callback`() = runTest {
        val router = buildRouter()
        val packet = MeshPacket(
            senderId = "PEER_B",
            receiverId = MeshPacket.BROADCAST_DEST,
            content = "hello",
            timestamp = nowMs,
            type = PacketType.BROADCAST,
            messageId = "DUP-CB-1",
            originId = "PEER_B",
            finalDestId = MeshPacket.BROADCAST_DEST
        )
        assertTrue(router.route("ep_b", packet, emptyMap()) is RoutingResult.Processed)
        assertEquals(RoutingResult.Drop, router.route("ep_b", packet, emptyMap()))
        assertEquals(listOf("DUP-CB-1"), replayDrops.map { it.messageId })
    }

    @Test
    fun `incoming ROUTED_CHAT decrypts ECIES, extracts maps URL coords, updates display name, and ACKs`() = runTest {
        val router = buildRouter()
        val existingPeer = KnownDevice("PEER_C", "Old Name", ByteArray(32), 500L)
        coEvery { deviceRepository.getDeviceById("PEER_C") } returns existingPeer
        every { eciesService.decryptFromBase64("cipher-b64") } returns
            "Meet at https://maps.google.com/?q=12.9716,77.5946 asap".toByteArray()

        val packet = MeshPacket(
            senderId = "RELAY_1",
            receiverId = myDeviceId,
            content = "cipher-b64",
            timestamp = nowMs,
            type = PacketType.ROUTED_CHAT,
            messageId = "ROUTED-MSG-1",
            originId = "PEER_C",
            finalDestId = myDeviceId,
            hopCount = 1,
            maxHops = 7,
            routeHistory = listOf("PEER_C", "RELAY_1"),
            senderName = "New Name"
        )

        val res = router.route("ep_r1", packet, mapOf("ep_c" to "PEER_C", "ep_r1" to "RELAY_1"))
        assertTrue(res is RoutingResult.Processed)
        val processed = res as RoutingResult.Processed
        assertEquals("ROUTED-MSG-1", processed.localMessage?.id)
        coVerify { deviceRepository.updateLocation("PEER_C", 12.9716, 77.5946) }
        coVerify { deviceRepository.updateDisplayName("PEER_C", "New Name") }

        val ack = processed.forwardTargets.single()
        assertEquals(PacketType.ACK, ack.packet.type)
        assertEquals("ep_c", ack.endpointId)
        assertEquals("ROUTED-MSG-1", ack.packet.content)
        assertEquals(1, ack.packet.priority)
    }

    @Test
    fun `transit ROUTED_CHAT for another peer forwards cleanly without local decrypt or ACK`() = runTest {
        val router = buildRouter()
        routingTable.addLink(myDeviceId, "RELAY_2")
        routingTable.addLink("RELAY_2", "DEST_Z")

        val packet = MeshPacket(
            senderId = "ORIG_X",
            receiverId = myDeviceId,
            content = "opaque-ecies-blob",
            timestamp = nowMs,
            type = PacketType.ROUTED_CHAT,
            messageId = "TRANSIT-1",
            originId = "ORIG_X",
            finalDestId = "DEST_Z",
            hopCount = 1,
            maxHops = 7,
            routeHistory = listOf("ORIG_X")
        )

        val res = router.route("ep_orig", packet, mapOf("ep_orig" to "ORIG_X", "ep_r2" to "RELAY_2"))
        assertTrue(res is RoutingResult.Processed)
        val processed = res as RoutingResult.Processed
        assertNull(processed.localMessage)
        val fwd = processed.forwardTargets.single()
        assertEquals("ep_r2", fwd.endpointId)
        assertEquals(PacketType.ROUTED_CHAT, fwd.packet.type)
        assertEquals(2, fwd.packet.hopCount)
        assertEquals(listOf("ORIG_X", myDeviceId), fwd.packet.routeHistory)
        assertEquals(myDeviceId, fwd.packet.senderId)
        coVerify(exactly = 0) { messageRepository.insertMessage(any()) }
    }

    @Test
    fun `buildAndRoute selects direct CHAT with session key, ROUTED_CHAT when queued offline, or UnknownDestination`() = runTest {
        val router = buildRouter()
        val key = mockk<SecretKey>()
        every { sessionKeyStore.getSessionKey("ep_direct") } returns key
        every { encryptionService.encrypt(any(), key) } returns byteArrayOf(1, 2, 3)

        val directRes = router.buildAndRoute("PEER_DIRECT", "hi", mapOf("ep_direct" to "PEER_DIRECT"), nowMs)
        assertTrue(directRes is RoutingResult.Processed)
        val directTarget = (directRes as RoutingResult.Processed).forwardTargets.single()
        assertEquals(PacketType.CHAT, directTarget.packet.type)
        assertEquals("ep_direct", directTarget.endpointId)

        // Known peer, currently offline -> ECIES queued
        coEvery { deviceRepository.getDeviceById("PEER_OFFLINE") } returns KnownDevice("PEER_OFFLINE", "Off", ByteArray(32), 100L)
        every { eciesService.encryptToBase64(any(), any()) } returns "ecies-b64"
        val queuedRes = router.buildAndRoute("PEER_OFFLINE", "offline msg", emptyMap(), nowMs)
        assertTrue(queuedRes is RoutingResult.Queued)
        coVerify { pendingMessageRepository.enqueue(match { it.targetDeviceId == "PEER_OFFLINE" }) }

        // Unknown destination -> UnknownDestination
        coEvery { deviceRepository.getDeviceById("PEER_UNKNOWN") } returns null
        val unknownRes = router.buildAndRoute("PEER_UNKNOWN", "hello", emptyMap(), nowMs)
        assertEquals(RoutingResult.UnknownDestination("PEER_UNKNOWN"), unknownRes)
    }

    @Test
    fun `buildHeartbeat, buildLocationSync, and buildStatusUpdate preserve packet types, TTLs, and side effects`() = runTest {
        val router = buildRouter()
        routingTable.updateLinks("NEIGHBOR_1", listOf(myDeviceId), 80)
        val peers = mapOf("ep_1" to "NEIGHBOR_1")

        val hb = router.buildHeartbeat(73, peers) as RoutingResult.Processed
        assertEquals(PacketType.HEARTBEAT, hb.forwardTargets.single().packet.type)
        assertEquals(2, hb.forwardTargets.single().packet.maxHops)
        assertEquals(0, hb.forwardTargets.single().packet.priority)
        assertTrue(hb.forwardTargets.single().packet.content.contains("73"))

        val loc = router.buildLocationSync("""{"seq":1}""", peers) as RoutingResult.Processed
        assertEquals(PacketType.LOCATION_SYNC, loc.forwardTargets.single().packet.type)
        assertEquals(5, loc.forwardTargets.single().packet.maxHops)
        assertEquals(2, loc.forwardTargets.single().packet.priority)

        val status = NodeStatus(deviceId = myDeviceId, displayName = "Alpha", role = NodeRole.MEDIC, needsHelp = false, timestamp = nowMs)
        val statusRes = router.buildStatusUpdate(status, peers) as RoutingResult.Processed
        assertEquals(PacketType.STATUS_UPDATE, statusRes.forwardTargets.single().packet.type)
        assertEquals(1, statusRes.forwardTargets.single().packet.priority)
        assertEquals(NodeRole.MEDIC, routingTable.getNodeStatus(myDeviceId)?.role)
    }

    @Test
    fun `route handles STATUS_UPDATE, LOCATION_SYNC, and ACK with pending cleanup and hopAck`() = runTest {
        val router = buildRouter()
        val peerStatus = NodeStatus(deviceId = "PEER_S", displayName = "Medic", role = NodeRole.MEDIC, batteryLevel = 66, timestamp = nowMs)
        val statusPkt = MeshPacket(
            senderId = "PEER_S",
            receiverId = MeshPacket.BROADCAST_DEST,
            content = peerStatus.toJson(),
            timestamp = nowMs,
            type = PacketType.STATUS_UPDATE,
            messageId = "STAT-1",
            originId = "PEER_S",
            finalDestId = MeshPacket.BROADCAST_DEST
        )
        assertTrue(router.route("ep_s", statusPkt, emptyMap()) is RoutingResult.Processed)
        assertEquals(NodeRole.MEDIC, routingTable.getNodeStatus("PEER_S")?.role)

        val locPkt = MeshPacket(
            senderId = "PEER_S",
            receiverId = MeshPacket.BROADCAST_DEST,
            content = """{"clock":1}""",
            timestamp = nowMs,
            type = PacketType.LOCATION_SYNC,
            messageId = "LOC-1",
            originId = "PEER_S",
            finalDestId = MeshPacket.BROADCAST_DEST
        )
        val locRes = router.route("ep_s", locPkt, mapOf("ep_s" to "PEER_S", "ep_other" to "OTHER")) as RoutingResult.Processed
        assertNull(locRes.localMessage)
        assertEquals(listOf("ep_other"), locRes.forwardTargets.map { it.endpointId })

        val pendingList = mutableListOf(
            PendingMessage(
                id = "pend-ack-1",
                packetJson = "{\"messageId\":\"ORIG-SOS-77\",\"senderId\":\"$myDeviceId\"," +
                    "\"receiverId\":\"*\",\"content\":\"sos\",\"timestamp\":1000,\"type\":\"SOS\"}",
                targetDeviceId = "*",
                enqueuedAt = nowMs - 1000L,
                expiresAt = nowMs + 60_000L,
                priority = 10
            )
        )
        coEvery { pendingMessageRepository.getAllPending() } answers { pendingList.toList() }
        coEvery { pendingMessageRepository.remove(any()) } answers {
            pendingList.removeAll { it.id == firstArg<String>() }
            Unit
        }

        val ackPkt = MeshPacket(
            senderId = "PEER_S",
            receiverId = myDeviceId,
            content = "ORIG-SOS-77",
            timestamp = nowMs,
            type = PacketType.ACK,
            messageId = "ACK-77",
            originId = "PEER_S",
            finalDestId = myDeviceId
        )
        router.route("ep_s", ackPkt, emptyMap())
        coVerify { messageRepository.updateMessageStatus("ORIG-SOS-77", 2) }
        coVerify { sosRepository.recordHopAck("ORIG-SOS-77", nowMs) }
        assertTrue("ACK must delete matching pending queue entry", pendingList.isEmpty())
    }

    @Test
    fun `flushPendingQueue skips corrupt JSON and floods critical SOS epidemically without dequeuing`() = runTest {
        val router = buildRouter()
        val stored = mutableListOf(
            PendingMessage(
                id = "corrupt-1",
                packetJson = "{not valid json",
                targetDeviceId = "DEST_X",
                enqueuedAt = nowMs - 5000L,
                expiresAt = nowMs + 60_000L,
                priority = 1
            ),
            PendingMessage(
                id = "epi-sos-1",
                packetJson = "{\"messageId\":\"SOS-EPI-1\",\"senderId\":\"$myDeviceId\"," +
                    "\"receiverId\":\"*\",\"content\":\"help\",\"timestamp\":1000," +
                    "\"type\":\"SOS\",\"originId\":\"$myDeviceId\",\"finalDestId\":\"*\"," +
                    "\"hopCount\":4,\"maxHops\":10,\"priority\":10}",
                targetDeviceId = "*",
                enqueuedAt = nowMs - 1000L,
                expiresAt = nowMs + 60_000L,
                priority = 10
            )
        )
        coEvery { pendingMessageRepository.getAllPending() } answers { stored.toList() }

        val targets = router.flushPendingQueue(mapOf("ep_1" to "PEER_1", "ep_2" to "PEER_2"))
        assertEquals(2, targets.size)
        assertTrue(targets.all { it.packet.messageId == "SOS-EPI-1" && it.packet.hopCount == 0 && it.pendingMessageId == null })
        coVerify(exactly = 0) { pendingMessageRepository.remove(any()) }
        assertFalse(stored.isEmpty())
    }

    @Test
    fun `SosBeaconCodec crc32 helper aligns authenticated beacon merge window in MeshRouter`() = runTest {
        val router = buildRouter()
        val peerId = "DEVICE_MERGE_1"
        val peerHash = SosBeaconCodec.crc32(peerId.toByteArray())
        val beaconId = "sos-$peerHash-42-7"
        val beaconPkt = MeshPacket(
            senderId = peerHash.toString(),
            receiverId = MeshPacket.BROADCAST_DEST,
            content = """{"emergencyType":"FIRE","severity":4}""",
            timestamp = nowMs,
            type = PacketType.SOS,
            messageId = beaconId,
            originId = peerHash.toString(),
            finalDestId = MeshPacket.BROADCAST_DEST,
            priority = 100
        )
        router.route("sos-beacon", beaconPkt, emptyMap())

        val authSos = MeshPacket(
            senderId = peerId,
            receiverId = MeshPacket.BROADCAST_DEST,
            content = """{"uuid":"SOS-AUTH-MERGE","senderId":"$peerId","beaconKey":"$beaconId","message":"Fire"}""",
            timestamp = nowMs + 100L,
            type = PacketType.SOS,
            messageId = "SOS-AUTH-MERGE",
            originId = peerId,
            finalDestId = MeshPacket.BROADCAST_DEST,
            priority = 10
        )
        router.route("ep_m", authSos, mapOf("ep_m" to peerId))
        coVerify(exactly = 1) { messageRepository.deleteMessage(beaconId) }
        assertNotNull(authSos.messageId)
    }
}
