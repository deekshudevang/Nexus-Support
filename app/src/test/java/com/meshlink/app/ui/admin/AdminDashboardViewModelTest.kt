package com.meshlink.app.ui.admin

import com.meshlink.app.data.local.dao.SosPacketDao
import com.meshlink.app.data.local.entity.SosPacketEntity
import com.meshlink.app.data.remote.AdminHealthDto
import com.meshlink.app.data.remote.AdminLoginResponse
import com.meshlink.app.data.remote.DispatchAssignmentResponse
import com.meshlink.app.data.remote.IncidentStatusChainDto
import com.meshlink.app.data.remote.MeshBackendService
import com.meshlink.app.data.remote.ResponderDto
import com.meshlink.app.data.remote.SosSyncPacketDto
import com.meshlink.app.data.remote.StatusChainStepDto
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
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

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `exposes local Room SOS packets with mesh relay provenance when offline`() = runTest {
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

        val vm = AdminDashboardViewModel(sosDao, backendService)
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
    fun `signInAndLoad fetches health, incidents, responders and assigns responder`() = runTest {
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

        val vm = AdminDashboardViewModel(sosDao, backendService)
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
}
