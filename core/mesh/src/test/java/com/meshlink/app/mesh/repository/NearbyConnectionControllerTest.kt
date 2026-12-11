package com.meshlink.app.mesh.repository

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.common.api.Status
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.meshlink.app.crypto.cipher.EciesService
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.crypto.session.HandshakeManager
import com.meshlink.app.crypto.session.SessionKeyStore
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.MeshPacket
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
import com.meshlink.app.mesh.util.toJsonBytes
import io.mockk.every
import io.mockk.mockk
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NearbyConnectionControllerTest {

    @Test
    fun `regression - late onConnectionResult does not downgrade AUTHENTICATED endpoint back to HANDSHAKING`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val routingTable = RoutingTable("local-ctrl-node")
        val encryptionService = EncryptionService()
        val sessionKeyStore = SessionKeyStore()
        val keyProvider = mockk<KeyProvider>(relaxed = true).apply {
            every { deviceId } returns "local-ctrl-node"
            every { publicKeyBytes } returns ByteArray(32) { 1 }
        }
        val deviceRepository = mockk<DeviceRepository>(relaxed = true)
        val userProfile = mockk<UserProfileManager>(relaxed = true).apply {
            every { getDisplayName() } returns "Ctrl Node"
        }
        val meshRouter = MeshRouter(
            context = context,
            myDeviceId = "local-ctrl-node",
            routingTable = routingTable,
            seenMessageCache = SeenMessageCache(),
            encryptionService = encryptionService,
            eciesService = EciesService(keyProvider, encryptionService),
            sessionKeyStore = sessionKeyStore,
            messageRepository = mockk<MessageRepository>(relaxed = true),
            deviceRepository = deviceRepository,
            pendingMessageRepository = mockk<PendingMessageRepository>(relaxed = true),
            userProfileManager = userProfile,
            settingsRepository = mockk<SettingsRepository>(relaxed = true),
            sosRepository = mockk<SosRepository>(relaxed = true)
        )
        val repo = NearbyRepositoryImpl(
            nearbyClient = mockk<NearbyClient>(relaxed = true),
            localDeviceId = "local-ctrl-node",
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
            meshtasticTransport = mockk<MeshtasticTransport>(relaxed = true) {
                every { incomingPackets } returns MutableSharedFlow()
            },
            locationSyncManager = mockk<LocationSyncManager>(relaxed = true),
            sosBeaconAdvertiser = mockk<SosBeaconAdvertiser>(relaxed = true) {
                every { detectedBeacons } returns MutableSharedFlow()
            },
            sosBeaconKeyStore = SosBeaconKeyStore(),
            sosBeaconAuthenticator = SosBeaconAuthenticator(SosBeaconKeyStore())
        )
        try {
            val lifecycleCb = NearbyRepositoryImpl::class.java
                .getDeclaredField("connectionLifecycleCallback")
                .apply { isAccessible = true }
                .get(repo) as ConnectionLifecycleCallback
            val payloadCb = NearbyRepositoryImpl::class.java
                .getDeclaredField("payloadCallback")
                .apply { isAccessible = true }
                .get(repo) as PayloadCallback
            val controller = NearbyRepositoryImpl::class.java
                .getDeclaredField("connectionController")
                .apply { isAccessible = true }
                .get(repo) as NearbyConnectionController

            @Suppress("UNCHECKED_CAST")
            val timeoutJobs = NearbyConnectionController::class.java
                .getDeclaredField("timeoutJobs")
                .apply { isAccessible = true }
                .get(controller) as ConcurrentHashMap<String, Job>
            val handshakeCoord = NearbyRepositoryImpl::class.java
                .getDeclaredField("handshakeCoordinator")
                .apply { isAccessible = true }
                .get(repo) as NearbyHandshakeCoordinator
            val host = NearbyHandshakeCoordinator::class.java
                .getDeclaredField("host")
                .apply { isAccessible = true }
                .get(handshakeCoord) as NearbyHandshakeHost

            val ep = "ep-late-result"
            val info = mockk<ConnectionInfo>(relaxed = true).apply {
                every { endpointName } returns "FastPeer"
                every { authenticationDigits } returns "4242"
                every { isIncomingConnection } returns true
            }
            lifecycleCb.onConnectionInitiated(ep, info)

            // Peer handshake completes before local onConnectionResult(RESULT_SUCCESS) is delivered.
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            sessionKeyStore.storeSessionKey(ep, key)
            host.markEndpointAuthenticated(ep, "peer-fast", "654321")
            assertEquals(ConnectionState.AUTHENTICATED, repo.connectionStates.value[ep])

            lifecycleCb.onConnectionResult(ep, ConnectionResolution(Status.RESULT_SUCCESS))
            assertEquals(ConnectionState.AUTHENTICATED, repo.connectionStates.value[ep])
            assertFalse(
                "Already-authenticated endpoint must not arm a stale HANDSHAKE_TIMEOUT",
                timeoutJobs.containsKey(ep)
            )

            val receivedIds = Collections.synchronizedList(mutableListOf<String>())
            val collectJob = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                repo.incomingPackets.collect { pkt -> receivedIds.add(pkt.messageId) }
            }
            val cipherB64 = Base64.encodeToString(
                encryptionService.encrypt("hello-after-race".toByteArray(Charsets.UTF_8), key),
                Base64.NO_WRAP
            )
            val chat = MeshPacket(
                senderId = "peer-fast",
                receiverId = "local-ctrl-node",
                content = cipherB64,
                timestamp = 1_700_000_020_000L,
                type = MeshPacket.PacketType.CHAT,
                messageId = "msg-after-late-result",
                originId = "peer-fast",
                finalDestId = "local-ctrl-node"
            )
            payloadCb.onPayloadReceived(ep, Payload.fromBytes(chat.toJsonBytes()))
            val deadline = System.currentTimeMillis() + 3000L
            while (System.currentTimeMillis() < deadline &&
                synchronized(receivedIds) { "msg-after-late-result" !in receivedIds }
            ) {
                Thread.sleep(20)
            }
            assertTrue(synchronized(receivedIds) { "msg-after-late-result" in receivedIds })
            collectJob.cancel()
        } finally {
            repo.cleanup()
        }
    }
}
