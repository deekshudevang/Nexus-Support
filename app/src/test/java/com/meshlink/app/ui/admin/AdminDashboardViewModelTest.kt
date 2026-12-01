package com.meshlink.app.ui.admin

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.meshlink.app.data.local.dao.SosPacketDao
import com.meshlink.app.data.local.entity.SosPacketEntity
import com.meshlink.app.data.remote.AdminActionResponse
import com.meshlink.app.data.remote.AdminHealthDto
import com.meshlink.app.data.remote.AdminLoginResponse
import com.meshlink.app.data.remote.AdminUserDto
import com.meshlink.app.data.remote.AuditLogDto
import com.meshlink.app.data.remote.DeviceSummaryDto
import com.meshlink.app.data.remote.DispatchAssignmentResponse
import com.meshlink.app.data.remote.IncidentStatusChainDto
import com.meshlink.app.data.remote.MeshBackendService
import com.meshlink.app.data.remote.ResponderDto
import com.meshlink.app.data.remote.SosSyncPacketDto
import com.meshlink.app.data.remote.StatusChainStepDto
import com.meshlink.app.data.security.AdminSessionStore
import com.meshlink.app.data.security.PersistedAdminSession
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.HttpException
import retrofit2.Response
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AdminDashboardViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var sosDao: SosPacketDao
    private lateinit var backendService: MeshBackendService

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        sosDao = mockk(relaxed = true)
        backendService = mockk(relaxed = true)
    }

    private var viewModelStore = ViewModelStore()

    private fun createManagedViewModel(): AdminDashboardViewModel {
        viewModelStore.clear()
        viewModelStore = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                AdminDashboardViewModel(sosDao, backendService) as T
        }
        return ViewModelProvider(viewModelStore, factory)[AdminDashboardViewModel::class.java]
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun `exposes local Room SOS packets with mesh relay provenance when offline`() = runTest(testDispatcher) {
        val localPacket = SosPacketEntity(
            uuid = "sos-local-1",
            senderId = "node-a",
            senderName = "Scout A",
            emergencyType = "MEDICAL",
            severity = 8,
            message = "Need stretcher",
            timestamp = 1726815000L,
            hopCount = 2,
            status = "ACKNOWLEDGED",
            cloudSynced = false
        )
        every { sosDao.getAll() } returns flowOf(listOf(localPacket))
        every { sosDao.getPendingCloudSyncCountFlow() } returns flowOf(1)

        val vm = createManagedViewModel()
        val collectJob = launch { vm.incidents.collect() }
        advanceUntilIdle()

        val list = vm.incidents.value
        assertEquals(1, list.size)
        assertEquals("MESH_RELAY", list[0].originChannel)

        vm.toggleStatusChain("sos-local-1")
        val chain = vm.uiState.value.statusChains["sos-local-1"]
        assertNotNull(chain)
        assertTrue(chain!!.steps.first { it.key == "MESH_ACK" }.completed)
        collectJob.cancel()
    }

    @Test
    fun `signInAndLoad fetches health, incidents, responders and assigns responder`() = runTest(testDispatcher) {
        every { sosDao.getAll() } returns flowOf(emptyList())
        every { sosDao.getPendingCloudSyncCountFlow() } returns flowOf(0)
        coEvery { backendService.loginOperator(any()) } returns AdminLoginResponse(
            token = "jwt.tok.sig",
            role = "commander",
            username = "operator"
        )
        coEvery { backendService.getAdminHealth(any()) } returns AdminHealthDto(
            backend_status = "ok",
            database_status = "ok",
            websocket_subscribers = 2,
            outbox_queue_size = 0
        )
        coEvery { backendService.getSosIncidents(any()) } returns listOf(
            SosSyncPacketDto(
                uuid = "sos-cloud-1",
                senderId = "node-b",
                senderName = "Hiker B",
                emergencyType = "FIRE",
                severity = 9,
                latitude = 37.77,
                longitude = -122.41,
                gpsFixAvailable = true,
                message = "Brush fire near trail",
                timestamp = 1726816000L,
                status = "REPORTED",
                hopCount = 1,
                originChannel = "MESH_RELAY",
                gatewayDeviceId = "gw-9"
            )
        )
        coEvery { backendService.getResponders(any()) } returns listOf(
            ResponderDto(id = "resp-1", callsign = "SAR-1", responder_type = "SAR", availability = "AVAILABLE")
        )
        coEvery { backendService.assignResponder("sos-cloud-1", any(), any()) } returns DispatchAssignmentResponse(
            id = "asgn-1",
            incident_id = "sos-cloud-1",
            responder_id = "resp-1",
            status = "DISPATCHED"
        )
        coEvery { backendService.getIncidentStatusChain("sos-cloud-1", any()) } returns IncidentStatusChainDto(
            incident_id = "sos-cloud-1",
            status = "DISPATCHED",
            steps = listOf(StatusChainStepDto("DISPATCHED", "Dispatched", completed = true, timestamp = 1726816100L))
        )

        val vm = createManagedViewModel()
        val collectJob = launch { vm.incidents.collect() }

        vm.signInAndLoad("operator", "op_token_valid_1")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isAuthenticated)
        assertEquals("ok", vm.uiState.value.health?.database_status)
        assertEquals(1, vm.incidents.value.size)
        assertEquals("gw-9", vm.incidents.value[0].gatewayDeviceId)

        vm.assignResponder("sos-cloud-1", "resp-1")
        advanceUntilIdle()

        coVerify { backendService.assignResponder("sos-cloud-1", any(), "Bearer jwt.tok.sig") }
        collectJob.cancel()
    }

    @Test
    fun `formats raw JSON SOS payloads, supports reassign and close, and clears session on 401`() = runTest(testDispatcher) {
        val rawJsonPacket = SosPacketEntity(
            uuid = "sos-json-1",
            senderId = "node-c",
            senderName = "Scout C",
            emergencyType = "MEDICAL",
            severity = 5,
            message = """{"uuid":"sos-json-1","emergencyType":"MEDICAL","severity":5,"message":"Trapped near bridge"}""",
            timestamp = 1726815000L,
            hopCount = 0,
            status = "DISPATCHED",
            cloudSynced = true
        )
        every { sosDao.getAll() } returns flowOf(listOf(rawJsonPacket))
        every { sosDao.getPendingCloudSyncCountFlow() } returns flowOf(0)
        coEvery { backendService.loginOperator(any()) } returns AdminLoginResponse("jwt.admin", "commander", "op")
        coEvery { backendService.getAdminHealth(any()) } returns AdminHealthDto("ok", "ok", 1, 0)
        coEvery { backendService.getSosIncidents(any()) } returns emptyList()
        coEvery { backendService.getResponders(any()) } returns emptyList()
        coEvery { backendService.reassignIncident("sos-json-1", any(), any()) } returns DispatchAssignmentResponse(
            id = "asgn-2", incident_id = "sos-json-1", responder_id = "resp-2", status = "DISPATCHED"
        )
        coEvery { backendService.closeIncident("sos-json-1", any(), any()) } returns AdminActionResponse(
            id = "sos-json-1", status = "CLOSED"
        )

        val vm = createManagedViewModel()
        val collectJob = launch { vm.incidents.collect() }
        advanceUntilIdle()

        val renderedMsg = vm.incidents.value.first().message
        assertTrue("Expected formatted message, got: $renderedMsg", !renderedMsg.startsWith("{"))
        assertTrue(renderedMsg.contains("Trapped near bridge"))

        vm.signInAndLoad("op", "pass")
        advanceUntilIdle()
        vm.reassignResponder("sos-json-1", "resp-2")
        advanceUntilIdle()
        coVerify { backendService.reassignIncident("sos-json-1", any(), "Bearer jwt.admin") }

        vm.closeIncident("sos-json-1", "Rescued safely")
        advanceUntilIdle()
        coVerify { backendService.closeIncident("sos-json-1", any(), "Bearer jwt.admin") }

        // Simulate expired token 401 -> must clear authentication state cleanly
        coEvery { backendService.getAdminHealth(any()) } throws HttpException(
            Response.error<Any>(401, "Unauthorized".toResponseBody("text/plain".toMediaType()))
        )
        vm.refreshCloudData()
        advanceUntilIdle()
        assertTrue(!vm.uiState.value.isAuthenticated)
        collectJob.cancel()
    }

    @Test
    fun `supports device revoke, user CRUD, audit filter, map preview coords, and encrypted session unlock`() = runTest(testDispatcher) {
        val sessionStore = mockk<AdminSessionStore>(relaxed = true)
        every { sessionStore.readSession(any(), any()) } returns PersistedAdminSession(
            authHeader = "Bearer saved.jwt.tok",
            username = "chief",
            role = "operator",
            savedAtMs = 1_700_000_000_000L
        )
        every { sosDao.getAll() } returns flowOf(
            listOf(
                SosPacketEntity(
                    uuid = "sos-geo-1",
                    senderId = "node-geo",
                    senderName = "Peak Alpha",
                    emergencyType = "MEDICAL",
                    severity = 9,
                    latitude = 12.9716,
                    longitude = 77.5946,
                    message = "Location lock active",
                    timestamp = 1726815000L
                )
            )
        )
        every { sosDao.getPendingCloudSyncCountFlow() } returns flowOf(0)

        coEvery { backendService.getAdminHealth(any()) } returns AdminHealthDto("ok", "ok", 2, 0)
        coEvery { backendService.getSosIncidents(any()) } returns emptyList()
        coEvery { backendService.getResponders(any()) } returns emptyList()
        coEvery { backendService.listDevices(any()) } returns listOf(
            DeviceSummaryDto(id = "d1", device_id = "dev-alpha", role = "gateway", status = "ACTIVE")
        )
        coEvery { backendService.listAdminUsers(any()) } returns listOf(
            AdminUserDto(id = 1, username = "chief", role = "operator", is_active = true)
        )
        coEvery { backendService.listAuditLogs(any(), any(), any(), any()) } returns listOf(
            AuditLogDto(id = 7, event_type = "DEVICE_REVOKED", actor_id = "chief", target_type = "device", target_id = "dev-alpha")
        )
        coEvery { backendService.updateDeviceStatus("dev-alpha", any(), any()) } returns
            DeviceSummaryDto(id = "d1", device_id = "dev-alpha", role = "gateway", status = "REVOKED")
        coEvery { backendService.createAdminUser(any(), any()) } returns
            AdminUserDto(id = 2, username = "dispatch1", role = "dispatcher", is_active = true)
        coEvery { backendService.updateAdminUser(2, any(), any()) } returns
            AdminUserDto(id = 2, username = "dispatch1", role = "commander", is_active = false)

        val vm = AdminDashboardViewModel(sosDao, backendService, sessionStore)
        val collectJob = launch { vm.incidents.collect() }
        advanceUntilIdle()

        assertTrue(vm.uiState.value.hasSavedSession)
        assertEquals(12.9716, vm.incidents.value.first().latitude ?: 0.0, 0.0001)
        assertEquals(77.5946, vm.incidents.value.first().longitude ?: 0.0, 0.0001)

        vm.unlockSavedSession()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isAuthenticated)
        assertEquals("dev-alpha", vm.uiState.value.devices.first().device_id)
        assertEquals("chief", vm.uiState.value.users.first().username)
        assertEquals("DEVICE_REVOKED", vm.uiState.value.auditLogs.first().event_type)

        vm.updateDeviceStatus("dev-alpha", "REVOKED")
        advanceUntilIdle()
        coVerify { backendService.updateDeviceStatus("dev-alpha", match { it.status == "REVOKED" }, "Bearer saved.jwt.tok") }

        vm.createUser("dispatch1", null, "Secret123!", "dispatcher")
        advanceUntilIdle()
        coVerify { backendService.createAdminUser(match { it.username == "dispatch1" && it.role == "dispatcher" }, "Bearer saved.jwt.tok") }

        vm.updateUser(2, role = "commander", isActive = false)
        advanceUntilIdle()
        coVerify { backendService.updateAdminUser(2, match { it.role == "commander" && it.is_active == false }, "Bearer saved.jwt.tok") }

        vm.loadAuditLogs("SOS_RECEIVED")
        advanceUntilIdle()
        coVerify { backendService.listAuditLogs("Bearer saved.jwt.tok", eventType = "SOS_RECEIVED", limit = 50) }

        vm.signOut()
        verify(exactly = 1) { sessionStore.clear() }
        collectJob.cancel()
    }
}
