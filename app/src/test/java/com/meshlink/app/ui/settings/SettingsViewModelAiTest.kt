package com.meshlink.app.ui.settings

import android.net.Uri
import com.meshlink.app.ai.domain.ModelAssetManager
import com.meshlink.app.ai.domain.OfflineAiCoordinator
import com.meshlink.app.ai.model.AiCapabilityState
import com.meshlink.app.ai.model.AiError
import com.meshlink.app.ai.model.AiResult
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.location.LocationTracker
import com.meshlink.app.mesh.battery.AdaptiveScanController
import com.meshlink.app.mesh.battery.BatteryMonitor
import com.meshlink.app.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelAiTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val testDispatcher get() = mainDispatcherRule.testDispatcher

    private val mockNearbyRepository: NearbyRepository = mockk(relaxed = true)
    private val mockLocationTracker: LocationTracker = mockk(relaxed = true)
    private val mockCoordinator: OfflineAiCoordinator = mockk(relaxed = true)
    private val mockAssetManager: ModelAssetManager = mockk(relaxed = true)
    private val mockSettingsRepository: SettingsRepository = mockk(relaxed = true)
    private val mockAdaptiveScanController: AdaptiveScanController = mockk(relaxed = true)
    private val mockBatteryMonitor: BatteryMonitor = mockk(relaxed = true)

    private val coordinatorState = MutableStateFlow(AiCapabilityState.READY)
    private val isAiEnabled = MutableStateFlow(true)

    @Before
    fun setUp() {
        every { mockCoordinator.state } returns coordinatorState
        every { mockCoordinator.isAiEnabled } returns isAiEnabled
        coEvery { mockCoordinator.initialize() } returns AiCapabilityState.READY
        coEvery { mockAssetManager.activateStagedModel() } returns AiResult.Success(File("gemma.bin"))
        every { mockSettingsRepository.useNearby } returns MutableStateFlow(true)
        every { mockSettingsRepository.useMeshtastic } returns MutableStateFlow(false)
        every { mockSettingsRepository.batteryOptimization } returns MutableStateFlow(true)
        every { mockSettingsRepository.crashReportingOptIn } returns MutableStateFlow(false)
        every { mockBatteryMonitor.getBatteryLevel() } returns 100
    }

    @After
    fun tearDown() {
        mainDispatcherRule.clearViewModels()
    }

    private fun createViewModel(): SettingsViewModel {
        return mainDispatcherRule.track {
            SettingsViewModel(
                nearbyRepository = mockNearbyRepository,
                locationTracker = mockLocationTracker,
                aiCoordinator = mockCoordinator,
                modelAssetManager = mockAssetManager,
                settingsRepository = mockSettingsRepository,
                adaptiveScanController = mockAdaptiveScanController,
                batteryMonitor = mockBatteryMonitor,
                backendService = mockk(relaxed = true),
                sosPacketDao = mockk(relaxed = true),
                context = mockk(relaxed = true)
            )
        }
    }

    @Test
    fun toggleAiEnabled_whenTrue_callsEnableAi() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.toggleAiEnabled(true)
        advanceUntilIdle()

        coVerify { mockCoordinator.enableAi() }
    }

    @Test
    fun toggleAiEnabled_whenFalse_callsKillSwitch() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.toggleAiEnabled(false)
        advanceUntilIdle()

        coVerify { mockCoordinator.triggerKillSwitch() }
    }

    @Test
    fun triggerAiKillSwitch_triggersCoordinatorKillSwitch() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.triggerAiKillSwitch()
        advanceUntilIdle()

        coVerify { mockCoordinator.triggerKillSwitch() }
    }

    @Test
    fun clearAiData_triggersKillSwitchDeletesModelAndUpdatesStatus() = runTest(testDispatcher) {
        val vm = createViewModel()
        coEvery { mockAssetManager.deleteInstalledModel() } returns AiResult.Success(Unit)

        vm.clearAiData()
        advanceUntilIdle()

        coVerify { mockCoordinator.triggerKillSwitch() }
        coVerify { mockAssetManager.deleteInstalledModel() }
        assertEquals("AI model and local cache cleared", vm.importStatus.value)
    }

    @Test
    fun importModel_withPinnedSha256_verifiesAndInitializesDirectly() = runTest(testDispatcher) {
        val vm = createViewModel()
        val mockUri: Uri = mockk()
        val targetFile = File("gemma.bin")
        val pinnedHash = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

        coEvery { mockAssetManager.importModelFromUri(mockUri, pinnedHash) } returns AiResult.Success(targetFile)

        vm.importModel(mockUri, expectedSha256 = pinnedHash)
        advanceUntilIdle()

        coVerify { mockCoordinator.initialize() }
        assertNull(vm.pendingHashConfirmation.value)
        assertTrue(vm.importStatus.value!!.contains("Ready: gemma.bin"))
    }

    @Test
    fun importModel_withoutPinnedSha256_requestsConfirmation_thenConfirmsAndInitializes() = runTest(testDispatcher) {
        val vm = createViewModel()
        val mockUri: Uri = mockk()
        val targetFile = File("gemma.bin")
        val computedHash = "abc123computedhash"

        coEvery { mockAssetManager.importModelFromUri(mockUri, "") } returns AiResult.Success(targetFile)
        coEvery { mockAssetManager.computeSha256(targetFile) } returns computedHash
        coEvery { mockAssetManager.confirmModelHash(computedHash) } returns Unit

        vm.importModel(mockUri, expectedSha256 = "")
        advanceUntilIdle()

        // Confirmation dialog state is populated
        assertEquals(computedHash, vm.pendingHashConfirmation.value)
        assertTrue(vm.importStatus.value!!.contains("Awaiting confirmation"))

        // User confirms dialog
        vm.confirmPendingModelHash()
        advanceUntilIdle()

        coVerify { mockAssetManager.confirmModelHash(computedHash) }
        coVerify { mockCoordinator.initialize() }
        assertNull(vm.pendingHashConfirmation.value)
        assertTrue(vm.importStatus.value!!.contains("Ready: on-device model active"))
    }

    @Test
    fun cancelPendingModelHash_discardsStagedModelAndClearsPending() = runTest(testDispatcher) {
        val vm = createViewModel()
        val mockUri: Uri = mockk()
        val targetFile = File("gemma.bin")
        val computedHash = "abc123computedhash"

        coEvery { mockAssetManager.importModelFromUri(mockUri, "") } returns AiResult.Success(targetFile)
        coEvery { mockAssetManager.computeSha256(targetFile) } returns computedHash
        coEvery { mockAssetManager.discardStagedModel() } returns AiResult.Success(Unit)

        vm.importModel(mockUri)
        advanceUntilIdle()

        assertNotNull(vm.pendingHashConfirmation.value)

        vm.cancelPendingModelHash()
        advanceUntilIdle()

        assertNull(vm.pendingHashConfirmation.value)
        coVerify { mockAssetManager.discardStagedModel() }
        coVerify(exactly = 0) { mockAssetManager.deleteInstalledModel() }
        assertEquals("Model import cancelled", vm.importStatus.value)
    }

    @Test
    fun importModel_onFailure_updatesStatusWithError() = runTest(testDispatcher) {
        val vm = createViewModel()
        val mockUri: Uri = mockk()
        coEvery { mockAssetManager.importModelFromUri(mockUri, any()) } returns AiResult.Failure(AiError.ModelCorrupt("Hash mismatch"))

        vm.importModel(mockUri)
        advanceUntilIdle()

        assertTrue(vm.importStatus.value!!.contains("Import failed"))
    }

    @Test
    fun rollbackModel_whenSuccessful_updatesStatusAndRefreshesState() = runTest(testDispatcher) {
        val vm = createViewModel()
        coEvery { mockCoordinator.rollbackModel() } returns AiResult.Success(Unit)

        vm.rollbackModel()
        advanceUntilIdle()

        coVerify { mockCoordinator.rollbackModel() }
        assertTrue(vm.importStatus.value!!.contains("Rollback successful"))
    }
}
