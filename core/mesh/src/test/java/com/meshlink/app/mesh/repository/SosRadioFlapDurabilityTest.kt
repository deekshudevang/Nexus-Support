package com.meshlink.app.mesh.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.common.api.Status
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.Payload
import com.meshlink.app.crypto.cipher.EciesService
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.session.HandshakeManager
import com.meshlink.app.crypto.session.SessionKeyStore
import com.meshlink.app.data.local.AppDatabase
import com.meshlink.app.data.repository.DeviceRepositoryImpl
import com.meshlink.app.data.repository.MessageRepositoryImpl
import com.meshlink.app.data.repository.PendingMessageRepositoryImpl
import com.meshlink.app.data.repository.SosRepositoryImpl
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.MeshErrorCode
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.domain.repository.UserProfileManager
import com.meshlink.app.mesh.battery.AdaptiveScanController
import com.meshlink.app.mesh.battery.BatteryMonitor
import com.meshlink.app.mesh.routing.MeshRouter
import com.meshlink.app.mesh.routing.RoutingTable
import com.meshlink.app.mesh.routing.SeenMessageCache
import com.meshlink.app.mesh.transport.MeshtasticTransport
import com.meshlink.app.mesh.transport.SosBeaconAdvertiser
import com.meshlink.app.mesh.transport.SosNonceGenerator
import com.meshlink.app.mesh.util.toBytes
import com.meshlink.app.mesh.util.toJsonBytes
import com.meshlink.app.mesh.util.toMeshPacket
import io.mockk.every
import io.mockk.mockk
import java.util.Collections
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Task 1.5a durability tests for mesh radio flaps, offline queue retention across process death,
 * and handshake-triggered store-and-forward SOS delivery + ACK propagation.
 */
@RunWith(RobolectricTestRunner::class)
class SosRadioFlapDurabilityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var dbA: AppDatabase
    private lateinit var dbB: AppDatabase
    private lateinit var fakeClientA: FakeNearbyClient
    private lateinit var fakeClientB: FakeNearbyClient
    private lateinit var fakeBus: FakeNearbyBus
    private lateinit var repoA: NearbyRepositoryImpl
    private lateinit var repoB: NearbyRepositoryImpl
    private lateinit var sosRepoA: SosRepositoryImpl
    private lateinit var sosRepoB: SosRepositoryImpl
    private lateinit var pendingRepoA: PendingMessageRepositoryImpl
    private lateinit var pendingRepoB: PendingMessageRepositoryImpl
    private lateinit var keyProviderA: TestKeyProvider
    private lateinit var keyProviderB: TestKeyProvider

    private fun createNode(
        client: FakeNearbyClient,
        displayName: String,
        db: AppDatabase,
        keyProvider: TestKeyProvider = TestKeyProvider()
    ): Triple<NearbyRepositoryImpl, SosRepositoryImpl, PendingMessageRepositoryImpl> {
        val deviceRepo = DeviceRepositoryImpl(db.deviceDao())
        val messageRepo = MessageRepositoryImpl(db.messageDao())
        val pendingRepo = PendingMessageRepositoryImpl(db.pendingMessageDao())
        val sosRepo = SosRepositoryImpl(db.sosPacketDao(), keyProvider)
        val encryptionService = EncryptionService()
        val eciesService = EciesService(keyProvider, encryptionService)
        val sessionKeyStore = SessionKeyStore()
        val handshakeManager = HandshakeManager(keyProvider, sessionKeyStore, deviceRepo)
        val routingTable = RoutingTable(keyProvider.deviceId)
        val userProfile = mockk<UserProfileManager>(relaxed = true)
        every { userProfile.getDisplayName() } returns displayName

        val meshRouter = MeshRouter(
            context = context,
            myDeviceId = keyProvider.deviceId,
            routingTable = routingTable,
            seenMessageCache = SeenMessageCache(),
            encryptionService = encryptionService,
            eciesService = eciesService,
            sessionKeyStore = sessionKeyStore,
            messageRepository = messageRepo,
            deviceRepository = deviceRepo,
            pendingMessageRepository = pendingRepo,
            userProfileManager = userProfile,
            sosRepository = sosRepo
        )

        val repo = NearbyRepositoryImpl(
            nearbyClient = client,
            localDeviceId = keyProvider.deviceId,
            messageRepository = messageRepo,
            deviceRepository = deviceRepo,
            handshakeManager = handshakeManager,
            encryptionService = encryptionService,
            sessionKeyStore = sessionKeyStore,
            meshRouter = meshRouter,
            routingTable = routingTable,
            adaptiveScanController = AdaptiveScanController(),
            batteryMonitor = mockk<BatteryMonitor>(relaxed = true).apply {
                every { getBatteryLevel() } returns 85
            },
            userProfileManager = userProfile,
            meshtasticTransport = mockk<MeshtasticTransport>(relaxed = true).apply {
                every { incomingPackets } returns MutableSharedFlow()
            },
            locationSyncManager = mockk(relaxed = true),
            sosBeaconAdvertiser = mockk<SosBeaconAdvertiser>(relaxed = true).apply {
                every { detectedBeacons } returns MutableSharedFlow()
            },
            sosNonceGenerator = SosNonceGenerator(),
            settingsRepository = null,
            sosRepository = sosRepo,
            autoConnectOnDiscovery = false,
            autoAcceptConnections = false
        )
        return Triple(repo, sosRepo, pendingRepo)
    }

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        dbA = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        dbB = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        fakeClientA = FakeNearbyClient("Phone-A")
        fakeClientB = FakeNearbyClient("Phone-B")
        fakeBus = FakeNearbyBus()
        fakeBus.registerPair(
            advertiser = fakeClientA,
            advEndpointOnDiscoverer = "ep-A",
            discoverer = fakeClientB,
            discEndpointOnAdvertiser = "ep-B"
        )
        keyProviderA = TestKeyProvider()
        keyProviderB = TestKeyProvider()
        val nodeA = createNode(fakeClientA, "Phone-A", dbA, keyProviderA)
        repoA = nodeA.first
        sosRepoA = nodeA.second
        pendingRepoA = nodeA.third

        val nodeB = createNode(fakeClientB, "Phone-B", dbB, keyProviderB)
        repoB = nodeB.first
        sosRepoB = nodeB.second
        pendingRepoB = nodeB.third
    }

    @After
    fun tearDown() {
        repoA.cleanup()
        repoB.cleanup()
        Thread.sleep(100)
        dbA.close()
        dbB.close()
    }

    private inline fun waitUntil(timeoutMs: Long = 6000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(25)
        }
    }

    private suspend fun connectAndAuthenticate() {
        repoA.startAdvertisingOnly()
        repoB.startDiscoveryOnly()
        waitUntil { repoB.connectionStates.value["ep-A"] == ConnectionState.DISCOVERED }
        repoB.requestConnection("ep-A")
        waitUntil {
            repoB.pendingConnections.value.any { it.endpointId == "ep-A" } &&
                repoA.pendingConnections.value.any { it.endpointId == "ep-B" }
        }
        repoB.acceptConnection("ep-A")
        repoA.acceptConnection("ep-B")
        waitUntil {
            repoA.connectionStates.value["ep-B"] == ConnectionState.AUTHENTICATED &&
                repoB.connectionStates.value["ep-A"] == ConnectionState.AUTHENTICATED
        }
        assertEquals(ConnectionState.AUTHENTICATED, repoA.connectionStates.value["ep-B"])
        assertEquals(ConnectionState.AUTHENTICATED, repoB.connectionStates.value["ep-A"])
    }

    @Test
    fun `offline queued SOS persists in pending_messages and flushes after peer connects and authenticates`() = runTest {
        val receivedOnA = Collections.synchronizedList(mutableListOf<MeshPacket>())
        val collectJob = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            repoA.incomingPackets.collect { receivedOnA.add(it) }
        }

        val sos = SosPacketData(
            uuid = "sos-flap-offline-001",
            senderId = "Phone-A",
            emergencyType = SosPacketData.EmergencyType.TRAPPED,
            severity = 5,
            latitude = 12.9716,
            longitude = 77.5946,
            message = "Queued while zero peers connected"
        )
        sosRepoA.enqueueSos(sos)
        repoA.sendSos(sos.toJson())

        waitUntil { pendingRepoA.getAllPending().isNotEmpty() }
        assertTrue(pendingRepoA.getAllPending().any { it.packetJson.contains("sos-flap-offline-001") })

        // Later a peer comes into range and completes ECDH handshake -> handshake flushes pending SOS
        connectAndAuthenticate()

        waitUntil {
            val acked = synchronized(receivedOnA) {
                receivedOnA.any { it.type == MeshPacket.PacketType.ACK && it.content == "sos-flap-offline-001" }
            }
            sosRepoB.getSosByUuid("sos-flap-offline-001") != null && acked
        }

        val deliveredOnB = sosRepoB.getSosByUuid("sos-flap-offline-001")
        assertNotNull(
            "Peer B must receive and persist flushed SOS after handshake; " +
                "repoB.errors=${repoB.diagnosticsSnapshot.value.recentErrors.map { it.code }} " +
                "sentPayloads=${fakeClientA.sentWirePayloads.size}",
            deliveredOnB
        )
        assertEquals(SosPacketData.SosStatus.RELAYED, deliveredOnB?.status)
        val ackArrived = synchronized(receivedOnA) {
            receivedOnA.any { it.type == MeshPacket.PacketType.ACK && it.content == "sos-flap-offline-001" }
        }
        assertTrue(ackArrived)

        // F6b: Background PacketType.ACK must persist hopAckAt and ACKNOWLEDGED on sos_packets
        // even without SosViewModel active.
        waitUntil { sosRepoA.getSosByUuid("sos-flap-offline-001")?.hopAckAt != null }
        val ackedOnA = sosRepoA.getSosByUuid("sos-flap-offline-001")
        assertNotNull("Background Hop-ACK must persist hopAckAt without UI ViewModel", ackedOnA?.hopAckAt)
        assertEquals(SosPacketData.SosStatus.ACKNOWLEDGED, ackedOnA?.status)

        collectJob.cancel()
    }

    @Test
    fun `radio flap disconnect clears session, reconnects, re-handshakes, and delivers newly queued SOS cleanly`() = runTest {
        connectAndAuthenticate()

        // Simulate abrupt Nearby transport disconnect (radio flap without manual disconnect)
        fakeBus.disconnect(fakeClientA, "ep-B")
        fakeBus.disconnect(fakeClientB, "ep-A")
        waitUntil {
            repoA.connectionStates.value["ep-B"] == ConnectionState.DISCONNECTED &&
                repoB.connectionStates.value["ep-A"] == ConnectionState.DISCONNECTED
        }

        // Send SOS while link is down -> must queue durably in pending_messages without crashing
        val sosAfterFlap = SosPacketData(
            uuid = "sos-after-flap-002",
            senderId = "Phone-A",
            emergencyType = SosPacketData.EmergencyType.MEDICAL,
            severity = 4,
            message = "Sent during radio flap"
        )
        repoA.sendSos(sosAfterFlap.toJson())
        waitUntil { pendingRepoA.getAllPending().any { it.packetJson.contains("sos-after-flap-002") } }

        // Peer rediscovers and auto-reconnects / re-handshakes cleanly
        fakeBus.notifyDiscovering(fakeClientB)
        waitUntil(10_000L) {
            repoA.connectionStates.value["ep-B"] == ConnectionState.AUTHENTICATED &&
                repoB.connectionStates.value["ep-A"] == ConnectionState.AUTHENTICATED &&
                sosRepoB.getSosByUuid("sos-after-flap-002") != null
        }

        val recovered = sosRepoB.getSosByUuid("sos-after-flap-002")
        assertNotNull("SOS queued mid-flap must deliver after radio reconnect + fresh ECDH handshake", recovered)
        assertEquals("Sent during radio flap", recovered?.message)
    }

    @Test
    fun `file-backed Room pending_messages survives full DB close and re-instantiation of MeshRouter`() = runTest {
        val dbFile = tempFolder.newFile("mesh_flap_process_death.db")
        val keyA = TestKeyProvider()

        val dbFirst = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        val routerFirst = createNode(FakeNearbyClient("Node-A-1"), "Node-A", dbFirst, keyA)
        val sos = SosPacketData(
            uuid = "sos-proc-death-mesh-003",
            senderId = keyA.deviceId,
            emergencyType = SosPacketData.EmergencyType.FIRE,
            severity = 5,
            message = "Survives router process death"
        )
        routerFirst.first.sendSos(sos.toJson())
        waitUntil { routerFirst.third.getAllPending().any { it.packetJson.contains("sos-proc-death-mesh-003") } }
        routerFirst.first.cleanup()
        dbFirst.close()

        // Fresh DB + fresh PendingMessageRepository + fresh MeshRouter after OS process kill
        val dbReopened = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        try {
            val reopenedPendingRepo = PendingMessageRepositoryImpl(dbReopened.pendingMessageDao())
            val reopenedRouter = MeshRouter(
                context = context,
                myDeviceId = keyA.deviceId,
                routingTable = RoutingTable(keyA.deviceId),
                seenMessageCache = SeenMessageCache(),
                encryptionService = EncryptionService(),
                eciesService = EciesService(keyA, EncryptionService()),
                sessionKeyStore = SessionKeyStore(),
                messageRepository = MessageRepositoryImpl(dbReopened.messageDao()),
                deviceRepository = DeviceRepositoryImpl(dbReopened.deviceDao()),
                pendingMessageRepository = reopenedPendingRepo,
                userProfileManager = mockk<UserProfileManager>(relaxed = true),
                sosRepository = SosRepositoryImpl(dbReopened.sosPacketDao(), keyA)
            )

            val targets = reopenedRouter.flushPendingQueue(mapOf("ep-B" to "peer-b-device-id"))
            assertTrue(
                "Fresh MeshRouter after process death must flush persisted SOS packet",
                targets.any { it.endpointId == "ep-B" && it.packet.type == MeshPacket.PacketType.SOS && it.packet.hopCount == 0 }
            )
            assertTrue(
                "SOS must stay in pending_messages for epidemic carry to future peers",
                reopenedPendingRepo.getAllPending().any { it.packetJson.contains("sos-proc-death-mesh-003") }
            )
        } finally {
            dbReopened.close()
        }
    }

    @Test
    fun `unauthenticated peer and aborted handshaking buffer reject spoofed SOS without persistence`() = runTest {
        repoA.startAdvertisingOnly()
        repoB.startDiscoveryOnly()
        waitUntil { repoB.connectionStates.value["ep-A"] == ConnectionState.DISCOVERED }
        repoB.requestConnection("ep-A")
        waitUntil { repoB.pendingConnections.value.any { it.endpointId == "ep-A" } }
        repoB.acceptConnection("ep-A")

        // Peer B has only accepted locally (still CONNECTING, NOT HANDSHAKING or AUTHENTICATED).
        // Any packet injected now or from an unknown endpoint must trigger UNAUTHENTICATED_PEER immediately.
        val spoofConnecting = MeshPacket(
            senderId = "ROGUE-1",
            receiverId = "*",
            content = """{"uuid":"sos-rogue-connecting","message":"spoof"}""",
            timestamp = System.currentTimeMillis(),
            type = MeshPacket.PacketType.SOS,
            messageId = "sos-rogue-connecting"
        )
        fakeClientB.acceptedPayloadCallbacks["ep-A"]?.onPayloadReceived(
            "ep-A",
            Payload.fromBytes(spoofConnecting.toBytes())
        )
        waitUntil { repoB.diagnosticsSnapshot.value.recentErrors.any { it.code == MeshErrorCode.UNAUTHENTICATED_PEER } }
        assertNull(sosRepoB.getSosByUuid("sos-rogue-connecting"))

        // Now move ep-rogue to HANDSHAKING without ever completing handshake, overflow the bounded
        // 32-packet pre-session buffer, then disconnect cleanly -> buffer must be wiped and never replayed.
        val rogueInfo = mockk<ConnectionInfo>(relaxed = true).apply {
            every { endpointName } returns "Rogue-Peer"
            every { authenticationDigits } returns "0000"
            every { isIncomingConnection } returns true
        }
        fakeClientB.advertisingCallback?.onConnectionInitiated("ep-rogue", rogueInfo)
        repoB.acceptConnection("ep-rogue")
        fakeClientB.activeLifecycleCallback?.onConnectionResult("ep-rogue", ConnectionResolution(Status.RESULT_SUCCESS))
        waitUntil { repoB.connectionStates.value["ep-rogue"] == ConnectionState.HANDSHAKING }

        val cb = fakeClientB.acceptedPayloadCallbacks["ep-rogue"]
        assertNotNull("acceptConnection must register payload callback", cb)
        repeat(33) { idx ->
            val bogus = MeshPacket(
                senderId = "ROGUE-2",
                receiverId = "*",
                content = """{"uuid":"sos-rogue-buf-$idx","message":"spam"}""",
                timestamp = System.currentTimeMillis(),
                type = MeshPacket.PacketType.SOS,
                messageId = "sos-rogue-buf-$idx"
            )
            cb?.onPayloadReceived("ep-rogue", Payload.fromBytes(bogus.toBytes()))
        }
        waitUntil {
            repoB.diagnosticsSnapshot.value.recentErrors.any {
                it.code == MeshErrorCode.UNAUTHENTICATED_PEER && it.userMessage.contains("buffer full")
            }
        }
        assertTrue(
            "Overflowing pre-session buffer during HANDSHAKING must fail with UNAUTHENTICATED_PEER",
            repoB.diagnosticsSnapshot.value.recentErrors.any {
                it.code == MeshErrorCode.UNAUTHENTICATED_PEER && it.userMessage.contains("buffer full")
            }
        )
        fakeClientB.activeLifecycleCallback?.onDisconnected("ep-rogue")
        waitUntil { repoB.connectionStates.value["ep-rogue"] == ConnectionState.DISCONNECTED }

        assertNull(sosRepoB.getSosByUuid("sos-rogue-buf-0"))
        assertNull(sosRepoB.getSosByUuid("sos-rogue-buf-32"))
    }

    @Test
    fun `flushPendingQueue retains pending_messages entry on transport send failure and dequeues only after onSuccess`() = runTest {
        val nowMs = System.currentTimeMillis()
        val targetedPacket = MeshPacket(
            senderId = keyProviderA.deviceId,
            receiverId = keyProviderB.deviceId,
            originId = keyProviderA.deviceId,
            finalDestId = keyProviderB.deviceId,
            content = "{\"uuid\":\"sos-f6a-targeted-1\",\"senderId\":\"${keyProviderA.deviceId}\"," +
                "\"emergencyType\":\"MEDICAL\",\"severity\":5,\"message\":\"Targeted retry test\"}",
            timestamp = nowMs,
            type = MeshPacket.PacketType.SOS,
            messageId = "sos-f6a-targeted-1",
            priority = 10
        )
        pendingRepoA.enqueue(
            com.meshlink.app.domain.model.PendingMessage(
                id = "pend-f6a-targeted-1",
                packetJson = targetedPacket.toJsonBytes().decodeToString(),
                targetDeviceId = keyProviderB.deviceId,
                enqueuedAt = nowMs,
                expiresAt = nowMs + 60_000L,
                priority = 10
            )
        )

        // Inject transport send failure specifically for SOS packets after handshake succeeds
        fakeClientA.failSendPredicate = { _, bytes ->
            val pkt = bytes.toMeshPacket()
            if (pkt?.type == MeshPacket.PacketType.SOS) {
                IllegalStateException("Simulated Nearby sendPayload failure")
            } else {
                null
            }
        }

        repoA.startAdvertisingOnly()
        repoB.startDiscoveryOnly()
        waitUntil { repoB.connectionStates.value["ep-A"] == ConnectionState.DISCOVERED }
        repoB.requestConnection("ep-A")
        waitUntil {
            repoB.pendingConnections.value.any { it.endpointId == "ep-A" } &&
                repoA.pendingConnections.value.any { it.endpointId == "ep-B" }
        }
        repoB.acceptConnection("ep-A")
        repoA.acceptConnection("ep-B")

        waitUntil {
            repoA.diagnosticsSnapshot.value.recentErrors.any {
                it.detail.contains("sendPayload_SOS")
            }
        }
        assertTrue(
            "Expected simulated sendPayload_SOS failure to be recorded",
            repoA.diagnosticsSnapshot.value.recentErrors.any { it.detail.contains("sendPayload_SOS") }
        )
        // Row MUST still exist in pending_messages after dispatchToNearby failure
        assertTrue(
            "Targeted pending message must survive sendPayload failure",
            pendingRepoA.getAllPending().any { it.id == "pend-f6a-targeted-1" }
        )
        assertNull(sosRepoB.getSosByUuid("sos-f6a-targeted-1"))

        // Clear failure injection and rediscover. Phone-A cleared Phone-B from autoReconnectPeerNames on
        // manual disconnect(), while Phone-B received an unsolicited disconnect and may auto-accept
        // Phone-A during notifyDiscovering; accept any side still waiting in pendingConnections.
        fakeClientA.failSendPredicate = null
        waitUntil {
            repoA.connectionStates.value["ep-B"] == ConnectionState.DISCONNECTED &&
                repoB.connectionStates.value["ep-A"] == ConnectionState.DISCONNECTED
        }
        fakeBus.notifyDiscovering(fakeClientB)
        waitUntil {
            repoA.pendingConnections.value.any { it.endpointId == "ep-B" } ||
                repoA.connectionStates.value["ep-B"] == ConnectionState.AUTHENTICATED
        }
        if (repoB.pendingConnections.value.any { it.endpointId == "ep-A" }) {
            repoB.acceptConnection("ep-A")
        }
        if (repoA.pendingConnections.value.any { it.endpointId == "ep-B" }) {
            repoA.acceptConnection("ep-B")
        }

        waitUntil(10_000L) {
            repoA.connectionStates.value["ep-B"] == ConnectionState.AUTHENTICATED &&
                repoB.connectionStates.value["ep-A"] == ConnectionState.AUTHENTICATED &&
                sosRepoB.getSosByUuid("sos-f6a-targeted-1") != null &&
                pendingRepoA.getAllPending().none { it.id == "pend-f6a-targeted-1" }
        }
        assertNotNull(
            "Targeted SOS must deliver after reconnect+handshake; " +
                "stateA=${repoA.connectionStates.value["ep-B"]} stateB=${repoB.connectionStates.value["ep-A"]} " +
                "pendingA=${pendingRepoA.getAllPending().map { it.id }} " +
                "errA=${repoA.diagnosticsSnapshot.value.recentErrors.map { it.detail }} " +
                "errB=${repoB.diagnosticsSnapshot.value.recentErrors.map { it.detail }}",
            sosRepoB.getSosByUuid("sos-f6a-targeted-1")
        )
        assertTrue(
            "Targeted pending message must be removed after sendPayload onSuccess",
            pendingRepoA.getAllPending().none { it.id == "pend-f6a-targeted-1" }
        )
    }

    @Test
    fun `relayed SOS received with zero downstream peers persists in mule pending_messages and flushes when third peer connects`() =
        runTest {
            connectAndAuthenticate()

            val sos = SosPacketData(
                uuid = "sos-f3-mule-001",
                senderId = keyProviderA.deviceId,
                emergencyType = SosPacketData.EmergencyType.TRAPPED,
                severity = 5,
                latitude = 12.9716,
                longitude = 77.5946,
                message = "Carry from A via B to C"
            )
            sosRepoA.enqueueSos(sos)
            repoA.sendSos(sos.toJson())

            // Wait until B receives the SOS and persists its relayed copy in B's pending_messages (0 downstream peers)
            waitUntil {
                sosRepoB.getSosByUuid("sos-f3-mule-001") != null &&
                    pendingRepoB.getAllPending().any { it.packetJson.contains("sos-f3-mule-001") }
            }
            assertNotNull(sosRepoB.getSosByUuid("sos-f3-mule-001"))
            assertTrue(
                "Relay node B with 0 downstream peers must persist carried SOS in pending_messages",
                pendingRepoB.getAllPending().any { it.packetJson.contains("sos-f3-mule-001") }
            )

            // Disconnect A <-> B so A is no longer reachable directly
            fakeBus.disconnect(fakeClientA, "ep-B")
            fakeBus.disconnect(fakeClientB, "ep-A")
            waitUntil {
                repoA.connectionStates.value["ep-B"] == ConnectionState.DISCONNECTED &&
                    repoB.connectionStates.value["ep-A"] == ConnectionState.DISCONNECTED
            }

            // Spin up downstream Peer C, link B <-> C, authenticate -> B flushes carried SOS to C
            val dbC = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
            val fakeClientC = FakeNearbyClient("Phone-C")
            val keyProviderC = TestKeyProvider()
            val nodeC = createNode(fakeClientC, "Phone-C", dbC, keyProviderC)
            val repoC = nodeC.first
            val sosRepoC = nodeC.second
            try {
                fakeBus.registerPair(
                    advertiser = fakeClientB,
                    advEndpointOnDiscoverer = "ep-B2",
                    discoverer = fakeClientC,
                    discEndpointOnAdvertiser = "ep-C"
                )
                repoB.startAdvertisingOnly()
                fakeBus.notifyDiscovered(fakeClientB)
                repoC.startDiscoveryOnly()
                waitUntil { repoC.connectionStates.value["ep-B2"] == ConnectionState.DISCOVERED }
                repoC.requestConnection("ep-B2")
                waitUntil {
                    repoC.pendingConnections.value.any { it.endpointId == "ep-B2" } &&
                        repoB.pendingConnections.value.any { it.endpointId == "ep-C" }
                }
                repoC.acceptConnection("ep-B2")
                repoB.acceptConnection("ep-C")

                waitUntil(10_000L) {
                    repoB.connectionStates.value["ep-C"] == ConnectionState.AUTHENTICATED &&
                        repoC.connectionStates.value["ep-B2"] == ConnectionState.AUTHENTICATED &&
                        sosRepoC.getSosByUuid("sos-f3-mule-001") != null
                }

                val deliveredToC = sosRepoC.getSosByUuid("sos-f3-mule-001")
                assertNotNull("Downstream peer C must receive carried SOS once connected to relay B", deliveredToC)
                assertEquals("Carry from A via B to C", deliveredToC?.message)
            } finally {
                repoC.cleanup()
                Thread.sleep(50)
                dbC.close()
            }
        }
}
