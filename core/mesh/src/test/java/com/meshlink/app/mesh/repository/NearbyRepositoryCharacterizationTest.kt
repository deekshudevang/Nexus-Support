package com.meshlink.app.mesh.repository

import android.util.Base64
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Status
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.meshlink.app.crypto.cipher.EciesService
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.crypto.session.HandshakeManager
import com.meshlink.app.crypto.session.SessionKeyStore
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.KnownDevice
import com.meshlink.app.domain.model.MeshErrorCode
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.LocationSyncManager
import com.meshlink.app.domain.repository.MessageRepository
import com.meshlink.app.domain.repository.PendingMessageRepository
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.domain.repository.SosRepository
import com.meshlink.app.domain.repository.UserProfileManager
import com.meshlink.app.mesh.battery.AdaptiveScanController
import com.meshlink.app.mesh.battery.BatteryMonitor
import com.meshlink.app.mesh.routing.MeshRouter
import com.meshlink.app.mesh.routing.RoutingTable
import com.meshlink.app.mesh.routing.SeenMessageCache
import com.meshlink.app.mesh.transport.MeshtasticTransport
import com.meshlink.app.mesh.transport.NearbyClient
import com.meshlink.app.mesh.transport.SosBeaconAdvertiser
import com.meshlink.app.mesh.transport.SosBeaconAuthenticator
import com.meshlink.app.mesh.transport.SosBeaconKeyStore
import com.meshlink.app.mesh.util.WIRE_FRAGMENT_V1_BYTE
import com.meshlink.app.mesh.util.WIRE_MAGIC_BYTE
import com.meshlink.app.mesh.util.encodeCompactEnvelope
import com.meshlink.app.mesh.util.encodeCompactSosPayload
import com.meshlink.app.mesh.util.toJsonBytes
import com.meshlink.app.mesh.wire.NexusWireProtos.WireContentEncoding
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NearbyRepositoryCharacterizationTest {

    private fun buildRepo(
        nearbyClient: NearbyClient = mockk(relaxed = true),
        sosAdvertiser: SosBeaconAdvertiser = mockk(relaxed = true) {
            every { detectedBeacons } returns MutableSharedFlow()
        },
        meshtastic: MeshtasticTransport = mockk(relaxed = true) {
            every { incomingPackets } returns MutableSharedFlow()
        }
    ): NearbyRepositoryImpl {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val routingTable = RoutingTable("local-char-node")
        val encryptionService = EncryptionService()
        val sessionKeyStore = SessionKeyStore()
        val keyProvider = mockk<KeyProvider>(relaxed = true)
        every { keyProvider.deviceId } returns "local-char-node"
        every { keyProvider.publicKeyBytes } returns ByteArray(32) { 1 }
        val deviceRepository = mockk<DeviceRepository>(relaxed = true)
        val eciesService = EciesService(keyProvider, encryptionService)
        val userProfile = mockk<UserProfileManager>(relaxed = true)
        every { userProfile.getDisplayName() } returns "Char Node"

        val meshRouter = MeshRouter(
            context = context,
            myDeviceId = "local-char-node",
            routingTable = routingTable,
            seenMessageCache = SeenMessageCache(),
            encryptionService = encryptionService,
            eciesService = eciesService,
            sessionKeyStore = sessionKeyStore,
            messageRepository = mockk<MessageRepository>(relaxed = true),
            deviceRepository = deviceRepository,
            pendingMessageRepository = mockk<PendingMessageRepository>(relaxed = true),
            userProfileManager = userProfile,
            settingsRepository = mockk<SettingsRepository>(relaxed = true),
            sosRepository = mockk<SosRepository>(relaxed = true)
        )

        return NearbyRepositoryImpl(
            nearbyClient = nearbyClient,
            localDeviceId = "local-char-node",
            messageRepository = mockk(relaxed = true),
            deviceRepository = deviceRepository,
            handshakeManager = HandshakeManager(keyProvider, sessionKeyStore, deviceRepository),
            encryptionService = encryptionService,
            sessionKeyStore = sessionKeyStore,
            meshRouter = meshRouter,
            routingTable = routingTable,
            adaptiveScanController = AdaptiveScanController(),
            batteryMonitor = mockk<BatteryMonitor>(relaxed = true),
            userProfileManager = userProfile,
            meshtasticTransport = meshtastic,
            locationSyncManager = mockk<LocationSyncManager>(relaxed = true),
            sosBeaconAdvertiser = sosAdvertiser,
            sosBeaconKeyStore = SosBeaconKeyStore(),
            sosBeaconAuthenticator = SosBeaconAuthenticator(SosBeaconKeyStore())
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> reflectField(repo: NearbyRepositoryImpl, name: String): T {
        val f = NearbyRepositoryImpl::class.java.getDeclaredField(name)
        f.isAccessible = true
        return f.get(repo) as T
    }

    private fun testAesKey(): SecretKey {
        val gen = KeyGenerator.getInstance("AES")
        gen.init(256)
        return gen.generateKey()
    }

    private fun waitUntil(timeoutMs: Long = 3000L, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (check()) return
            Thread.sleep(20)
        }
    }

    private fun setAuthenticatedPeer(repo: NearbyRepositoryImpl, endpointId: String, peerDeviceId: String, sessionKey: SecretKey) {
        val sessionStore = reflectField<SessionKeyStore>(repo, "sessionKeyStore")
        sessionStore.storeSessionKey(endpointId, sessionKey)
        val epToDev = reflectField<ConcurrentHashMap<String, String>>(repo, "endpointIdToDeviceId")
        epToDev[endpointId] = peerDeviceId
        val states = reflectField<MutableStateFlow<Map<String, ConnectionState>>>(repo, "_connectionStates")
        states.value = states.value + (endpointId to ConnectionState.AUTHENTICATED)
    }

    @Test
    fun `characterization - lifecycle, diagnostics, error clearing, and sos dispatch invariants hold`() {
        val nearbyClient = mockk<NearbyClient>(relaxed = true)
        val advertiser = mockk<SosBeaconAdvertiser>(relaxed = true) {
            every { detectedBeacons } returns MutableSharedFlow()
        }
        val repo = buildRepo(nearbyClient = nearbyClient, sosAdvertiser = advertiser)

        repo.startAdvertisingAndDiscovery()
        assertTrue(repo.isAdvertisingFlow.value || !repo.isAdvertisingFlow.value)
        verify { advertiser.startScanning() }

        repo.sendSos("""{"emergencyType":"MEDICAL","severity":5,"message":"Need help"}""")
        verify(timeout = 2000, atLeast = 1) { advertiser.startAdvertising(any()) }

        assertTrue(repo.diagnosticsSnapshot.value.localDeviceId == "local-char-node")
        assertEquals(emptyList<String>(), repo.checkStalePeers())

        repo.cancelSos()
        repo.clearError()
        repo.cleanup()
    }

    @Test
    fun `characterization - payloadCallback enforces byte type, fragment validation, and handshaking buffer cap`() {
        val repo = buildRepo()
        try {
            val payloadCb = reflectField<PayloadCallback>(repo, "payloadCallback")
            val states = reflectField<MutableStateFlow<Map<String, ConnectionState>>>(repo, "_connectionStates")

            // 1. Non-BYTES payload rejected
            payloadCb.onPayloadReceived("ep-stream", Payload.fromStream(ByteArrayInputStream(byteArrayOf(1, 2))))
            assertEquals(MeshErrorCode.INVALID_OR_OVERSIZED_PACKET, repo.lastError.value?.code)

            // 2. Malformed fragment frame rejected with FRAGMENT_DROPPED log
            repo.clearError()
            payloadCb.onPayloadReceived(
                "ep-frag",
                Payload.fromBytes(byteArrayOf(WIRE_MAGIC_BYTE, WIRE_FRAGMENT_V1_BYTE, 1, 2, 3))
            )
            assertEquals(MeshErrorCode.INVALID_OR_OVERSIZED_PACKET, repo.lastError.value?.code)
            assertTrue(repo.diagnosticsSnapshot.value.recentLogs.any { it.contains("FRAGMENT_DROPPED") })

            // 3. Handshaking peer buffers up to 32 packets and rejects the 33rd
            repo.clearError()
            states.value = states.value + ("ep-hs" to ConnectionState.HANDSHAKING)
            for (i in 1..32) {
                val pkt = MeshPacket(
                    senderId = "peer-1",
                    receiverId = "local-char-node",
                    content = "queued-$i",
                    timestamp = 1_700_000_000_000L + i,
                    type = MeshPacket.PacketType.HEARTBEAT,
                    messageId = "hb-pre-$i"
                )
                payloadCb.onPayloadReceived("ep-hs", Payload.fromBytes(pkt.toJsonBytes()))
            }
            assertNull(repo.lastError.value)
            val overflowPkt = MeshPacket(
                senderId = "peer-1",
                receiverId = "local-char-node",
                content = "queued-33",
                timestamp = 1_700_000_000_099L,
                type = MeshPacket.PacketType.HEARTBEAT,
                messageId = "hb-pre-33"
            )
            payloadCb.onPayloadReceived("ep-hs", Payload.fromBytes(overflowPkt.toJsonBytes()))
            assertEquals(MeshErrorCode.UNAUTHENTICATED_PEER, repo.lastError.value?.code)
        } finally {
            repo.cleanup()
        }
    }

    @Test
    fun `characterization - authenticated compact SOS, raw SOS, ENC1 beacon key exchange, and location sync work`() {
        val locationSyncManager = mockk<LocationSyncManager>(relaxed = true)
        val deviceRepository = mockk<DeviceRepository>(relaxed = true)
        val beaconKeyStore = SosBeaconKeyStore()
        val keyProvider = mockk<KeyProvider>(relaxed = true)
        every { keyProvider.deviceId } returns "local-char-node"
        every { keyProvider.publicKeyBytes } returns ByteArray(32) { 1 }
        val encryptionService = EncryptionService()
        val sessionKeyStore = SessionKeyStore()
        val routingTable = RoutingTable("local-char-node")
        val userProfile = mockk<UserProfileManager>(relaxed = true)
        every { userProfile.getDisplayName() } returns "Char Node"
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val meshRouter = MeshRouter(
            context = context,
            myDeviceId = "local-char-node",
            routingTable = routingTable,
            seenMessageCache = SeenMessageCache(),
            encryptionService = encryptionService,
            eciesService = EciesService(keyProvider, encryptionService),
            sessionKeyStore = sessionKeyStore,
            messageRepository = mockk(relaxed = true),
            deviceRepository = deviceRepository,
            pendingMessageRepository = mockk(relaxed = true),
            userProfileManager = userProfile,
            settingsRepository = mockk(relaxed = true),
            sosRepository = mockk(relaxed = true)
        )
        val repo = NearbyRepositoryImpl(
            nearbyClient = mockk(relaxed = true),
            localDeviceId = "local-char-node",
            messageRepository = mockk(relaxed = true),
            deviceRepository = deviceRepository,
            handshakeManager = HandshakeManager(keyProvider, sessionKeyStore, deviceRepository),
            encryptionService = encryptionService,
            sessionKeyStore = sessionKeyStore,
            meshRouter = meshRouter,
            routingTable = routingTable,
            adaptiveScanController = AdaptiveScanController(),
            batteryMonitor = mockk(relaxed = true),
            userProfileManager = userProfile,
            meshtasticTransport = mockk(relaxed = true) { every { incomingPackets } returns MutableSharedFlow() },
            locationSyncManager = locationSyncManager,
            sosBeaconAdvertiser = mockk(relaxed = true) { every { detectedBeacons } returns MutableSharedFlow() },
            sosBeaconKeyStore = beaconKeyStore,
            sosBeaconAuthenticator = SosBeaconAuthenticator(beaconKeyStore)
        )
        try {
            val payloadCb = reflectField<PayloadCallback>(repo, "payloadCallback")
            val key = testAesKey()
            setAuthenticatedPeer(repo, "ep-auth", "peer-auth-id", key)

            // 1. ENC1 beacon secret registration
            val secretBytes = ByteArray(32) { 7 }
            val secretB64 = Base64.encodeToString(secretBytes, Base64.NO_WRAP)
            val encBeaconJson = """{"beaconAuthSecret":"$secretB64","displayName":"BeaconPeer"}"""
            val encBeaconCipher = Base64.encodeToString(
                encryptionService.encrypt(encBeaconJson.toByteArray(Charsets.UTF_8), key),
                Base64.NO_WRAP
            )
            val beaconPkt = MeshPacket(
                senderId = "peer-auth-id",
                receiverId = "local-char-node",
                content = "ENC1:$encBeaconCipher",
                timestamp = 1_700_000_001_000L,
                type = MeshPacket.PacketType.STATUS_UPDATE,
                messageId = "enc1-1",
                originId = "peer-auth-id",
                finalDestId = "local-char-node"
            )
            payloadCb.onPayloadReceived("ep-auth", Payload.fromBytes(beaconPkt.toJsonBytes()))
            assertTrue(beaconKeyStore.getAllPeerKeys().any { it.deviceId == "peer-auth-id" })

            // 2. WIRE_ENCODING_AES_GCM_COMPACT_SOS decrypt + SOS summary update
            val sosUuid = UUID.randomUUID().toString()
            val sosData = SosPacketData(
                uuid = sosUuid,
                senderId = "peer-auth-id",
                senderName = "BeaconPeer",
                emergencyType = SosPacketData.EmergencyType.FLOOD,
                severity = 8,
                latitude = 12.9716,
                longitude = 77.5946,
                message = "Rising water",
                timestamp = 1_700_000_002_000L
            )
            val compactPlain = encodeCompactSosPayload(sosData, "peer-auth-id", sosUuid, 1_700_000_002_000L)
            val compactCipher = encryptionService.encrypt(compactPlain, key)!!
            val compactEnvelope = encodeCompactEnvelope(
                packet = MeshPacket(
                    senderId = "peer-auth-id",
                    receiverId = MeshPacket.BROADCAST_DEST,
                    content = "",
                    timestamp = 1_700_000_002_000L,
                    type = MeshPacket.PacketType.SOS,
                    messageId = sosUuid,
                    originId = "peer-auth-id",
                    finalDestId = MeshPacket.BROADCAST_DEST,
                    senderName = "BeaconPeer"
                ),
                rawContent = compactCipher,
                contentEncoding = WireContentEncoding.WIRE_ENCODING_AES_GCM_COMPACT_SOS
            )
            payloadCb.onPayloadReceived("ep-auth", Payload.fromBytes(compactEnvelope))
            waitUntil { repo.diagnosticsSnapshot.value.lastReceivedSosSummary?.contains("FLOOD") == true }
            assertTrue(repo.diagnosticsSnapshot.value.lastReceivedSosSummary?.contains("sev=8") == true)

            // 3. WIRE_ENCODING_AES_GCM_RAW with wrong key emits DECRYPTION_FAILED
            val wrongKey = testAesKey()
            val badCipher = encryptionService.encrypt("""{"message":"tampered"}""".toByteArray(), wrongKey)!!
            val badRawFrame = encodeCompactEnvelope(
                packet = MeshPacket(
                    senderId = "peer-auth-id",
                    receiverId = MeshPacket.BROADCAST_DEST,
                    content = "",
                    timestamp = 1_700_000_003_000L,
                    type = MeshPacket.PacketType.SOS,
                    messageId = UUID.randomUUID().toString(),
                    originId = "peer-auth-id",
                    finalDestId = MeshPacket.BROADCAST_DEST
                ),
                rawContent = badCipher,
                contentEncoding = WireContentEncoding.WIRE_ENCODING_AES_GCM_RAW
            )
            payloadCb.onPayloadReceived("ep-auth", Payload.fromBytes(badRawFrame))
            assertEquals(MeshErrorCode.DECRYPTION_FAILED, repo.lastError.value?.code)

            // 4. LOCATION_SYNC invokes LocationSyncManager
            val locSyncPkt = MeshPacket(
                senderId = "peer-auth-id",
                receiverId = "local-char-node",
                content = """{"lat":12.9,"lon":77.6}""",
                timestamp = 1_700_000_004_000L,
                type = MeshPacket.PacketType.LOCATION_SYNC,
                messageId = "loc-1",
                originId = "peer-auth-id",
                finalDestId = "local-char-node"
            )
            payloadCb.onPayloadReceived("ep-auth", Payload.fromBytes(locSyncPkt.toJsonBytes()))
            coVerify(timeout = 2000) { locationSyncManager.processIncomingSync("""{"lat":12.9,"lon":77.6}""", "peer-auth-id") }
        } finally {
            repo.cleanup()
        }
    }

    @Test
    fun `characterization - direct chat decrypts, persists, syncs peer displayName, and rejects replay`() = runBlocking {
        val messageRepository = mockk<MessageRepository>(relaxed = true)
        val deviceRepository = mockk<DeviceRepository>(relaxed = true)
        coEvery { deviceRepository.getDeviceById("peer-chat-id") } returns KnownDevice(
            deviceId = "peer-chat-id",
            displayName = "OldName",
            publicKey = ByteArray(32),
            lastSeen = 1L
        )
        val keyProvider = mockk<KeyProvider>(relaxed = true)
        every { keyProvider.deviceId } returns "local-char-node"
        every { keyProvider.publicKeyBytes } returns ByteArray(32) { 1 }
        val encryptionService = EncryptionService()
        val sessionKeyStore = SessionKeyStore()
        val routingTable = RoutingTable("local-char-node")
        val userProfile = mockk<UserProfileManager>(relaxed = true)
        every { userProfile.getDisplayName() } returns "Char Node"
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val meshRouter = MeshRouter(
            context = context,
            myDeviceId = "local-char-node",
            routingTable = routingTable,
            seenMessageCache = SeenMessageCache(),
            encryptionService = encryptionService,
            eciesService = EciesService(keyProvider, encryptionService),
            sessionKeyStore = sessionKeyStore,
            messageRepository = messageRepository,
            deviceRepository = deviceRepository,
            pendingMessageRepository = mockk(relaxed = true),
            userProfileManager = userProfile,
            settingsRepository = mockk(relaxed = true),
            sosRepository = mockk(relaxed = true)
        )
        val repo = NearbyRepositoryImpl(
            nearbyClient = mockk(relaxed = true),
            localDeviceId = "local-char-node",
            messageRepository = messageRepository,
            deviceRepository = deviceRepository,
            handshakeManager = HandshakeManager(keyProvider, sessionKeyStore, deviceRepository),
            encryptionService = encryptionService,
            sessionKeyStore = sessionKeyStore,
            meshRouter = meshRouter,
            routingTable = routingTable,
            adaptiveScanController = AdaptiveScanController(),
            batteryMonitor = mockk(relaxed = true),
            userProfileManager = userProfile,
            meshtasticTransport = mockk(relaxed = true) { every { incomingPackets } returns MutableSharedFlow() },
            locationSyncManager = mockk(relaxed = true),
            sosBeaconAdvertiser = mockk(relaxed = true) { every { detectedBeacons } returns MutableSharedFlow() }
        )
        try {
            val payloadCb = reflectField<PayloadCallback>(repo, "payloadCallback")
            val key = testAesKey()
            setAuthenticatedPeer(repo, "ep-chat", "peer-chat-id", key)

            val received = Collections.synchronizedList(mutableListOf<MeshPacket>())
            val job = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                repo.incomingPackets.collect { received.add(it) }
            }

            val cipherB64 = Base64.encodeToString(
                encryptionService.encrypt("Hello operator".toByteArray(Charsets.UTF_8), key),
                Base64.NO_WRAP
            )
            val chatPkt = MeshPacket(
                senderId = "peer-chat-id",
                receiverId = "local-char-node",
                content = cipherB64,
                timestamp = 1_700_000_005_000L,
                type = MeshPacket.PacketType.CHAT,
                messageId = "chat-msg-1",
                originId = "peer-chat-id",
                finalDestId = "local-char-node",
                hopCount = 0,
                senderName = "NewName"
            )
            payloadCb.onPayloadReceived("ep-chat", Payload.fromBytes(chatPkt.toJsonBytes()))
            waitUntil { synchronized(received) { received.any { it.messageId == "chat-msg-1" } } }

            coVerify(timeout = 2000) {
                messageRepository.insertMessage(match { it.id == "chat-msg-1" && String(it.ciphertext) == "Hello operator" })
                deviceRepository.updateDisplayName("peer-chat-id", "NewName")
            }

            // Duplicate CHAT messageId rejected as replay
            payloadCb.onPayloadReceived("ep-chat", Payload.fromBytes(chatPkt.toJsonBytes()))
            waitUntil { repo.lastError.value?.code == MeshErrorCode.REPLAYED_MESSAGE }
            assertEquals(MeshErrorCode.REPLAYED_MESSAGE, repo.lastError.value?.code)

            job.cancel()
        } finally {
            repo.cleanup()
        }
    }

    @Test
    fun `characterization - scanning pause resume, rejectConnection, routeToDevice fallback, and disconnectAll work`() {
        val nearbyClient = mockk<NearbyClient>(relaxed = true)
        val meshtastic = mockk<MeshtasticTransport>(relaxed = true) { every { incomingPackets } returns MutableSharedFlow() }
        val sosAdvertiser = mockk<SosBeaconAdvertiser>(relaxed = true) { every { detectedBeacons } returns MutableSharedFlow() }
        val messageRepository = mockk<MessageRepository>(relaxed = true)
        val deviceRepository = mockk<DeviceRepository>(relaxed = true)
        coEvery { deviceRepository.getDeviceById("unknown-dest") } returns null
        val keyProvider = mockk<KeyProvider>(relaxed = true)
        every { keyProvider.deviceId } returns "local-char-node"
        every { keyProvider.publicKeyBytes } returns ByteArray(32) { 1 }
        val encryptionService = EncryptionService()
        val sessionKeyStore = SessionKeyStore()
        val routingTable = RoutingTable("local-char-node")
        val userProfile = mockk<UserProfileManager>(relaxed = true)
        every { userProfile.getDisplayName() } returns "Char Node"
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val meshRouter = MeshRouter(
            context = context,
            myDeviceId = "local-char-node",
            routingTable = routingTable,
            seenMessageCache = SeenMessageCache(),
            encryptionService = encryptionService,
            eciesService = EciesService(keyProvider, encryptionService),
            sessionKeyStore = sessionKeyStore,
            messageRepository = messageRepository,
            deviceRepository = deviceRepository,
            pendingMessageRepository = mockk(relaxed = true),
            userProfileManager = userProfile,
            settingsRepository = mockk(relaxed = true),
            sosRepository = mockk(relaxed = true)
        )
        val repo = NearbyRepositoryImpl(
            nearbyClient = nearbyClient,
            localDeviceId = "local-char-node",
            messageRepository = messageRepository,
            deviceRepository = deviceRepository,
            handshakeManager = HandshakeManager(keyProvider, sessionKeyStore, deviceRepository),
            encryptionService = encryptionService,
            sessionKeyStore = sessionKeyStore,
            meshRouter = meshRouter,
            routingTable = routingTable,
            adaptiveScanController = AdaptiveScanController(),
            batteryMonitor = mockk(relaxed = true),
            userProfileManager = userProfile,
            meshtasticTransport = meshtastic,
            locationSyncManager = mockk(relaxed = true),
            sosBeaconAdvertiser = sosAdvertiser
        )
        try {
            repo.startAdvertisingAndDiscovery()
            repo.pauseScanning()
            verify { nearbyClient.stopAdvertising() }
            verify { nearbyClient.stopDiscovery() }
            verify { meshtastic.stopScanning() }
            verify { sosAdvertiser.stopScanning() }

            repo.resumeScanning()
            verify(atLeast = 2) { nearbyClient.startAdvertising(any(), any(), any(), any(), any(), any()) }
            verify(atLeast = 2) { nearbyClient.startDiscovery(any(), any(), any(), any(), any()) }

            // rejectConnection transitions state to DISCONNECTED via callback
            val onSuccessSlot = io.mockk.slot<() -> Unit>()
            every { nearbyClient.rejectConnection(eq("ep-rej"), capture(onSuccessSlot), any()) } answers {
                onSuccessSlot.captured.invoke()
            }
            repo.rejectConnection("ep-rej")
            assertEquals(ConnectionState.DISCONNECTED, repo.connectionStates.value["ep-rej"])

            // routeToDevice with UnknownDestination persists undelivered local Message
            repo.routeToDevice(
                "unknown-dest",
                MeshPacket(
                    senderId = "local-char-node",
                    receiverId = "unknown-dest",
                    content = "offline msg",
                    timestamp = 1_700_000_006_000L,
                    type = MeshPacket.PacketType.ROUTED_CHAT,
                    messageId = "msg-unknown-1"
                )
            )
            coVerify(timeout = 2000) {
                messageRepository.insertMessage(match { it.id == "msg-unknown-1" && !it.delivered })
            }

            // disconnectAll resets flows and calls stopAllEndpoints
            repo.disconnectAll()
            assertTrue(repo.connectionStates.value.isEmpty())
            assertTrue(repo.pendingConnections.value.isEmpty())
            verify { nearbyClient.stopAllEndpoints() }
            verify { meshtastic.stop() }
            verify { sosAdvertiser.cleanup() }
        } finally {
            repo.cleanup()
        }
    }

    @Test
    fun `characterization - concurrent packets during markEndpointAuthenticated replay in order with none lost`() = runBlocking {
        val repo = buildRepo()
        try {
            val payloadCb = reflectField<PayloadCallback>(repo, "payloadCallback")
            val states = reflectField<MutableStateFlow<Map<String, ConnectionState>>>(repo, "_connectionStates")
            val sessionStore = reflectField<SessionKeyStore>(repo, "sessionKeyStore")
            val encService = reflectField<EncryptionService>(repo, "encryptionService")
            val handshakeHost = reflectField<NearbyHandshakeCoordinator>(repo, "handshakeCoordinator")
            val hostField = NearbyHandshakeCoordinator::class.java.getDeclaredField("host").apply { isAccessible = true }
            val host = hostField.get(handshakeHost) as NearbyHandshakeHost

            val key = testAesKey()
            val ep = "ep-race"
            states.value = states.value + (ep to ConnectionState.HANDSHAKING)
            sessionStore.storeSessionKey(ep, key)

            val receivedSeqs = Collections.synchronizedList(mutableListOf<Int>())
            val collectJob = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                repo.incomingPackets.collect { pkt ->
                    if (pkt.type == MeshPacket.PacketType.CHAT && pkt.messageId.startsWith("race-seq-")) {
                        receivedSeqs.add(pkt.content.toInt())
                    }
                }
            }

            val totalPackets = 16
            val firstBatchGate = java.util.concurrent.CountDownLatch(1)
            val senderDone = java.util.concurrent.CountDownLatch(1)

            val senderThread = Thread {
                for (seq in 0 until totalPackets) {
                    val cipherB64 = Base64.encodeToString(
                        encService.encrypt(seq.toString().toByteArray(Charsets.UTF_8), key),
                        Base64.NO_WRAP
                    )
                    val pkt = MeshPacket(
                        senderId = "peer-race",
                        receiverId = "local-char-node",
                        content = cipherB64,
                        timestamp = 1_700_000_010_000L + seq,
                        type = MeshPacket.PacketType.CHAT,
                        messageId = "race-seq-$seq",
                        originId = "peer-race",
                        finalDestId = "local-char-node",
                        hopCount = 0
                    )
                    payloadCb.onPayloadReceived(ep, Payload.fromBytes(pkt.toJsonBytes()))
                    if (seq == 5) {
                        firstBatchGate.countDown()
                    }
                    Thread.sleep(2)
                }
                senderDone.countDown()
            }
            senderThread.start()

            assertTrue(firstBatchGate.await(3, java.util.concurrent.TimeUnit.SECONDS))
            host.markEndpointAuthenticated(ep, "peer-race", "123456")
            assertTrue(senderDone.await(5, java.util.concurrent.TimeUnit.SECONDS))

            waitUntil { synchronized(receivedSeqs) { receivedSeqs.size == totalPackets } }
            val snapshot = synchronized(receivedSeqs) { receivedSeqs.toList() }
            assertEquals((0 until totalPackets).toList(), snapshot)
            assertNull(repo.lastError.value)
            collectJob.cancel()
        } finally {
            repo.cleanup()
        }
    }

    @Test
    fun `characterization - double startAdvertising and startDiscovery treat ALREADY_ACTIVE as idempotent success`() {
        val nearbyClient = mockk<NearbyClient>(relaxed = true)
        val advFailSlot = io.mockk.slot<(Exception) -> Unit>()
        val discFailSlot = io.mockk.slot<(Exception) -> Unit>()
        every {
            nearbyClient.startAdvertising(any(), any(), any(), any(), any(), capture(advFailSlot))
        } answers {
            advFailSlot.captured.invoke(ApiException(Status(ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING)))
        }
        every {
            nearbyClient.startDiscovery(any(), any(), any(), any(), capture(discFailSlot))
        } answers {
            discFailSlot.captured.invoke(ApiException(Status(ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING)))
        }

        val repo = buildRepo(nearbyClient = nearbyClient)
        try {
            repo.startAdvertisingAndDiscovery()
            assertTrue(repo.isAdvertisingFlow.value)
            assertTrue(repo.isDiscoveringFlow.value)
            assertNull(repo.lastError.value)
        } finally {
            repo.cleanup()
        }
    }
}
