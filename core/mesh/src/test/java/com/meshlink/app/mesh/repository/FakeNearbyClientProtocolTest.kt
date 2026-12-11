package com.meshlink.app.mesh.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.common.api.Status
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.meshlink.app.crypto.cipher.EciesService
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.identity.KeyProvider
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
import com.meshlink.app.mesh.transport.NearbyClient
import com.meshlink.app.mesh.transport.SosBeaconAdvertiser
import com.meshlink.app.mesh.transport.SosNonceGenerator
import com.meshlink.app.mesh.util.MAX_PACKET_BYTES
import com.meshlink.app.mesh.util.WIRE_MAGIC_BYTE
import com.meshlink.app.mesh.util.WIRE_VERSION_PROTO_V1_BYTE
import com.meshlink.app.mesh.util.WireFragmenter
import com.meshlink.app.mesh.util.decodeWirePacket
import com.meshlink.app.mesh.util.toBytes
import com.meshlink.app.mesh.util.toMeshPacket
import com.meshlink.app.mesh.wire.NexusWireProtos.WireContentEncoding
import io.mockk.every
import io.mockk.mockk
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyAgreement
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * TEST-ONLY FAKE: In-memory [NearbyClient] simulating two physical phones exchanging
 * Nearby Connections lifecycle callbacks and byte payloads without Google Play Services.
 */
class FakeNearbyClient(
    val nodeLabel: String
) : NearbyClient {

    var advertisingCallback: ConnectionLifecycleCallback? = null
    var discoveryCallback: EndpointDiscoveryCallback? = null
    var activeLifecycleCallback: ConnectionLifecycleCallback? = null
    val acceptedPayloadCallbacks = ConcurrentHashMap<String, PayloadCallback>()
    val sentWirePayloads = CopyOnWriteArrayList<Pair<String, ByteArray>>()
    var peerBus: FakeNearbyBus? = null
    var localName: String = nodeLabel
    var isAdvertisingActive: Boolean = false
    var isDiscoveringActive: Boolean = false
    var failSendPredicate: ((endpointId: String, bytes: ByteArray) -> Exception?)? = null

    override fun startAdvertising(
        name: String,
        serviceId: String,
        lifecycleCallback: ConnectionLifecycleCallback,
        options: AdvertisingOptions,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    ) {
        localName = name
        advertisingCallback = lifecycleCallback
        activeLifecycleCallback = lifecycleCallback
        isAdvertisingActive = true
        onSuccess()
        peerBus?.notifyDiscovered(this)
    }

    override fun stopAdvertising() {
        isAdvertisingActive = false
    }

    override fun startDiscovery(
        serviceId: String,
        discoveryCallback: EndpointDiscoveryCallback,
        options: DiscoveryOptions,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    ) {
        this.discoveryCallback = discoveryCallback
        isDiscoveringActive = true
        onSuccess()
        peerBus?.notifyDiscovering(this)
    }

    override fun stopDiscovery() {
        isDiscoveringActive = false
    }

    override fun requestConnection(
        name: String,
        endpointId: String,
        lifecycleCallback: ConnectionLifecycleCallback,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    ) {
        localName = name
        activeLifecycleCallback = lifecycleCallback
        onSuccess()
        peerBus?.initiateConnection(from = this, toEndpointId = endpointId)
    }

    override fun acceptConnection(
        endpointId: String,
        payloadCallback: PayloadCallback,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    ) {
        acceptedPayloadCallbacks[endpointId] = payloadCallback
        onSuccess()
        peerBus?.onAccepted(this, endpointId)
    }

    override fun rejectConnection(endpointId: String, onSuccess: () -> Unit, onFailure: (Exception) -> Unit) {
        onSuccess()
        peerBus?.onRejected(this, endpointId)
    }

    override fun sendPayload(endpointId: String, payload: Payload, onSuccess: () -> Unit, onFailure: (Exception) -> Unit) {
        val bytes = payload.asBytes() ?: ByteArray(0)
        sentWirePayloads.add(endpointId to bytes)
        val failure = failSendPredicate?.invoke(endpointId, bytes)
        if (failure != null) {
            onFailure(failure)
            return
        }
        onSuccess()
        peerBus?.deliverPayload(from = this, toEndpointId = endpointId, payload = payload)
    }

    override fun disconnectFromEndpoint(endpointId: String) {
        acceptedPayloadCallbacks.remove(endpointId)
        peerBus?.disconnect(this, endpointId)
    }

    override fun stopAllEndpoints() {
        acceptedPayloadCallbacks.clear()
        isAdvertisingActive = false
        isDiscoveringActive = false
    }
}

class FakeNearbyBus {
    private val links = ConcurrentHashMap<Pair<FakeNearbyClient, String>, Pair<FakeNearbyClient, String>>()
    private val pendingAccepts = ConcurrentHashMap.newKeySet<Pair<FakeNearbyClient, String>>()

    fun registerPair(
        advertiser: FakeNearbyClient,
        advEndpointOnDiscoverer: String,
        discoverer: FakeNearbyClient,
        discEndpointOnAdvertiser: String
    ) {
        advertiser.peerBus = this
        discoverer.peerBus = this
        links[discoverer to advEndpointOnDiscoverer] = advertiser to discEndpointOnAdvertiser
        links[advertiser to discEndpointOnAdvertiser] = discoverer to advEndpointOnDiscoverer
    }

    fun notifyDiscovered(advertiser: FakeNearbyClient) {
        links.forEach { (key, target) ->
            if (target.first === advertiser && key.first.isDiscoveringActive) {
                val info = mockk<DiscoveredEndpointInfo>(relaxed = true)
                every { info.endpointName } returns advertiser.localName
                key.first.discoveryCallback?.onEndpointFound(key.second, info)
            }
        }
    }

    fun notifyDiscovering(discoverer: FakeNearbyClient) {
        links.forEach { (key, target) ->
            if (key.first === discoverer && target.first.isAdvertisingActive) {
                val info = mockk<DiscoveredEndpointInfo>(relaxed = true)
                every { info.endpointName } returns target.first.localName
                discoverer.discoveryCallback?.onEndpointFound(key.second, info)
            }
        }
    }

    fun initiateConnection(from: FakeNearbyClient, toEndpointId: String) {
        val (remote, remoteEndpointForFrom) = links[from to toEndpointId] ?: return
        val fromInfo = mockk<ConnectionInfo>(relaxed = true)
        every { fromInfo.endpointName } returns remote.localName
        every { fromInfo.authenticationDigits } returns "4821"
        every { fromInfo.isIncomingConnection } returns false

        val remoteInfo = mockk<ConnectionInfo>(relaxed = true)
        every { remoteInfo.endpointName } returns from.localName
        every { remoteInfo.authenticationDigits } returns "4821"
        every { remoteInfo.isIncomingConnection } returns true

        from.activeLifecycleCallback?.onConnectionInitiated(toEndpointId, fromInfo)
        remote.advertisingCallback?.onConnectionInitiated(remoteEndpointForFrom, remoteInfo)
    }

    fun onAccepted(who: FakeNearbyClient, endpointId: String) {
        pendingAccepts.add(who to endpointId)
        val (remote, remoteEp) = links[who to endpointId] ?: return
        if ((remote to remoteEp) in pendingAccepts) {
            who.activeLifecycleCallback?.onConnectionResult(endpointId, ConnectionResolution(Status.RESULT_SUCCESS))
            remote.activeLifecycleCallback?.onConnectionResult(remoteEp, ConnectionResolution(Status.RESULT_SUCCESS))
        }
    }

    fun onRejected(who: FakeNearbyClient, endpointId: String) {
        val (remote, remoteEp) = links[who to endpointId] ?: return
        pendingAccepts.remove(who to endpointId)
        pendingAccepts.remove(remote to remoteEp)
        val rejected = ConnectionResolution(Status(ConnectionsStatusCodes.STATUS_CONNECTION_REJECTED, "Rejected"))
        who.activeLifecycleCallback?.onConnectionResult(endpointId, rejected)
        remote.activeLifecycleCallback?.onConnectionResult(remoteEp, rejected)
    }

    fun deliverPayload(from: FakeNearbyClient, toEndpointId: String, payload: Payload) {
        val (remote, remoteEp) = links[from to toEndpointId] ?: return
        remote.acceptedPayloadCallbacks[remoteEp]?.onPayloadReceived(remoteEp, payload)
    }

    fun disconnect(who: FakeNearbyClient, endpointId: String) {
        val (remote, remoteEp) = links[who to endpointId] ?: return
        pendingAccepts.remove(who to endpointId)
        pendingAccepts.remove(remote to remoteEp)
        remote.activeLifecycleCallback?.onDisconnected(remoteEp)
    }
}

internal class TestKeyProvider : KeyProvider {
    override val keyPair: KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    override val publicKeyBytes: ByteArray get() = keyPair.public.encoded

    override val deviceId: String = MessageDigest.getInstance("SHA-256")
        .digest(publicKeyBytes)
        .joinToString("") { "%02x".format(it) }
        .take(16)

    override fun computeSharedSecret(peerPublicKeyBytes: ByteArray): ByteArray {
        val kf = java.security.KeyFactory.getInstance("EC")
        val peerPub = kf.generatePublic(java.security.spec.X509EncodedKeySpec(peerPublicKeyBytes))
        return KeyAgreement.getInstance("ECDH").apply {
            init(keyPair.private)
            doPhase(peerPub, true)
        }.generateSecret()
    }

    override fun sign(data: ByteArray): String = ""
    override fun verify(data: ByteArray, signatureBase64: String, publicKeyBase64: String): Boolean = true
}

@RunWith(RobolectricTestRunner::class)
class FakeNearbyClientProtocolTest {

    private lateinit var context: Context
    private lateinit var dbA: AppDatabase
    private lateinit var dbB: AppDatabase
    private lateinit var fakeClientA: FakeNearbyClient
    private lateinit var fakeClientB: FakeNearbyClient
    private lateinit var repoA: NearbyRepositoryImpl
    private lateinit var repoB: NearbyRepositoryImpl
    private lateinit var sosRepoB: SosRepositoryImpl

    private fun createNode(client: FakeNearbyClient, displayName: String, db: AppDatabase): Pair<NearbyRepositoryImpl, SosRepositoryImpl> {
        val keyProvider = TestKeyProvider()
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
                every { getBatteryLevel() } returns 90
            },
            userProfileManager = userProfile,
            meshtasticTransport = mockk<MeshtasticTransport>(relaxed = true).apply {
                every { incomingPackets } returns kotlinx.coroutines.flow.MutableSharedFlow()
            },
            locationSyncManager = mockk(relaxed = true),
            sosBeaconAdvertiser = mockk<SosBeaconAdvertiser>(relaxed = true).apply {
                every { detectedBeacons } returns kotlinx.coroutines.flow.MutableSharedFlow()
            },
            sosNonceGenerator = SosNonceGenerator(),
            settingsRepository = null,
            sosRepository = sosRepo,
            autoConnectOnDiscovery = false,
            autoAcceptConnections = false
        )
        return repo to sosRepo
    }

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        dbA = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        dbB = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        fakeClientA = FakeNearbyClient("Phone-A")
        fakeClientB = FakeNearbyClient("Phone-B")
        val bus = FakeNearbyBus()
        bus.registerPair(
            advertiser = fakeClientA,
            advEndpointOnDiscoverer = "ep-A",
            discoverer = fakeClientB,
            discEndpointOnAdvertiser = "ep-B"
        )
        repoA = createNode(fakeClientA, "Phone-A", dbA).first
        val pairB = createNode(fakeClientB, "Phone-B", dbB)
        repoB = pairB.first
        sosRepoB = pairB.second
    }

    @After
    fun tearDown() {
        repoA.cleanup()
        repoB.cleanup()
        // Allow in-flight IO coroutines from Room/Nearby callbacks to observe cancellation before closing DBs
        Thread.sleep(100)
        dbA.close()
        dbB.close()
    }

    private inline fun waitUntil(timeoutMs: Long = 5000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(25)
        }
    }

    private suspend fun connectBothSides() {
        repoA.startAdvertisingOnly()
        repoB.startDiscoveryOnly()
        assertEquals(1, repoB.discoveredDevices.value.size)
        assertEquals(ConnectionState.DISCOVERED, repoB.connectionStates.value["ep-A"])

        // User B requests connection to A — no auto-accept on either side
        repoB.requestConnection("ep-A")
        assertTrue(repoB.pendingConnections.value.any { it.endpointId == "ep-A" && it.authDigits == "4821" })
        assertTrue(repoA.pendingConnections.value.any { it.endpointId == "ep-B" && it.authDigits == "4821" })
        assertFalse(repoA.connectionStates.value["ep-B"] == ConnectionState.AUTHENTICATED)

        // Manual accept on both sides -> triggers ECDH handshake -> AUTHENTICATED + matching SAS
        repoB.acceptConnection("ep-A")
        repoA.acceptConnection("ep-B")

        // Give IO dispatcher a moment to run ECDH coroutine
        waitUntil {
            repoA.connectionStates.value["ep-B"] == ConnectionState.AUTHENTICATED &&
                repoB.connectionStates.value["ep-A"] == ConnectionState.AUTHENTICATED
        }
        assertEquals(ConnectionState.AUTHENTICATED, repoA.connectionStates.value["ep-B"])
        assertEquals(ConnectionState.AUTHENTICATED, repoB.connectionStates.value["ep-A"])
        assertNotNull(repoA.sasTokens.value["ep-B"])
        assertEquals(repoA.sasTokens.value["ep-B"], repoB.sasTokens.value["ep-A"])
    }

    @Test
    fun `two-device connection, encrypted SOS A to B, and authenticated ACK B to A`() = runTest {
        val receivedOnA = Collections.synchronizedList(mutableListOf<MeshPacket>())
        val collectJob = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            repoA.incomingPackets.collect { receivedOnA.add(it) }
        }

        connectBothSides()

        val sos = SosPacketData(
            uuid = "sos-e2e-uuid-001",
            senderId = "ignored-overwritten",
            emergencyType = SosPacketData.EmergencyType.MEDICAL,
            severity = 5,
            latitude = 12.9716,
            longitude = 77.5946,
            message = "Trapped on 3rd floor"
        )
        repoA.sendSos(sos.toJson())

        // Wait for SOS to arrive on B and ACK to return to A
        waitUntil {
            val ackArrived = synchronized(receivedOnA) {
                receivedOnA.any { it.type == MeshPacket.PacketType.ACK && it.content == "sos-e2e-uuid-001" }
            }
            val savedOnB = sosRepoB.getSosByUuid("sos-e2e-uuid-001")
            ackArrived && savedOnB != null
        }

        // Verify wire payload was AES-GCM encrypted (not plaintext SOS text)
        val sosWire = fakeClientA.sentWirePayloads
            .mapNotNull { it.second.toMeshPacket() }
            .firstOrNull { it.type == MeshPacket.PacketType.SOS }
        assertNotNull(sosWire)
        assertFalse("Wire payload must be AES-GCM encrypted, not plaintext", sosWire!!.content.contains("Trapped on 3rd floor"))

        // Verify Device B persisted full SOS details in sos_packets
        val savedOnB = sosRepoB.getSosByUuid("sos-e2e-uuid-001")
        assertNotNull("Device B must persist received SOS in sos_packets", savedOnB)
        assertEquals(SosPacketData.EmergencyType.MEDICAL, savedOnB!!.emergencyType)
        assertEquals(5, savedOnB.severity)
        assertTrue(savedOnB.message.contains("Trapped on 3rd floor"))
        assertEquals(SosPacketData.SosStatus.RELAYED, savedOnB.status)

        // Verify Device A received the authenticated ACK for sos-e2e-uuid-001
        val ackReceived = synchronized(receivedOnA) {
            receivedOnA.any { it.type == MeshPacket.PacketType.ACK && it.content == "sos-e2e-uuid-001" }
        }
        assertTrue("Device A must receive ACK packet on incomingPackets", ackReceived)

        collectJob.cancel()
    }

    @Test
    fun `tampered SOS payload fails AES-GCM decryption and is rejected`() = runTest {
        connectBothSides()

        val sos = SosPacketData(
            uuid = "sos-tamper-001",
            senderId = "sender",
            emergencyType = SosPacketData.EmergencyType.FIRE,
            severity = 4,
            message = "Smoke in stairwell"
        )
        repoA.sendSos(sos.toJson())
        waitUntil {
            fakeClientA.sentWirePayloads.any { it.second.toMeshPacket()?.type == MeshPacket.PacketType.SOS }
        }

        // Grab wire packet and flip bytes in Base64 ciphertext to forge a tampered packet
        val origWire = fakeClientA.sentWirePayloads
            .mapNotNull { it.second.toMeshPacket() }
            .first { it.type == MeshPacket.PacketType.SOS }
        val forged = origWire.copy(
            messageId = "sos-tamper-002",
            content = origWire.content.dropLast(4) + "AAAA"
        )
        val payload = Payload.fromBytes(forged.toBytes())
        // Deliver tampered packet directly to B's payload callback
        fakeClientB.acceptedPayloadCallbacks["ep-A"]?.onPayloadReceived("ep-A", payload)
        waitUntil(2000L) {
            repoB.diagnosticsSnapshot.value.recentErrors.any { it.code == MeshErrorCode.DECRYPTION_FAILED }
        }

        val notSaved = sosRepoB.getSosByUuid("sos-tamper-002")
        assertEquals(null, notSaved)
        assertTrue(
            "Decryption failure must be logged in diagnostics",
            repoB.diagnosticsSnapshot.value.recentErrors.any { it.code == MeshErrorCode.DECRYPTION_FAILED }
        )
    }

    @Test
    fun `replay of identical SOS messageId is dropped and logged`() = runTest {
        connectBothSides()

        val sos = SosPacketData(
            uuid = "sos-replay-001",
            senderId = "sender",
            emergencyType = SosPacketData.EmergencyType.LOST,
            severity = 3,
            message = "Lost on trail"
        )
        repoA.sendSos(sos.toJson())
        waitUntil { sosRepoB.getSosByUuid("sos-replay-001") != null }
        assertNotNull(sosRepoB.getSosByUuid("sos-replay-001"))

        val countBefore = repoB.diagnosticsSnapshot.value.messagesReceivedCount
        // Re-deliver exact same raw wire payload
        val rawWireBytes = fakeClientA.sentWirePayloads.last { it.second.toMeshPacket()?.type == MeshPacket.PacketType.SOS }.second
        fakeClientB.acceptedPayloadCallbacks["ep-A"]?.onPayloadReceived("ep-A", Payload.fromBytes(rawWireBytes))
        waitUntil { repoB.diagnosticsSnapshot.value.recentLogs.any { it.contains("REPLAY_DROPPED") } }

        assertEquals(countBefore, repoB.diagnosticsSnapshot.value.messagesReceivedCount)
        assertTrue(
            repoB.diagnosticsSnapshot.value.recentLogs.any { it.contains("REPLAY_DROPPED") }
        )
    }

    @Test
    fun `malformed and oversized packets are rejected safely without crash`() = runTest {
        connectBothSides()

        fakeClientB.acceptedPayloadCallbacks["ep-A"]?.onPayloadReceived(
            "ep-A",
            Payload.fromBytes("{broken-json".toByteArray())
        )
        fakeClientB.acceptedPayloadCallbacks["ep-A"]?.onPayloadReceived(
            "ep-A",
            Payload.fromBytes(ByteArray(MAX_PACKET_BYTES + 100) { 0x41 })
        )
        waitUntil { repoB.diagnosticsSnapshot.value.recentErrors.any { it.code == MeshErrorCode.INVALID_OR_OVERSIZED_PACKET } }

        val errors = repoB.diagnosticsSnapshot.value.recentErrors
        assertTrue(errors.any { it.code == MeshErrorCode.INVALID_OR_OVERSIZED_PACKET })
    }

    @Test
    fun `unauthenticated endpoint sending SOS before handshake is rejected`() = runTest {
        repoA.startAdvertisingOnly()
        repoB.startDiscoveryOnly()
        repoB.requestConnection("ep-A")
        repoB.acceptConnection("ep-A")
        repoA.acceptConnection("ep-B")
        // Do NOT wait for handshake — immediately inject an SOS from an unauthenticated endpoint ep-fake
        val spoofed = MeshPacket(
            senderId = "SPOOF",
            receiverId = "*",
            content = """{"uuid":"sos-unauth-999","message":"spoof"}""",
            timestamp = System.currentTimeMillis(),
            type = MeshPacket.PacketType.SOS,
            messageId = "sos-unauth-999"
        )
        fakeClientB.acceptedPayloadCallbacks["ep-A"]?.onPayloadReceived(
            "ep-unknown",
            Payload.fromBytes(spoofed.toBytes())
        )
        waitUntil { repoB.diagnosticsSnapshot.value.recentErrors.any { it.code == MeshErrorCode.UNAUTHENTICATED_PEER } }
        assertEquals(null, sosRepoB.getSosByUuid("sos-unauth-999"))
        assertTrue(repoB.diagnosticsSnapshot.value.recentErrors.any { it.code == MeshErrorCode.UNAUTHENTICATED_PEER })
    }

    @Test
    fun `oversized outbound packet exceeding Nearby 32768 byte limit is rejected cleanly before sendPayload`() = runTest {
        connectBothSides()
        val sosBefore = fakeClientA.sentWirePayloads.count { it.second.toMeshPacket()?.type == MeshPacket.PacketType.SOS }
        // 33,000 bytes plaintext JSON fits under 65,536 B MAX_PACKET_BYTES,
        // and still exceeds Google Nearby 32,768 B Payload.Type.BYTES limit even with compact Protobuf framing.
        val oversizedRawContent = """{"uuid":"sos-big-001","message":"${"Z".repeat(33_000)}"}"""
        repoA.sendSos(oversizedRawContent)
        waitUntil(2000L) {
            repoA.diagnosticsSnapshot.value.recentErrors.any { it.code == MeshErrorCode.INVALID_OR_OVERSIZED_PACKET }
        }
        val sosAfter = fakeClientA.sentWirePayloads.count { it.second.toMeshPacket()?.type == MeshPacket.PacketType.SOS }

        assertEquals("Oversized SOS frame must not call Nearby sendPayload", sosBefore, sosAfter)
        assertTrue(
            repoA.diagnosticsSnapshot.value.recentErrors.any { it.code == MeshErrorCode.INVALID_OR_OVERSIZED_PACKET }
        )
    }

    @Test
    fun `two-device SOS flow emits all NexusMesh milestone logs without leaking plaintext SOS content`() = runTest {
        connectBothSides()
        val secretPlaintext = "SECRET_STAIRWELL_LOCATION_TEXT"
        val sos = SosPacketData(
            uuid = "sos-log-check-001",
            senderId = "ignored",
            emergencyType = SosPacketData.EmergencyType.MEDICAL,
            severity = 5,
            message = secretPlaintext
        )
        repoA.sendSos(sos.toJson())
        waitUntil { sosRepoB.getSosByUuid("sos-log-check-001") != null }
        waitUntil { repoB.diagnosticsSnapshot.value.recentLogs.any { it.contains("SOS_RECEIVED") } }
        repoA.disconnect("ep-B")
        waitUntil { repoA.diagnosticsSnapshot.value.recentLogs.any { it.contains("DISCONNECTED") } }

        val logsA = repoA.diagnosticsSnapshot.value.recentLogs
        val logsB = repoB.diagnosticsSnapshot.value.recentLogs
        assertTrue(logsA.any { it.contains("ADVERTISING_STARTED") })
        assertTrue(logsB.any { it.contains("DISCOVERY_STARTED") })
        assertTrue(logsB.any { it.contains("ENDPOINT_FOUND") })
        assertTrue(logsB.any { it.contains("CONNECTION_REQUESTED") })
        assertTrue(logsA.any { it.contains("CONNECTION_ESTABLISHED") })
        assertTrue(logsA.any { it.contains("SOS_SENT") })
        assertTrue(logsB.any { it.contains("DECRYPT_OK") })
        assertTrue(logsB.any { it.contains("SOS_RECEIVED") })
        assertTrue(logsA.any { it.contains("DISCONNECTED") })

        assertFalse("Plaintext SOS content must never appear in Phone-A logs", logsA.any { it.contains(secretPlaintext) })
        assertFalse("Plaintext SOS content must never appear in Phone-B logs", logsB.any { it.contains(secretPlaintext) })
    }

    @Test
    fun `two connected v2 peers negotiate Protobuf v1, transmit compact encrypted SOS within 180B, and reassemble fragmented packets`() =
        runTest {
            connectBothSides()

            // 1. Canonical SOS uses Protobuf v1 + compact binary AES-GCM framing and stays <= 180 bytes on wire.
            val compactSos = SosPacketData(
                uuid = "sos-proto-v1-001",
                senderId = "ignored",
                emergencyType = SosPacketData.EmergencyType.TRAPPED,
                severity = 5,
                message = "Trapped stairwell F2",
                latitude = 12.9716,
                longitude = 77.5946
            )
            repoA.sendSos(compactSos.toJson())
            waitUntil { sosRepoB.getSosByUuid("sos-proto-v1-001") != null }

            val wireEntry = fakeClientA.sentWirePayloads.lastOrNull { (_, bytes) ->
                bytes.toMeshPacket()?.type == MeshPacket.PacketType.SOS
            }
            assertNotNull("Expected outbound SOS wire frame", wireEntry)
            val wireBytes = wireEntry!!.second
            assertEquals("Expected Nexus magic byte 0x4E", WIRE_MAGIC_BYTE, wireBytes[0])
            assertEquals("Expected Protobuf v1 version byte 0x01", WIRE_VERSION_PROTO_V1_BYTE, wireBytes[1])
            assertTrue(
                "Canonical encrypted SOS wire frame must fit <= 180 bytes (actual=${wireBytes.size})",
                wireBytes.size <= 180
            )
            val decoded = wireBytes.decodeWirePacket()
            assertNotNull(decoded)
            assertEquals(WireContentEncoding.WIRE_ENCODING_AES_GCM_COMPACT_SOS, decoded!!.contentEncoding)
            assertEquals("Trapped stairwell F2", sosRepoB.getSosByUuid("sos-proto-v1-001")?.message)

            // 2. Fragmented >180B encrypted SOS arrives out-of-order through WireReassembler and is saved cleanly on B.
            val payloadCountBefore = fakeClientA.sentWirePayloads.size
            val longMessage = "Medical kit needed at sector B: ${"X".repeat(220)}"
            val largeSos = SosPacketData(
                uuid = "sos-frag-002",
                senderId = "ignored",
                emergencyType = SosPacketData.EmergencyType.MEDICAL,
                severity = 4,
                message = longMessage,
                latitude = 12.9716,
                longitude = 77.5946
            )
            val savedBus = fakeClientA.peerBus
            fakeClientA.peerBus = null
            try {
                repoA.sendSos(largeSos.toJson())
                waitUntil {
                    fakeClientA.sentWirePayloads.drop(payloadCountBefore).any { (_, bytes) ->
                        bytes.toMeshPacket()?.type == MeshPacket.PacketType.SOS && bytes.size > 180
                    }
                }
            } finally {
                fakeClientA.peerBus = savedBus
            }

            val largeWire = fakeClientA.sentWirePayloads.drop(payloadCountBefore).last { (_, bytes) ->
                bytes.toMeshPacket()?.type == MeshPacket.PacketType.SOS
            }.second
            val fragments = WireFragmenter.fragment(largeWire, maxFrameBytes = 90)
            assertTrue("Expected >= 3 MTU fragments, got ${fragments.size}", fragments.size >= 3)
            assertTrue("All fragments must be <= 90 bytes", fragments.all { it.size <= 90 })

            val recvCallbackOnB = fakeClientB.acceptedPayloadCallbacks["ep-A"]
            assertNotNull("Expected active payload callback on Phone-B for ep-A", recvCallbackOnB)
            fragments.reversed().forEach { chunk ->
                recvCallbackOnB!!.onPayloadReceived("ep-A", Payload.fromBytes(chunk))
            }

            waitUntil { sosRepoB.getSosByUuid("sos-frag-002") != null }
            val received = sosRepoB.getSosByUuid("sos-frag-002")
            assertNotNull(received)
            assertEquals(longMessage, received!!.message)
            assertEquals(SosPacketData.EmergencyType.MEDICAL, received.emergencyType)
        }
}
