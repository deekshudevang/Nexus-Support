package com.meshlink.app.map

import android.content.Context
import android.location.Location
import androidx.work.Data
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.ProgressUpdater
import androidx.work.WorkerParameters
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import com.meshlink.app.data.remote.MapsHealthDto
import com.meshlink.app.data.remote.MeshBackendService
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.location.LocationTracker
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineMapSyncWorkerTest {

    private lateinit var context: Context
    private val workerParams: WorkerParameters = mockk(relaxed = true)
    private val mapDataManager: MapDataManager = mockk(relaxed = true)
    private val settingsRepository: SettingsRepository = mockk(relaxed = true)
    private val locationTracker: LocationTracker = mockk(relaxed = true)
    private val backendService: MeshBackendService = mockk(relaxed = true)

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        val immediateFuture = object : ListenableFuture<Void> {
            override fun cancel(mayInterruptIfRunning: Boolean) = false
            override fun isCancelled() = false
            override fun isDone() = true
            override fun get(): Void? = null
            override fun get(timeout: Long, unit: TimeUnit): Void? = null
            override fun addListener(listener: Runnable, executor: Executor) {
                executor.execute(listener)
            }
        }
        val fgUpdater = ForegroundUpdater { _, _, _ -> immediateFuture }
        val progUpdater = ProgressUpdater { _, _, _ -> immediateFuture }
        every { workerParams.inputData } returns Data.EMPTY
        every { workerParams.foregroundUpdater } returns fgUpdater
        every { workerParams.progressUpdater } returns progUpdater
        every { workerParams.taskExecutor } returns mockk(relaxed = true) {
            every { serialTaskExecutor } returns mockk(relaxed = true)
            every { mainThreadExecutor } returns Executor { it.run() }
        }
        every { settingsRepository.autoDownloadOfflineMaps } returns flowOf(true)
        every { settingsRepository.offlineMapWifiOnly } returns flowOf(false)
        every { settingsRepository.offlineMapRadiusKm } returns flowOf(20)
        every { settingsRepository.getEffectiveGatewayKey() } returns "meshlink_gw_dev_secret"
        every { mapDataManager.availableRegions } returns listOf(
            MapRegion("southern-zone", "India - Southern Zone", "https://example.invalid/southern.map", 1024L)
        )
        coEvery { mapDataManager.getReadyRegionRecords() } returns emptyList()
        every { mapDataManager.getAvailableOfflineMaps() } returns emptyList()
        coEvery { backendService.getMapsHealth(any()) } returns MapsHealthDto(
            country = "india",
            data_version = "india-2026-11",
            ready = 1
        )
    }

    @Test
    fun `doWork skips cleanly when auto download is disabled and trigger is not manual`() = runTest {
        every { settingsRepository.autoDownloadOfflineMaps } returns flowOf(false)
        val worker = OfflineMapSyncWorker(context, workerParams, mapDataManager, settingsRepository, locationTracker, backendService)

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        coVerify(exactly = 0) { mapDataManager.downloadCellRegionForLocation(any(), any(), any(), any()) }
    }

    @Test
    fun `doWork completes without blocking when GPS fix is unavailable`() = runTest {
        coEvery { locationTracker.getCurrentLocation(any()) } returns null
        val worker = OfflineMapSyncWorker(context, workerParams, mapDataManager, settingsRepository, locationTracker, backendService)

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        coVerify(exactly = 0) { mapDataManager.downloadCellRegionForLocation(any(), any(), any(), any()) }
    }

    @Test
    fun `doWork falls back to India regional zone when cell backend fails and no offline map exists`() = runTest {
        val loc = mockk<Location> {
            every { latitude } returns 12.9716
            every { longitude } returns 77.5946
        }
        coEvery { locationTracker.getCurrentLocation(any()) } returns loc
        coEvery { mapDataManager.downloadCellRegionForLocation(12.9716, 77.5946, 20, any()) } returns false
        coEvery { mapDataManager.downloadRegionalMap("southern-zone", any()) } returns true

        val worker = OfflineMapSyncWorker(context, workerParams, mapDataManager, settingsRepository, locationTracker, backendService)
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        coVerify(exactly = 1) { mapDataManager.deleteRegion("cell_162_969_r20") }
        coVerify(exactly = 1) { mapDataManager.downloadRegionalMap("southern-zone", any()) }
    }

    @Test
    fun `doWork cleans transient cell error and succeeds when fallback zone is already downloaded`() = runTest {
        val loc = mockk<Location> {
            every { latitude } returns 12.9716
            every { longitude } returns 77.5946
        }
        coEvery { locationTracker.getCurrentLocation(any()) } returns loc
        coEvery { mapDataManager.downloadCellRegionForLocation(12.9716, 77.5946, 20, any()) } returns false
        every { mapDataManager.isDownloaded("southern-zone") } returns true

        val worker = OfflineMapSyncWorker(context, workerParams, mapDataManager, settingsRepository, locationTracker, backendService)
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        coVerify(exactly = 1) { mapDataManager.deleteRegion("cell_162_969_r20") }
        coVerify(exactly = 0) { mapDataManager.downloadRegionalMap(any(), any()) }
    }

    @Test
    fun `doWork returns failure on manual trigger when both cell and zone fallback fail`() = runTest {
        every { workerParams.inputData } returns Data.Builder()
            .putBoolean(OfflineMapSyncWorker.KEY_MANUAL_TRIGGER, true)
            .putBoolean(OfflineMapSyncWorker.KEY_ALLOW_METERED, true)
            .putDouble(OfflineMapSyncWorker.KEY_LAT, 12.9716)
            .putDouble(OfflineMapSyncWorker.KEY_LON, 77.5946)
            .putInt(OfflineMapSyncWorker.KEY_RADIUS_KM, 20)
            .build()
        coEvery { mapDataManager.downloadCellRegionForLocation(any(), any(), any(), any()) } returns false
        coEvery { mapDataManager.downloadRegionalMap(any(), any()) } returns false

        val worker = OfflineMapSyncWorker(context, workerParams, mapDataManager, settingsRepository, locationTracker, backendService)
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.failure(), result)
    }
}
