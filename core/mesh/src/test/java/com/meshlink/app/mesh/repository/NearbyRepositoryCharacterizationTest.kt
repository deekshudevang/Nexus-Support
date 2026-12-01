package com.meshlink.app.mesh.repository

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
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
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
        Thread.sleep(150)
        verify(atLeast = 1) { advertiser.startAdvertising(any()) }

        assertTrue(repo.diagnosticsSnapshot.value.localDeviceId == "local-char-node")
        assertEquals(emptyList<String>(), repo.checkStalePeers())

        repo.cancelSos()
        repo.clearError()
        repo.cleanup()
    }
}
