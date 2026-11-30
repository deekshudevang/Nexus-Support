package com.meshlink.app.ui.map

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.DomainLink
import com.meshlink.app.domain.model.KnownDevice
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.LocationSyncManager
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.PendingMessageRepository
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.domain.repository.UserProfileManager
import com.meshlink.app.map.DownloadState
import com.meshlink.app.map.MapDataManager
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MeshMapViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val nearbyRepository: NearbyRepository = mockk(relaxed = true)
    private val deviceRepository: DeviceRepository = mockk(relaxed = true)
    private val pendingMessageRepository: PendingMessageRepository = mockk(relaxed = true)
    private val userProfileManager: UserProfileManager = mockk(relaxed = true)
    private val mapDataManager: MapDataManager = mockk(relaxed = true)
    private val settingsRepository: SettingsRepository = mockk(relaxed = true)
    private val locationSyncManager: LocationSyncManager = mockk(relaxed = true)
    private val context: Context = mockk(relaxed = true)

    private val connectionStates = MutableStateFlow<Map<String, ConnectionState>>(emptyMap())
    private val graphFlow = MutableStateFlow<Map<String, Map<String, DomainLink>>>(emptyMap())
    private val devicesFlow = MutableStateFlow<List<KnownDevice>>(emptyList())

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { nearbyRepository.connectionStates } returns connectionStates
        every { nearbyRepository.graphFlow } returns graphFlow
        every { deviceRepository.getAllDevices() } returns devicesFlow
        every { pendingMessageRepository.getPendingCountFlow() } returns flowOf(0)
        every { userProfileManager.getDisplayName() } returns "Responder-0"
        every { mapDataManager.regionsFlow } returns flowOf(emptyList())
        every { mapDataManager.downloadStates } returns MutableStateFlow<Map<String, DownloadState>>(emptyMap())
        every { nearbyRepository.peerDeviceIdForEndpoint("ep-1") } returns "peer-1"
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        Dispatchers.resetMain()
    }

    private var viewModelStore = ViewModelStore()

    private fun createManagedViewModel(): MeshMapViewModel {
        viewModelStore.clear()
        viewModelStore = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                return MeshMapViewModel(
                    nearbyRepository = nearbyRepository,
                    deviceRepository = deviceRepository,
                    pendingMessageRepository = pendingMessageRepository,
                    userProfileManager = userProfileManager,
                    mapDataManager = mapDataManager,
                    settingsRepository = settingsRepository,
                    locationSyncManager = locationSyncManager,
                    context = context
                ) as T
            }
        }
        return ViewModelProvider(viewModelStore, factory)[MeshMapViewModel::class.java]
    }

    @Test
    fun `uiState reactively updates peer coordinates when known devices change and filters by hopLimit`() = runTest(dispatcher) {
        val viewModel = createManagedViewModel()

        val collector = backgroundScope.launch { viewModel.uiState.collect {} }

        connectionStates.value = mapOf("ep-1" to ConnectionState.AUTHENTICATED)
        graphFlow.value = mapOf(
            "ME" to mapOf("peer-1" to DomainLink("ME", "peer-1", battery = 88)),
            "peer-1" to mapOf("peer-2" to DomainLink("peer-1", "peer-2", battery = 74)),
            "peer-2" to mapOf("peer-3" to DomainLink("peer-2", "peer-3", battery = 62))
        )
        devicesFlow.value = listOf(
            KnownDevice("peer-1", "Alice", byteArrayOf(1), 1000L, lastLatitude = null, lastLongitude = null),
            KnownDevice("peer-2", "Bob", byteArrayOf(2), 1000L, lastLatitude = 12.9720, lastLongitude = 77.5950),
            KnownDevice("peer-3", "Carol", byteArrayOf(3), 1000L, lastLatitude = 12.9730, lastLongitude = 77.5960)
        )
        advanceUntilIdle()

        var state = viewModel.uiState.first { it.nodes.size == 3 }
        assertEquals(1, state.nodes.first { it.id == "peer-1" }.hopCount)
        assertEquals(2, state.nodes.first { it.id == "peer-2" }.hopCount)
        assertEquals(3, state.nodes.first { it.id == "peer-3" }.hopCount)

        // Device location arrives later via LocationSyncManager -> UI updates automatically
        devicesFlow.value = devicesFlow.value.map {
            if (it.deviceId == "peer-1") it.copy(lastLatitude = 12.9716, lastLongitude = 77.5946) else it
        }
        advanceUntilIdle()
        state = viewModel.uiState.value
        assertEquals(12.9716, state.nodes.first { it.id == "peer-1" }.latitude!!, 0.0001)

        // Setting hopLimit = 2 filters out 3-hop peer-3 cleanly
        viewModel.setHopLimit(2)
        advanceUntilIdle()
        state = viewModel.uiState.value
        assertEquals(listOf("peer-1", "peer-2"), state.nodes.map { it.id }.sorted())
        assertTrue(state.edges.none { it.targetId == "peer-3" || it.sourceId == "peer-3" })

        collector.cancel()
        testScheduler.advanceTimeBy(6_000L)
        advanceUntilIdle()
    }

    @Test
    fun `onMyLocationUpdated broadcasts local GPS via LocationSyncManager`() = runTest(dispatcher) {
        val viewModel = createManagedViewModel()

        viewModel.onMyLocationUpdated(12.9716, 77.5946, 8f)
        advanceUntilIdle()

        coVerify(exactly = 1) { locationSyncManager.broadcastLocation(12.9716, 77.5946, 8f) }
    }
}
