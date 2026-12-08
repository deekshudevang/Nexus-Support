package com.meshlink.app.mesh.repository

import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.session.HandshakeManager
import com.meshlink.app.crypto.session.SessionKeyStore
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.ScanStrategy
import com.meshlink.app.domain.repository.UserProfileManager
import com.meshlink.app.mesh.battery.AdaptiveScanController
import com.meshlink.app.mesh.routing.ForwardTarget
import com.meshlink.app.mesh.routing.MeshRouter
import com.meshlink.app.mesh.routing.RoutingTable
import com.meshlink.app.mesh.transport.MeshtasticTransport
import com.meshlink.app.mesh.transport.NearbyClient
import com.meshlink.app.mesh.transport.SosBeaconAdvertiser
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import javax.crypto.SecretKey
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class NearbyDisconnectResilienceTest {

    private lateinit var nearbyClient: NearbyClient
    private lateinit var repo: NearbyRepositoryImpl
    private lateinit var discoveryCallback: EndpointDiscoveryCallback
    private lateinit var lifecycleCallback: ConnectionLifecycleCallback
    private lateinit var payloadCallback: PayloadCallback

    @Before
    fun setUp() {
        nearbyClient = mockk(relaxed = true)
        val adaptiveScanController = mockk<AdaptiveScanController>(relaxed = true)
        every { adaptiveScanController.scanStrategy } returns MutableStateFlow(ScanStrategy.CONTINUOUS)

        val routingTable = mockk<RoutingTable>(relaxed = true)
        every { routingTable.graphFlow } returns MutableStateFlow(emptyMap())

        val userProfileManager = mockk<UserProfileManager>(relaxed = true)
        every { userProfileManager.getDisplayName() } returns "zzz-local-node"

        val sessionKeyStore = mockk<SessionKeyStore>(relaxed = true)
        every { sessionKeyStore.getSessionKey(any()) } returns mockk<SecretKey>(relaxed = true)

        repo = NearbyRepositoryImpl(
            nearbyClient = nearbyClient,
            localDeviceId = "local-dev-id",
            messageRepository = mockk(relaxed = true),
            deviceRepository = mockk(relaxed = true),
            handshakeManager = mockk(relaxed = true),
            encryptionService = mockk<EncryptionService>(relaxed = true),
            sessionKeyStore = sessionKeyStore,
            meshRouter = mockk<MeshRouter>(relaxed = true),
            routingTable = routingTable,
            adaptiveScanController = adaptiveScanController,
            batteryMonitor = mockk(relaxed = true),
            userProfileManager = userProfileManager,
            meshtasticTransport = mockk<MeshtasticTransport>(relaxed = true) {
                every { incomingPackets } returns MutableSharedFlow()
            },
            locationSyncManager = mockk(relaxed = true),
            sosBeaconAdvertiser = mockk<SosBeaconAdvertiser>(relaxed = true) {
                every { detectedBeacons } returns MutableSharedFlow()
            },
            autoConnectOnDiscovery = false,
            autoAcceptConnections = false,
        )

        discoveryCallback = extractField("endpointDiscoveryCallback")
        lifecycleCallback = extractField("connectionLifecycleCallback")
        payloadCallback = extractField("payloadCallback")
    }

    @After
    fun tearDown() {
        repo.cleanup()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> extractField(name: String): T {
        val f = NearbyRepositoryImpl::class.java.getDeclaredField(name)
        f.isAccessible = true
        return f.get(repo) as T
    }

    private fun markPreviouslyAuthenticated(epId: String, peerName: String) {
        val connStates: MutableStateFlow<Map<String, ConnectionState>> = extractField("_connectionStates")
        connStates.value = connStates.value + (epId to ConnectionState.AUTHENTICATED)

        val nameToEp: MutableMap<String, String> = extractField("nameToEndpointId")
        nameToEp[peerName] = epId
    }

    @Test
    fun `unexpected disconnect enables automatic reconnect and auto-accept when peer reappears`() {
        val oldEp = "ep-1"
        val newEp = "ep-2"
        val peerName = "alpha-peer"
        markPreviouslyAuthenticated(oldEp, peerName)

        // Simulate transient Nearby drop (e.g. Wi-Fi Direct / BLE timeout after 1-2 mins)
        lifecycleCallback.onDisconnected(oldEp)

        // When peer is rediscovered with a fresh Nearby endpointId, outbound connect should auto-trigger
        val info = mockk<DiscoveredEndpointInfo>(relaxed = true)
        every { info.endpointName } returns peerName
        discoveryCallback.onEndpointFound(newEp, info)

        verify(atLeast = 1) { nearbyClient.requestConnection(any(), eq(newEp), any(), any(), any()) }

        // And incoming connection from previously-authenticated peer should auto-accept without prompt
        val connInfo = mockk<ConnectionInfo>(relaxed = true)
        every { connInfo.endpointName } returns peerName
        lifecycleCallback.onConnectionInitiated(newEp, connInfo)

        verify(atLeast = 1) { nearbyClient.acceptConnection(eq(newEp), any(), any(), any()) }
    }

    @Test
    fun `explicit local disconnect does NOT auto-reconnect when peer is rediscovered`() {
        val oldEp = "ep-manual-1"
        val newEp = "ep-manual-2"
        val peerName = "alpha-peer"
        markPreviouslyAuthenticated(oldEp, peerName)

        repo.disconnect(oldEp)
        lifecycleCallback.onDisconnected(oldEp)

        val info = mockk<DiscoveredEndpointInfo>(relaxed = true)
        every { info.endpointName } returns peerName
        discoveryCallback.onEndpointFound(newEp, info)

        verify(exactly = 0) { nearbyClient.requestConnection(any(), eq(newEp), any(), any(), any()) }
    }

    @Test
    fun `maintenance stale peer timeout preserves peer across 2-minute idle window`() {
        val epId = "ep-idle-2min"
        markPreviouslyAuthenticated(epId, "peer-a")

        val now = 1_000_000L
        val lastSeen: MutableMap<String, Long> = extractField("lastSeenTimestamps")
        lastSeen[epId] = now - 120_000L // 2 minutes since last packet

        val stale = repo.checkStalePeers(now = now, timeoutMs = NearbyRepositoryImpl.LIVE_STALE_PEER_TIMEOUT_MS)

        assertEquals(emptyList<String>(), stale)
        assertEquals(ConnectionState.AUTHENTICATED, repo.connectionStates.value[epId])
        verify(exactly = 0) { nearbyClient.disconnectFromEndpoint(epId) }
    }

    @Test
    fun `outbound payload transfer success refreshes peer lastSeenTimestamps`() {
        val epId = "ep-tx-refresh"
        markPreviouslyAuthenticated(epId, "peer-b")

        val lastSeen: MutableMap<String, Long> = extractField("lastSeenTimestamps")
        lastSeen[epId] = 1_000L

        val update = mockk<PayloadTransferUpdate>(relaxed = true)
        every { update.status } returns PayloadTransferUpdate.Status.SUCCESS
        payloadCallback.onPayloadTransferUpdate(epId, update)

        val updatedTs = lastSeen[epId] ?: 0L
        assertEquals(true, updatedTs > 1_000L)
    }

    @Test
    fun `transient heartbeat sendPayload failure does not immediately disconnect peer`() {
        val epId = "ep-hb-fail"
        markPreviouslyAuthenticated(epId, "peer-c")

        val onFailureSlot = slot<(Exception) -> Unit>()
        every {
            nearbyClient.sendPayload(eq(epId), any<Payload>(), any(), capture(onFailureSlot))
        } answers {
            onFailureSlot.captured.invoke(RuntimeException("transient nearby radio hiccup"))
        }

        val dispatcher: NearbyPacketDispatcher = extractField("packetDispatcher")
        val hb = MeshPacket(
            senderId = "local-dev-id",
            receiverId = MeshPacket.BROADCAST_DEST,
            content = """{"battery":80,"neighbors":[]}""",
            timestamp = System.currentTimeMillis(),
            type = MeshPacket.PacketType.HEARTBEAT,
            messageId = "hb-1",
            originId = "local-dev-id",
            finalDestId = MeshPacket.BROADCAST_DEST,
        )

        dispatcher.dispatchToNearby(ForwardTarget(epId, hb))

        assertEquals(ConnectionState.AUTHENTICATED, repo.connectionStates.value[epId])
        verify(exactly = 0) { nearbyClient.disconnectFromEndpoint(epId) }
    }
}
