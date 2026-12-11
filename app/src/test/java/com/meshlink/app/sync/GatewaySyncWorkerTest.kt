package com.meshlink.app.sync

import android.content.Context
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkerParameters
import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.data.local.dao.AssignmentDao
import com.meshlink.app.data.local.dao.SosPacketDao
import com.meshlink.app.data.local.entity.AssignmentEntity
import com.meshlink.app.data.local.entity.SosPacketEntity
import com.meshlink.app.data.remote.MeshBackendService
import com.meshlink.app.domain.repository.SettingsRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

class GatewaySyncWorkerTest {

    private val context: Context = mockk(relaxed = true)
    private val workerParams: WorkerParameters = mockk(relaxed = true)
    private val sosDao: SosPacketDao = mockk(relaxed = true)
    private val assignmentDao: AssignmentDao = mockk(relaxed = true)
    private val settingsRepository: SettingsRepository = mockk(relaxed = true)
    private val keyProvider: KeyProvider = mockk(relaxed = true)
    private var mockWebServer: MockWebServer? = null

    private fun createWorker(service: MeshBackendService = mockk(relaxed = true), kp: KeyProvider = keyProvider) = GatewaySyncWorker(
        context = context,
        params = workerParams,
        sosDao = sosDao,
        assignmentDao = assignmentDao,
        backendService = service,
        settingsRepository = settingsRepository,
        keyProvider = kp
    )

    @Before
    fun setup() {
        every { workerParams.inputData } returns Data.EMPTY
        every { settingsRepository.getEffectiveBackendBaseUrl() } returns "http://127.0.0.1:8000/"
        every { settingsRepository.getEffectiveGatewayKey() } returns "meshlink_gw_dev_secret"
        every { keyProvider.deviceId } returns ""
        coEvery { assignmentDao.getUnsyncedAssignments() } returns emptyList()
    }

    @After
    fun teardown() {
        mockWebServer?.shutdown()
    }

    @Test
    fun `doWork returns success immediately when no packets in database`() = runTest {
        coEvery { sosDao.getAllPacketsBlocking() } returns emptyList()

        val worker = createWorker()
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        coVerify(exactly = 0) { sosDao.updateStatus(any(), any()) }
    }

    @Test
    fun `doWork returns success immediately when all packets are already cloud synced`() = runTest {
        val acknowledgedPackets = listOf(
            SosPacketEntity(
                uuid = "sos-uuid-1",
                senderId = "sender-1",
                senderName = "Responder 1",
                emergencyType = "MEDICAL",
                severity = 4,
                latitude = 37.77,
                longitude = -122.41,
                message = "Evacuated",
                timestamp = 1700000000L,
                status = "ACKNOWLEDGED",
                cloudSynced = true
            ),
            SosPacketEntity(
                uuid = "sos-uuid-2",
                senderId = "sender-2",
                senderName = "Responder 2",
                emergencyType = "FIRE",
                severity = 5,
                latitude = 37.78,
                longitude = -122.42,
                message = "Contained",
                timestamp = 1700000100L,
                status = "DELIVERED",
                cloudSynced = true
            )
        )

        coEvery { sosDao.getAllPacketsBlocking() } returns acknowledgedPackets

        val worker = createWorker()
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        coVerify(exactly = 0) { sosDao.updateStatus(any(), any()) }
    }

    @Test
    fun `buildWorkRequest configures connected network and exponential backoff`() {
        val request = GatewaySyncWorker.buildWorkRequest(
            gatewayUrl = "http://192.168.1.100:8000/api/v1/sync/sos",
            gatewayKey = "secret-key-123"
        )

        val spec = request.workSpec
        assertEquals(NetworkType.CONNECTED, spec.constraints.requiredNetworkType)
        assertEquals("http://192.168.1.100:8000/api/v1/sync/sos", spec.input.getString(GatewaySyncWorker.KEY_GATEWAY_URL))
        assertEquals("secret-key-123", spec.input.getString(GatewaySyncWorker.KEY_GATEWAY_KEY))
        assertTrue(spec.backoffDelayDuration > 0)
    }

    @Test
    fun `doWork synchronizes unsynced assignment status via dedicated endpoint and marks synced on 200`() = runTest {
        val server = MockWebServer()
        server.start()
        mockWebServer = server

        val backendService = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MeshBackendService::class.java)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"status":"success","assignment_id":"asgn-route-1","assignment_status":"EN_ROUTE"}""")
        )

        coEvery { sosDao.getAllPacketsBlocking() } returns emptyList()
        val unsynced = listOf(
            AssignmentEntity(
                id = "asgn-route-1",
                incidentId = "inc-1",
                responderId = "resp-1",
                status = "EN_ROUTE",
                role = "LEAD",
                notes = "En route to site",
                description = "",
                severity = 5,
                priority = 3,
                offeredAt = 1000L,
                synced = false
            )
        )
        coEvery { assignmentDao.getUnsyncedAssignments() } returns unsynced

        val worker = createWorker(service = backendService)

        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)

        val recorded = server.takeRequest()
        assertEquals("/api/v1/sync/assignments/asgn-route-1/status", recorded.path)
        assertEquals("POST", recorded.method)
        coVerify(exactly = 1) { assignmentDao.markSynced("asgn-route-1") }
    }

    @Test
    fun `doWork leaves isSynced false and returns retry when dedicated status endpoint returns 500 error`() = runTest {
        val server = MockWebServer()
        server.start()
        mockWebServer = server

        val backendService = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MeshBackendService::class.java)

        server.enqueue(
            MockResponse()
                .setResponseCode(500)
                .setBody("""{"detail":"Internal server error"}""")
        )

        coEvery { sosDao.getAllPacketsBlocking() } returns emptyList()
        val unsynced = listOf(
            AssignmentEntity(
                id = "asgn-fail-1",
                incidentId = "inc-2",
                responderId = "resp-2",
                status = "ON_SCENE",
                role = "LEAD",
                notes = "On scene",
                description = "",
                severity = 5,
                priority = 3,
                offeredAt = 1000L,
                synced = false
            )
        )
        coEvery { assignmentDao.getUnsyncedAssignments() } returns unsynced

        val worker = createWorker(service = backendService)

        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.retry(), result)

        // Verifies failed assignment was NOT marked as synced
        coVerify(exactly = 0) { assignmentDao.markSynced("asgn-fail-1") }
        coVerify(exactly = 1) { settingsRepository.recordSyncResult(any(), success = false, httpStatus = 500, error = any()) }
    }

    @Test
    fun `doWork uploads peer-acknowledged SOS that is not yet cloudSynced and marks cloudSynced on server receipt`() = runTest {
        val server = MockWebServer()
        server.start()
        mockWebServer = server

        val backendService = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MeshBackendService::class.java)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    "{\"status\":\"success\",\"synced_count\":1," +
                        "\"receipts\":[{\"uuid\":\"sos-peer-ack-1\",\"status\":\"ACKNOWLEDGED\",\"synced\":true}]," +
                        "\"downlinks\":[]}"
                )
        )

        val peerAcked = SosPacketEntity(
            uuid = "sos-peer-ack-1",
            senderId = "node-1",
            senderName = "Field Node",
            emergencyType = "MEDICAL",
            severity = 8,
            latitude = 37.77,
            longitude = -122.41,
            message = "Trauma",
            timestamp = 1700000000L,
            status = "ACKNOWLEDGED",
            cloudSynced = false
        )
        coEvery { sosDao.getAllPacketsBlocking() } returns listOf(peerAcked)

        val worker = createWorker(service = backendService)

        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)

        val recorded = server.takeRequest()
        assertEquals("/api/v1/sync/sos", recorded.path)
        assertEquals("POST", recorded.method)
        coVerify(exactly = 1) { sosDao.markCloudSynced("sos-peer-ack-1") }
        coVerify(exactly = 1) { settingsRepository.recordSyncResult(any(), success = true, syncedCount = 1, httpStatus = 200) }
    }

    @Test
    fun `doWork returns failure without marking synced when SOS sync gets HTTP 401`() = runTest {
        val server = MockWebServer()
        server.start()
        mockWebServer = server

        val backendService = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MeshBackendService::class.java)

        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"detail":"Invalid gateway credentials"}""")
        )

        val unsynced = SosPacketEntity(
            uuid = "sos-unauth-1",
            senderId = "node-1",
            emergencyType = "FIRE",
            severity = 9,
            message = "Fire",
            timestamp = 1700000000L,
            status = "PENDING",
            cloudSynced = false
        )
        coEvery { sosDao.getAllPacketsBlocking() } returns listOf(unsynced)

        val worker = createWorker(service = backendService)

        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.failure(), result)
        coVerify(exactly = 0) { sosDao.markCloudSynced(any()) }
        coVerify(exactly = 1) { settingsRepository.recordSyncResult(any(), success = false, httpStatus = 401, error = any()) }
    }

    @Test
    fun `doWork fails loudly before network call when production URL placeholder is unconfigured or gateway key blank`() = runTest {
        every { settingsRepository.getEffectiveBackendBaseUrl() } returns "https://unconfigured.meshlink.invalid/"
        val worker = createWorker()
        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.failure(), result)
        coVerify(
            exactly = 1
        ) { settingsRepository.recordSyncResult(any(), success = false, error = match { it.contains("not configured") }) }

        every { settingsRepository.getEffectiveBackendBaseUrl() } returns "https://command.example.org/"
        every { settingsRepository.getEffectiveGatewayKey() } returns ""
        every { keyProvider.deviceId } returns ""
        val worker2 = createWorker()
        val result2 = worker2.doWork()
        assertEquals(ListenableWorker.Result.failure(), result2)
        coVerify(
            exactly = 1
        ) { settingsRepository.recordSyncResult(any(), success = false, error = match { it.contains("Gateway API Key") }) }
    }

    @Test
    fun `doWork proceeds with per-device ECDSA identity when static gateway key is blank`() = runTest {
        val server = MockWebServer()
        server.start()
        mockWebServer = server

        val backendService = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MeshBackendService::class.java)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    "{\"status\":\"success\",\"synced_count\":1," +
                        "\"receipts\":[{\"uuid\":\"sos-ecdsa-1\",\"status\":\"ACKNOWLEDGED\",\"synced\":true}]," +
                        "\"downlinks\":[]}"
                )
        )

        every { settingsRepository.getEffectiveBackendBaseUrl() } returns server.url("/").toString()
        every { settingsRepository.getEffectiveGatewayKey() } returns ""
        every { keyProvider.deviceId } returns "0123456789abcdef"

        val packet = SosPacketEntity(
            uuid = "sos-ecdsa-1",
            senderId = "0123456789abcdef",
            emergencyType = "MEDICAL",
            severity = 5,
            message = "ECDSA auth sync without static key",
            timestamp = 1700000000L,
            status = "PENDING",
            cloudSynced = false
        )
        coEvery { sosDao.getAllPacketsBlocking() } returns listOf(packet)

        val worker = createWorker(service = backendService)
        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        coVerify(exactly = 1) { sosDao.markCloudSynced("sos-ecdsa-1") }
    }

    @Test
    fun `doWork normalizes blank senderName to senderId when serializing SOS upload`() = runTest {
        val server = MockWebServer()
        server.start()
        mockWebServer = server

        val backendService = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MeshBackendService::class.java)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    "{\"status\":\"success\",\"synced_count\":1," +
                        "\"receipts\":[{\"uuid\":\"sos-blank-name-1\",\"status\":\"ACKNOWLEDGED\",\"synced\":true}]," +
                        "\"downlinks\":[]}"
                )
        )

        val packet = SosPacketEntity(
            uuid = "sos-blank-name-1",
            senderId = "bc20fc0890fd1fd0",
            senderName = "",
            emergencyType = "LOST",
            severity = 5,
            message = "SOS!",
            timestamp = 1795844229904L,
            status = "PENDING",
            cloudSynced = false
        )
        coEvery { sosDao.getAllPacketsBlocking() } returns listOf(packet)

        val worker = createWorker(service = backendService)
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        val recorded = server.takeRequest()
        val bodyText = recorded.body.readUtf8()
        assertTrue(bodyText.contains("\"senderName\":\"bc20fc0890fd1fd0\""))
    }

    @Test
    fun `doWork polls and persists downlinks when KEY_PULL_DOWNLINKS is true even with zero unsynced SOS packets`() = runTest {
        val server = MockWebServer()
        server.start()
        mockWebServer = server

        val backendService = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MeshBackendService::class.java)

        val downlinkInput = Data.Builder()
            .putBoolean(GatewaySyncWorker.KEY_PULL_DOWNLINKS, true)
            .putString(GatewaySyncWorker.KEY_DEVICE_ID, "cd28e60bcead5ac2")
            .build()
        every { workerParams.inputData } returns downlinkInput
        coEvery { sosDao.getAllPacketsBlocking() } returns emptyList()
        coEvery { assignmentDao.getById("asgn-dl-1") } returns null

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    "{\"status\":\"success\",\"synced_count\":0,\"receipts\":[]," +
                        "\"downlinks\":[{\"id\":\"asgn-dl-1\",\"incident_id\":\"inc-dl-1\"," +
                        "\"responder_id\":\"resp-1\",\"status\":\"DISPATCHED\",\"role\":\"LEAD\"," +
                        "\"notes\":\"Rescue Sector 4\",\"severity\":9,\"priority\":1,\"offered_at\":1795845000}]}"
                )
        )

        val worker = createWorker(service = backendService)
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        val recorded = server.takeRequest()
        assertEquals("/api/v1/sync/sos", recorded.path)
        assertEquals("cd28e60bcead5ac2", recorded.getHeader("X-Device-Id"))
        assertEquals("[]", recorded.body.readUtf8())
        coVerify(exactly = 1) {
            assignmentDao.insertOrUpdate(match { it.id == "asgn-dl-1" && it.incidentId == "inc-dl-1" && it.status == "DISPATCHED" })
        }
    }

    @Test
    fun `doWork uploads connected mesh nodes and local gateway presence to admin backend`() = runTest {
        val server = MockWebServer()
        mockWebServer = server
        server.start()

        every { settingsRepository.getEffectiveBackendBaseUrl() } returns server.url("/").toString()
        val backendService = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MeshBackendService::class.java)

        val nearbyRepo = mockk<com.meshlink.app.domain.repository.NearbyRepository>(relaxed = true)
        val deviceDao = mockk<com.meshlink.app.data.local.dao.DeviceDao>(relaxed = true)
        val userProfileManager = mockk<com.meshlink.app.domain.repository.UserProfileManager>(relaxed = true)
        val batteryMonitor = mockk<com.meshlink.app.mesh.battery.BatteryMonitor>(relaxed = true)

        every { keyProvider.deviceId } returns "local-gw-01"
        every { userProfileManager.getDisplayName() } returns "Commander Phone"
        every { batteryMonitor.getBatteryLevel() } returns 82
        every { nearbyRepo.getConnectedPeers() } returns mapOf("ep-1" to "peer-dev-02")
        coEvery { deviceDao.getById("peer-dev-02") } returns com.meshlink.app.data.local.entity.KnownDeviceEntity(
            deviceId = "peer-dev-02",
            displayName = "Relay Node Beta",
            publicKey = ByteArray(0),
            lastSeen = 1795845000L,
            lastLatitude = 12.9716,
            lastLongitude = 77.5946,
            isVerified = true
        )
        coEvery { sosDao.getAllPacketsBlocking() } returns emptyList()
        every { workerParams.inputData } returns Data.Builder().putBoolean(GatewaySyncWorker.KEY_SYNC_NODES, true).build()

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"success","synced_count":2}"""))

        val worker = GatewaySyncWorker(
            context = context,
            params = workerParams,
            sosDao = sosDao,
            assignmentDao = assignmentDao,
            backendService = backendService,
            settingsRepository = settingsRepository,
            keyProvider = keyProvider,
            nearbyRepository = nearbyRepo,
            deviceDao = deviceDao,
            userProfileManager = userProfileManager,
            batteryMonitor = batteryMonitor
        )
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        val recorded = server.takeRequest()
        assertEquals("/api/v1/sync/nodes", recorded.path)
        val body = recorded.body.readUtf8()
        assertTrue(body.contains("local-gw-01"))
        assertTrue(body.contains("peer-dev-02"))
        assertTrue(body.contains("Relay Node Beta"))
    }

    @Test
    fun `doWork attributes relayed peer SOS gatewayDeviceId and X-Device-Id to keyProvider deviceId rather than senderId`() = runTest {
        val server = MockWebServer()
        server.start()
        mockWebServer = server

        val backendService = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MeshBackendService::class.java)

        every { keyProvider.deviceId } returns "gateway-node-99"
        val relayedSos = SosPacketEntity(
            uuid = "sos-relayed-attr-1",
            senderId = "trapped-peer-42",
            senderName = "Trapped Citizen",
            emergencyType = "TRAPPED",
            severity = 5,
            latitude = 12.9716,
            longitude = 77.5946,
            message = "Need extraction",
            timestamp = 1795846000L,
            status = "RELAYED",
            hopCount = 0,
            cloudSynced = false
        )
        coEvery { sosDao.getAllPacketsBlocking() } returns listOf(relayedSos)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    "{\"status\":\"success\",\"synced_count\":1," +
                        "\"receipts\":[{\"uuid\":\"sos-relayed-attr-1\",\"status\":\"ACKNOWLEDGED\",\"synced\":true}]," +
                        "\"downlinks\":[]}"
                )
        )

        val worker = createWorker(service = backendService)
        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)

        val recorded = server.takeRequest()
        assertEquals("/api/v1/sync/sos", recorded.path)
        assertEquals("gateway-node-99", recorded.getHeader("X-Device-Id"))
        val body = recorded.body.readUtf8()
        assertTrue("Original senderId must be preserved: $body", body.contains(""""senderId":"trapped-peer-42""""))
        assertTrue(
            "gatewayDeviceId must be local keyProvider deviceId (not senderId): $body",
            body.contains(""""gatewayDeviceId":"gateway-node-99"""")
        )
        assertTrue("Relayed peer packet must report MESH_RELAY: $body", body.contains(""""originChannel":"MESH_RELAY""""))
    }

    @Test
    fun `doWork reconciles gatewayAck on receipts and responderAck on sos_acks downlinks`() = runTest {
        val server = MockWebServer()
        server.start()
        mockWebServer = server

        val backendService = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(MeshBackendService::class.java)

        every { keyProvider.deviceId } returns "local-gw-01"
        val unsyncedSos = SosPacketEntity(
            uuid = "sos-gw-resp-1",
            senderId = "local-gw-01",
            emergencyType = "FIRE",
            severity = 5,
            message = "Need ladder truck",
            timestamp = 1795846000L,
            status = "ACKNOWLEDGED",
            hopAckAt = 1795846005000L,
            cloudSynced = false
        )
        coEvery { sosDao.getAllPacketsBlocking() } returns listOf(unsyncedSos)
        every { workerParams.inputData } returns Data.Builder().putBoolean(GatewaySyncWorker.KEY_PULL_DOWNLINKS, true).build()

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    "{\"status\":\"success\",\"synced_count\":1," +
                        "\"receipts\":[{\"uuid\":\"sos-gw-resp-1\",\"status\":\"ACKNOWLEDGED\",\"synced\":true}]," +
                        "\"downlinks\":[]," +
                        "\"sos_acks\":[{\"uuid\":\"sos-prev-acked-2\",\"incident_status\":\"DISPATCHED\"," +
                        "\"responder_status\":\"ACCEPTED\",\"responder_ack_at\":1795846123}]}"
                )
        )

        val worker = createWorker(service = backendService)
        assertEquals(ListenableWorker.Result.success(), worker.doWork())

        coVerify(exactly = 1) { sosDao.markCloudSynced("sos-gw-resp-1") }
        coVerify(exactly = 1) { sosDao.recordGatewayAck("sos-gw-resp-1", any()) }
        coVerify(exactly = 1) { sosDao.recordResponderAck("sos-prev-acked-2", 1795846123000L) }
    }
}
