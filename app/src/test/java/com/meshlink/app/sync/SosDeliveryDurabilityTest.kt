package com.meshlink.app.sync

import android.Manifest
import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.meshlink.app.ai.domain.OfflineAiCoordinator
import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.crypto.session.HandshakeManager
import com.meshlink.app.data.local.dao.AssignmentDao
import com.meshlink.app.data.local.dao.SosPacketDao
import com.meshlink.app.data.local.entity.SosPacketEntity
import com.meshlink.app.data.remote.NetworkModule
import com.meshlink.app.data.repository.SosRepositoryImpl
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.location.LocationTracker
import com.meshlink.app.mesh.routing.MeshRouter
import com.meshlink.app.mesh.transport.SosBeaconAdvertiser
import com.meshlink.app.mesh.transport.SosNonceGenerator
import com.meshlink.app.service.BootCompletedReceiver
import com.meshlink.app.testing.MainDispatcherRule
import com.meshlink.app.ui.sos.SosViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec

/**
 * Task 1.5a end-to-end durability tests in `:app` across:
 * trigger -> persisted outbox -> OS process death (disk reload & fresh ViewModel/worker) ->
 * device reboot -> transient gateway failure retry -> backend receipt reconciliation -> ACK persistence.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SosDeliveryDurabilityTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application
    private lateinit var storeFile: File
    private lateinit var mockWebServer: MockWebServer
    private lateinit var settingsRepository: SettingsRepository

    private val testDeviceId = "node-durability-001"
    private val keyProvider = object : KeyProvider {
        override val keyPair: KeyPair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        override val publicKeyBytes: ByteArray get() = keyPair.public.encoded
        override val deviceId: String = testDeviceId
        override fun computeSharedSecret(peerPublicKeyBytes: ByteArray): ByteArray = ByteArray(32)
        override fun sign(data: ByteArray): String = "dGVzdC1zaWc="
        override fun verify(data: ByteArray, signatureBase64: String, publicKeyBase64: String): Boolean = true
    }

    /** File-backed [SosPacketDao] test double surviving recreated Repository/ViewModel/Worker instances. */
    private class FileBackedSosPacketDao(private val backingFile: File) : SosPacketDao {
        private val lock = Any()
        private val gson = Gson()
        private val listType = object : TypeToken<List<SosPacketEntity>>() {}.type
        private val stateFlow = MutableStateFlow(readAll())

        private fun readAll(): List<SosPacketEntity> = synchronized(lock) {
            if (!backingFile.exists() || backingFile.length() == 0L) return emptyList()
            return gson.fromJson<List<SosPacketEntity>>(backingFile.readText(), listType) ?: emptyList()
        }

        private fun writeAll(items: List<SosPacketEntity>) = synchronized(lock) {
            val sorted = items.sortedByDescending { it.timestamp }
            backingFile.writeText(gson.toJson(sorted))
            stateFlow.value = sorted
        }

        override suspend fun insert(packet: SosPacketEntity) = synchronized(lock) {
            writeAll(readAll().filterNot { it.uuid == packet.uuid } + packet)
        }

        override fun getAll(): Flow<List<SosPacketEntity>> = stateFlow
        override suspend fun getAllPacketsBlocking(): List<SosPacketEntity> = readAll()
        override fun getByEmergencyType(type: String): Flow<List<SosPacketEntity>> =
            stateFlow.map { it.filter { p -> p.emergencyType == type } }
        override fun getBySender(senderId: String): Flow<List<SosPacketEntity>> =
            stateFlow.map { it.filter { p -> p.senderId == senderId } }
        override suspend fun updateStatus(uuid: String, status: String) = synchronized(lock) {
            writeAll(readAll().map { if (it.uuid == uuid) it.copy(status = status) else it })
        }
        override suspend fun updateStatusIfNotTerminal(uuid: String, status: String) = synchronized(lock) {
            writeAll(
                readAll().map {
                    if (it.uuid == uuid && it.status != "DELIVERED" && it.status != "ACKNOWLEDGED" && it.status != "RESPONDED") {
                        it.copy(status = status)
                    } else {
                        it
                    }
                }
            )
        }
        override suspend fun updateCoordinatesIfActive(
            uuid: String,
            latitude: Double,
            longitude: Double,
            message: String
        ): Int = synchronized(lock) {
            var updated = 0
            val rows = readAll().map {
                if (it.uuid == uuid && it.status != "CANCELLED" && it.status != "EXPIRED") {
                    updated = 1
                    it.copy(latitude = latitude, longitude = longitude, message = message, cloudSynced = false)
                } else {
                    it
                }
            }
            if (updated > 0) writeAll(rows)
            updated
        }
        override suspend fun deleteOlderThan(cutoffTimestamp: Long) = synchronized(lock) {
            writeAll(readAll().filter { it.timestamp >= cutoffTimestamp })
        }
        override suspend fun getByUuid(uuid: String): SosPacketEntity? = readAll().firstOrNull { it.uuid == uuid }
        override suspend fun getActiveLocal(senderId: String): SosPacketEntity? =
            readAll().firstOrNull {
                it.senderId == senderId &&
                    (it.status == "PENDING" || it.status == "SENT" || (it.status == "FAILED" && !it.cloudSynced))
            }
        override fun getActiveLocalFlow(senderId: String): Flow<SosPacketEntity?> =
            stateFlow.map { list ->
                list.firstOrNull {
                    it.senderId == senderId &&
                        (it.status == "PENDING" || it.status == "SENT" || (it.status == "FAILED" && !it.cloudSynced))
                }
            }
        override suspend fun deleteByUuid(uuid: String) = synchronized(lock) {
            writeAll(readAll().filterNot { it.uuid == uuid })
        }
        override suspend fun getTotalCount(): Int = readAll().size
        override suspend fun deleteOldest(count: Int) = synchronized(lock) {
            val toDrop = readAll()
                .filter { it.cloudSynced && it.status != "PENDING" && it.status != "SENT" }
                .sortedBy { it.timestamp }
                .take(count)
                .map { it.uuid }
                .toSet()
            writeAll(readAll().filterNot { it.uuid in toDrop })
        }
        override fun getActiveCount(): Flow<Int> =
            stateFlow.map { list -> list.count { it.status == "PENDING" || it.status == "RELAYED" } }
        override suspend fun markCloudSynced(uuid: String) = synchronized(lock) {
            writeAll(readAll().map { if (it.uuid == uuid) it.copy(cloudSynced = true) else it })
        }
        override suspend fun recordHopAck(uuid: String, timestampMs: Long): Int = synchronized(lock) {
            var count = 0
            writeAll(
                readAll().map {
                    if (it.uuid == uuid) {
                        count++
                        it.copy(
                            hopAckAt = it.hopAckAt ?: timestampMs,
                            status = if (it.status in setOf("PENDING", "SENT", "FAILED")) "ACKNOWLEDGED" else it.status
                        )
                    } else it
                }
            )
            count
        }
        override suspend fun recordGatewayAck(uuid: String, timestampMs: Long): Int = synchronized(lock) {
            var count = 0
            writeAll(
                readAll().map {
                    if (it.uuid == uuid) {
                        count++
                        it.copy(
                            gatewayAckAt = it.gatewayAckAt ?: timestampMs,
                            cloudSynced = true,
                            status = if (it.status in setOf("PENDING", "SENT", "RELAYED", "FAILED", "ACKNOWLEDGED")) "DELIVERED" else it.status
                        )
                    } else it
                }
            )
            count
        }
        override suspend fun recordResponderAck(uuid: String, timestampMs: Long): Int = synchronized(lock) {
            var count = 0
            writeAll(
                readAll().map {
                    if (it.uuid == uuid) {
                        count++
                        it.copy(
                            responderAckAt = it.responderAckAt ?: timestampMs,
                            cloudSynced = true,
                            status = if (it.status != "CANCELLED" && it.status != "EXPIRED") "RESPONDED" else it.status
                        )
                    } else it
                }
            )
            count
        }
        override suspend fun getAwaitingResponderAck(senderId: String): List<SosPacketEntity> =
            readAll().filter { it.senderId == senderId && it.responderAckAt == null && it.status != "CANCELLED" && it.status != "EXPIRED" }
        override fun getPendingCloudSyncCountFlow(): Flow<Int> =
            stateFlow.map { list ->
                list.count { !it.cloudSynced && it.status != "DELIVERED" && it.status != "RESPONDED" && it.status != "CANCELLED" && it.status != "EXPIRED" }
            }
    }

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        storeFile = tempFolder.newFile("sos_outbox.json")
        mockWebServer = MockWebServer()
        mockWebServer.start()

        settingsRepository = mockk(relaxed = true)
        every { settingsRepository.getEffectiveBackendBaseUrl() } returns mockWebServer.url("/").toString()
        every { settingsRepository.getEffectiveGatewayKey() } returns "meshlink_gw_dev_secret"
    }

    @After
    fun tearDown() {
        mainDispatcherRule.clearViewModels()
        mockWebServer.shutdown()
    }

    private fun createWorker(sosDao: SosPacketDao): GatewaySyncWorker {
        val okHttp = NetworkModule.createOkHttpClient(
            settingsRepository = settingsRepository,
            keyProvider = keyProvider,
            certificatePinner = null
        )
        val backendService = NetworkModule.provideMeshBackendService(okHttp)
        val workerParams = mockk<WorkerParameters>(relaxed = true)
        every { workerParams.inputData } returns androidx.work.Data.EMPTY
        val assignmentDao = mockk<AssignmentDao>(relaxed = true)
        coEvery { assignmentDao.getUnsyncedAssignments() } returns emptyList()
        return GatewaySyncWorker(
            context = app,
            params = workerParams,
            sosDao = sosDao,
            assignmentDao = assignmentDao,
            backendService = backendService,
            settingsRepository = settingsRepository,
            keyProvider = keyProvider
        )
    }

    @Test
    fun `triggered SOS survives OS process death, restores ViewModel state, and reconciles via GatewaySyncWorker`() =
        mainDispatcherRule.testScope.runTest {
            val nearbyRepo = mockk<NearbyRepository>(relaxed = true)
            every { nearbyRepo.incomingPackets } returns MutableSharedFlow()
            val locationTracker = mockk<LocationTracker>(relaxed = true)
            coEvery { locationTracker.getCurrentLocation(any()) } returns null

            // 1. Trigger SOS before simulated OS process kill
            val sosDaoBefore = FileBackedSosPacketDao(storeFile)
            val sosRepoBefore = SosRepositoryImpl(sosDaoBefore, keyProvider)
            val vmBefore = mainDispatcherRule.track {
                SosViewModel(
                    context = app,
                    myDeviceId = testDeviceId,
                    locationTracker = locationTracker,
                    meshRouter = mockk<MeshRouter>(relaxed = true),
                    nearbyRepository = nearbyRepo,
                    sosRepository = sosRepoBefore,
                    deviceRepository = mockk<DeviceRepository>(relaxed = true),
                    handshakeManager = mockk<HandshakeManager>(relaxed = true),
                    sosBeaconAdvertiser = mockk<SosBeaconAdvertiser>(relaxed = true),
                    sosNonceGenerator = SosNonceGenerator(),
                    aiCoordinator = mockk<OfflineAiCoordinator>(relaxed = true)
                )
            }
            vmBefore.setDescription("Need rope extraction")
            vmBefore.toggleSos()
            mainDispatcherRule.testDispatcher.scheduler.runCurrent()

            val persisted = sosRepoBefore.getActiveLocalSos()
            assertNotNull("Triggered SOS must persist immediately", persisted)
            val triggeredUuid = persisted!!.uuid
            assertEquals(SosPacketData.SosStatus.SENT, persisted.status)
            mainDispatcherRule.clearViewModels()

            // 2. Recreate fresh DAO/Repository/SosViewModel from disk (post-process death)
            val sosDaoAfter = FileBackedSosPacketDao(storeFile)
            val sosRepoAfter = SosRepositoryImpl(sosDaoAfter, keyProvider)
            val recoveredBeforeVm = sosRepoAfter.getActiveLocalSos()
            assertNotNull("Active local SOS must survive disk reload", recoveredBeforeVm)
            assertEquals(triggeredUuid, recoveredBeforeVm?.uuid)
            assertFalse(sosDaoAfter.getByUuid(triggeredUuid)!!.cloudSynced)

            val vmAfter = mainDispatcherRule.track {
                SosViewModel(
                    context = app,
                    myDeviceId = testDeviceId,
                    locationTracker = locationTracker,
                    meshRouter = mockk<MeshRouter>(relaxed = true),
                    nearbyRepository = nearbyRepo,
                    sosRepository = sosRepoAfter,
                    deviceRepository = mockk<DeviceRepository>(relaxed = true),
                    handshakeManager = mockk<HandshakeManager>(relaxed = true),
                    sosBeaconAdvertiser = mockk<SosBeaconAdvertiser>(relaxed = true),
                    sosNonceGenerator = SosNonceGenerator(),
                    aiCoordinator = mockk<OfflineAiCoordinator>(relaxed = true)
                )
            }
            mainDispatcherRule.testDispatcher.scheduler.runCurrent()
            assertTrue("Recreated SosViewModel must resume active broadcast", vmAfter.isBroadcasting.value)

            // 3. Reconnect to gateway backend -> GatewaySyncWorker uploads & reconciles DELIVERED
            mockWebServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"receipts":[{"uuid":"$triggeredUuid","status":"ACKNOWLEDGED","synced":true}],"downlinks":[]}""")
            )
            val workerResult = createWorker(sosDaoAfter).doWork()
            assertEquals(ListenableWorker.Result.success(), workerResult)

            val req = mockWebServer.takeRequest()
            assertEquals("/api/v1/sync/sos", req.path?.substringBefore("?"))
            val body = req.body.readUtf8()
            assertTrue(body.contains(triggeredUuid))
            assertTrue(body.contains("Need rope extraction"))

            val syncedEntity = sosDaoAfter.getByUuid(triggeredUuid)!!
            assertTrue("Gateway receipt must mark cloudSynced=true, got $syncedEntity", syncedEntity.cloudSynced)
            assertEquals("DELIVERED", syncedEntity.status)
        }

    @Test
    fun `transient gateway 503 preserves unsynced SOS across restart until subsequent upload succeeds`() =
        mainDispatcherRule.testScope.runTest {
            val sosUuid = "sos-transient-503-002"
            FileBackedSosPacketDao(storeFile).insert(
                SosPacketEntity(
                    uuid = sosUuid,
                    senderId = testDeviceId,
                    senderName = "Field-A",
                    emergencyType = "MEDICAL",
                    severity = 5,
                    latitude = 12.97,
                    longitude = 77.59,
                    message = "503 retry durability test",
                    timestamp = 1_750_000_000L,
                    status = "PENDING",
                    hopCount = 0,
                    cloudSynced = false
                )
            )

            mockWebServer.enqueue(MockResponse().setResponseCode(503).setBody("""{"detail":"overloaded"}"""))
            val daoRetry1 = FileBackedSosPacketDao(storeFile)
            assertEquals(ListenableWorker.Result.retry(), createWorker(daoRetry1).doWork())
            val row1 = daoRetry1.getByUuid(sosUuid)!!
            assertFalse(row1.cloudSynced)
            assertEquals("PENDING", row1.status)

            mockWebServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"receipts":[{"uuid":"$sosUuid","status":"ACKNOWLEDGED","synced":true}],"downlinks":[]}""")
            )
            val daoRetry2 = FileBackedSosPacketDao(storeFile)
            assertEquals(ListenableWorker.Result.success(), createWorker(daoRetry2).doWork())
            val row2 = daoRetry2.getByUuid(sosUuid)!!
            assertTrue(row2.cloudSynced)
            assertEquals("DELIVERED", row2.status)
        }

    @Test
    fun `relayed peer SOS survives restart and uploads with MESH_RELAY provenance and hopCount`() =
        mainDispatcherRule.testScope.runTest {
            val relayedUuid = "sos-relayed-hop2-003"
            FileBackedSosPacketDao(storeFile).insert(
                SosPacketEntity(
                    uuid = relayedUuid,
                    senderId = "remote-survivor-99",
                    senderName = "Hiker-99",
                    emergencyType = "TRAPPED",
                    severity = 5,
                    latitude = 13.0,
                    longitude = 77.6,
                    message = "Relayed over 2 hops",
                    timestamp = 1_750_000_500L,
                    status = "RELAYED",
                    hopCount = 2,
                    cloudSynced = false
                )
            )

            mockWebServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"receipts":[{"uuid":"$relayedUuid","status":"ACKNOWLEDGED","synced":true}],"downlinks":[]}""")
            )
            val daoGateway = FileBackedSosPacketDao(storeFile)
            assertEquals(ListenableWorker.Result.success(), createWorker(daoGateway).doWork())

            val body = mockWebServer.takeRequest().body.readUtf8()
            assertTrue(body.contains("\"originChannel\":\"MESH_RELAY\""))
            assertTrue(body.contains("\"hopCount\":2"))
            assertEquals("DELIVERED", daoGateway.getByUuid(relayedUuid)?.status)
        }

    @Test
    fun `device reboot reschedules gateway, cloud, and cleanup periodic workers cleanly`() {
        val shadowApp = Shadows.shadowOf(app)
        shadowApp.grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val mockWm = mockk<WorkManager>(relaxed = true)

        BootCompletedReceiver { mockWm }.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))

        verify {
            mockWm.enqueueUniquePeriodicWork(
                GatewaySyncWorker.WORK_NAME_PERIODIC,
                ExistingPeriodicWorkPolicy.KEEP,
                any<PeriodicWorkRequest>()
            )
            mockWm.enqueueUniquePeriodicWork(
                "cloud_sync",
                ExistingPeriodicWorkPolicy.KEEP,
                any<PeriodicWorkRequest>()
            )
            mockWm.enqueueUniquePeriodicWork(
                "mesh_cleanup",
                ExistingPeriodicWorkPolicy.KEEP,
                any<PeriodicWorkRequest>()
            )
        }
    }

    @Test
    fun `mesh ACK updates persisted SOS status to ACKNOWLEDGED while active`() =
        mainDispatcherRule.testScope.runTest {
            val incomingFlow = MutableSharedFlow<MeshPacket>(replay = 0)
            val nearbyRepo = mockk<NearbyRepository>(relaxed = true)
            every { nearbyRepo.incomingPackets } returns incomingFlow
            val locationTracker = mockk<LocationTracker>(relaxed = true)
            coEvery { locationTracker.getCurrentLocation(any()) } returns null

            val sosDao = FileBackedSosPacketDao(storeFile)
            val sosRepo = SosRepositoryImpl(sosDao, keyProvider)
            val vm = mainDispatcherRule.track {
                SosViewModel(
                    context = app,
                    myDeviceId = testDeviceId,
                    locationTracker = locationTracker,
                    meshRouter = mockk<MeshRouter>(relaxed = true),
                    nearbyRepository = nearbyRepo,
                    sosRepository = sosRepo,
                    deviceRepository = mockk<DeviceRepository>(relaxed = true),
                    handshakeManager = mockk<HandshakeManager>(relaxed = true),
                    sosBeaconAdvertiser = mockk<SosBeaconAdvertiser>(relaxed = true),
                    sosNonceGenerator = SosNonceGenerator(),
                    aiCoordinator = mockk<OfflineAiCoordinator>(relaxed = true)
                )
            }

            vm.toggleSos()
            mainDispatcherRule.testDispatcher.scheduler.runCurrent()
            val uuid = sosRepo.getActiveLocalSos()!!.uuid

            incomingFlow.emit(
                MeshPacket(
                    senderId = "peer-relay-1",
                    receiverId = testDeviceId,
                    content = uuid,
                    timestamp = System.currentTimeMillis(),
                    type = MeshPacket.PacketType.ACK
                )
            )
            mainDispatcherRule.testDispatcher.scheduler.runCurrent()

            assertEquals(SosViewModel.SosDeliveryState.PEER_ACKNOWLEDGED, vm.deliveryStatus.value)
            assertEquals(SosPacketData.SosStatus.ACKNOWLEDGED, sosRepo.getSosByUuid(uuid)?.status)
        }

    @Test
    fun `unsynced FAILED local SOS recovers after process death and promotes to DELIVERED via GatewaySyncWorker`() =
        mainDispatcherRule.testScope.runTest {
            val failedUuid = "sos-failed-recovery-004"
            FileBackedSosPacketDao(storeFile).insert(
                SosPacketEntity(
                    uuid = failedUuid,
                    senderId = testDeviceId,
                    senderName = "Node-1",
                    emergencyType = "TRAPPED",
                    severity = 5,
                    message = "Exhausted 5 nearby attempts offline",
                    timestamp = 1_750_000_900L,
                    status = "FAILED",
                    hopCount = 0,
                    cloudSynced = false
                )
            )

            val nearbyRepo = mockk<NearbyRepository>(relaxed = true)
            every { nearbyRepo.incomingPackets } returns MutableSharedFlow()
            val locationTracker = mockk<LocationTracker>(relaxed = true)
            coEvery { locationTracker.getCurrentLocation(any()) } returns null

            val daoReopened = FileBackedSosPacketDao(storeFile)
            val sosRepo = SosRepositoryImpl(daoReopened, keyProvider)
            val recoveredVm = mainDispatcherRule.track {
                SosViewModel(
                    context = app,
                    myDeviceId = testDeviceId,
                    locationTracker = locationTracker,
                    meshRouter = mockk<MeshRouter>(relaxed = true),
                    nearbyRepository = nearbyRepo,
                    sosRepository = sosRepo,
                    deviceRepository = mockk<DeviceRepository>(relaxed = true),
                    handshakeManager = mockk<HandshakeManager>(relaxed = true),
                    sosBeaconAdvertiser = mockk<SosBeaconAdvertiser>(relaxed = true),
                    sosNonceGenerator = SosNonceGenerator(),
                    aiCoordinator = mockk<OfflineAiCoordinator>(relaxed = true)
                )
            }
            mainDispatcherRule.testDispatcher.scheduler.runCurrent()
            assertTrue("Unsynced FAILED SOS must resume broadcast after restart", recoveredVm.isBroadcasting.value)

            mockWebServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"receipts":[{"uuid":"$failedUuid","status":"ACKNOWLEDGED","synced":true}],"downlinks":[]}""")
            )
            assertEquals(ListenableWorker.Result.success(), createWorker(daoReopened).doWork())
            val entity = daoReopened.getByUuid(failedUuid)!!
            assertTrue(entity.cloudSynced)
            assertEquals("DELIVERED", entity.status)
        }

    @Test
    fun `relayed SOS synced by gateway uses gateway keyProvider deviceId instead of victim senderId`() = runTest {
        val storeFile = tempFolder.newFile("durability_relayed_attr.json")
        val dao = FileBackedSosPacketDao(storeFile)
        val sosRepo = SosRepositoryImpl(dao, keyProvider)

        val relayedUuid = "sos-relayed-gateway-attr-001"
        val victimSenderId = "remote-victim-07"
        assertTrue(
            sosRepo.enqueueSos(
                SosPacketData(
                    uuid = relayedUuid,
                    senderId = victimSenderId,
                    senderName = "Remote Victim",
                    emergencyType = SosPacketData.EmergencyType.MEDICAL,
                    severity = 5,
                    latitude = 12.9716,
                    longitude = 77.5946,
                    message = "Relayed across mesh",
                    timestamp = 1_750_003_000L,
                    hopCount = 1,
                    status = SosPacketData.SosStatus.RELAYED
                )
            )
        )

        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"receipts":[{"uuid":"$relayedUuid","status":"ACKNOWLEDGED","synced":true}],"downlinks":[]}""")
        )

        assertEquals(ListenableWorker.Result.success(), createWorker(dao).doWork())
        val req = mockWebServer.takeRequest()
        assertEquals(testDeviceId, req.getHeader("X-Device-Id"))
        val body = req.body.readUtf8()
        assertTrue(body.contains(""""senderId":"$victimSenderId""""))
        assertTrue(body.contains(""""gatewayDeviceId":"$testDeviceId""""))
        assertTrue("gatewayDeviceId must differ from victim senderId", testDeviceId != victimSenderId)
    }
}
