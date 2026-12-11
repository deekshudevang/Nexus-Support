package com.meshlink.app.ui.map

import android.content.Context
import android.location.Location
import com.meshlink.app.domain.map.MapGridSnapper
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.location.LocationTracker
import com.meshlink.app.map.MapDataManager
import com.meshlink.app.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapDownloadViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val testScope get() = mainDispatcherRule.testScope
    private lateinit var context: Context
    private val mapDataManager: MapDataManager = mockk(relaxed = true)
    private val settingsRepository: SettingsRepository = mockk(relaxed = true)
    private val locationTracker: LocationTracker = mockk(relaxed = true)

    private val radiusFlow = MutableStateFlow(20)
    private val wifiOnlyFlow = MutableStateFlow(true)
    private val autoDownloadFlow = MutableStateFlow(true)

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        every { mapDataManager.regionsFlow } returns flowOf(emptyList())
        every { mapDataManager.downloadStates } returns MutableStateFlow(emptyMap())
        every { mapDataManager.availableRegions } returns emptyList()
        every { settingsRepository.autoDownloadOfflineMaps } returns autoDownloadFlow
        every { settingsRepository.offlineMapWifiOnly } returns wifiOnlyFlow
        every { settingsRepository.offlineMapRadiusKm } returns radiusFlow
        every { settingsRepository.offlineMapCacheMaxMb } returns flowOf(512)
    }

    @After
    fun teardown() {
        mainDispatcherRule.clearViewModels()
    }

    @Test
    fun `setRadiusKm clamps out of bounds inputs to 5_30 range`() = testScope.runTest {
        val vm = mainDispatcherRule.track { MapDownloadViewModel(mapDataManager, settingsRepository, locationTracker, context) }
        vm.setRadiusKm(99)
        advanceUntilIdle()
        coVerify { settingsRepository.setOfflineMapRadiusKm(MapGridSnapper.MAX_RADIUS_KM) }

        vm.setRadiusKm(1)
        advanceUntilIdle()
        coVerify { settingsRepository.setOfflineMapRadiusKm(MapGridSnapper.MIN_RADIUS_KM) }
    }

    @Test
    fun `downloadMyArea without GPS sets helpful error message instead of crashing`() = testScope.runTest {
        coEvery { locationTracker.getCurrentLocation(any()) } returns null
        val vm = mainDispatcherRule.track { MapDownloadViewModel(mapDataManager, settingsRepository, locationTracker, context) }

        vm.downloadMyArea()
        advanceUntilIdle()

        assertTrue(vm.statusMessage.value?.contains("No GPS fix") == true)
    }

    @Test
    fun `downloadMyArea on metered network sets confirmation prompt before downloading`() = testScope.runTest {
        val loc = mockk<Location> {
            every { latitude } returns 12.9716
            every { longitude } returns 77.5946
        }
        coEvery { locationTracker.getCurrentLocation(any()) } returns loc
        val vm = mainDispatcherRule.track(MapDownloadViewModel::class.java) {
            spyk(MapDownloadViewModel(mapDataManager, settingsRepository, locationTracker, context))
        }
        every { vm.isMeteredConnection(any()) } returns true

        vm.downloadMyArea(overrideMetered = false)
        advanceUntilIdle()

        val prompt = vm.pendingMeteredPrompt.value
        assertNotNull(prompt)
        assertEquals(20, prompt?.radiusKm)
        assertEquals(34, prompt?.estimatedMb)

        vm.dismissMeteredDownload()
        assertNull(vm.pendingMeteredPrompt.value)
    }

    @Test
    fun `deleteRegion delegates cleanup to MapDataManager`() = testScope.runTest {
        val vm = mainDispatcherRule.track { MapDownloadViewModel(mapDataManager, settingsRepository, locationTracker, context) }
        vm.deleteRegion("cell_162_969_r20")
        advanceUntilIdle()
        coVerify(exactly = 1) { mapDataManager.deleteRegion("cell_162_969_r20") }
    }
}
