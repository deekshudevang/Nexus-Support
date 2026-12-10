package com.meshlink.app.map

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.meshlink.app.data.remote.MeshBackendService
import com.meshlink.app.domain.map.MapBoundingBox
import com.meshlink.app.domain.map.MapGridSnapper
import com.meshlink.app.domain.model.PowerOperationMode
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.location.LocationTracker
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.concurrent.TimeUnit

@HiltWorker
class OfflineMapSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val mapDataManager: MapDataManager,
    private val settingsRepository: SettingsRepository,
    private val locationTracker: LocationTracker,
    private val backendService: MeshBackendService
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return createForegroundInfo("Preparing offline map region...")
    }

    override suspend fun doWork(): Result {
        val manualTrigger = inputData.getBoolean(KEY_MANUAL_TRIGGER, false)
        val allowMetered = inputData.getBoolean(KEY_ALLOW_METERED, false)
        val explicitLat = inputData.getDouble(KEY_LAT, Double.NaN).takeIf { !it.isNaN() }
        val explicitLon = inputData.getDouble(KEY_LON, Double.NaN).takeIf { !it.isNaN() }
        val explicitRadius = inputData.getInt(KEY_RADIUS_KM, -1)

        val autoEnabled = settingsRepository.autoDownloadOfflineMaps.first()
        if (!manualTrigger && !autoEnabled) {
            return Result.success()
        }
        if (!manualTrigger) {
            val powerMode = runCatching { settingsRepository.powerOperationMode.firstOrNull() }.getOrNull()
            if (powerMode == PowerOperationMode.SOS_ONLY) {
                Timber.i("OfflineMapSyncWorker: skipping background map sync in SOS-Only battery mode")
                return Result.success()
            }
        }

        val wifiOnly = settingsRepository.offlineMapWifiOnly.first()
        if (wifiOnly && !allowMetered && isMeteredConnection(applicationContext)) {
            Timber.i("OfflineMapSyncWorker: skipping download on metered mobile connection")
            return Result.retry()
        }

        val radiusKm = if (explicitRadius in MapGridSnapper.MIN_RADIUS_KM..MapGridSnapper.MAX_RADIUS_KM) {
            explicitRadius
        } else {
            settingsRepository.offlineMapRadiusKm.first()
        }

        // Resolve location (explicit center override -> live GPS/Fused -> last known)
        val (lat, lon) = if (explicitLat != null && explicitLon != null) {
            explicitLat to explicitLon
        } else {
            val fix = withTimeoutOrNull(8_000L) { locationTracker.getCurrentLocation() }
            if (fix != null) {
                fix.latitude to fix.longitude
            } else {
                Timber.i("OfflineMapSyncWorker: no GPS fix available for auto-download")
                return Result.success()
            }
        }

        // Check monthly latest data_version if backend reachable
        val latestVersion = runCatching {
            backendService.getMapsHealth(settingsRepository.getEffectiveGatewayKey()).data_version
        }.getOrNull()

        val readyTuples = mapDataManager.getReadyRegionRecords().map {
            Triple(
                it.id,
                MapBoundingBox(it.bboxMinLat, it.bboxMinLon, it.bboxMaxLat, it.bboxMaxLon),
                it.dataVersion
            )
        }

        if (!manualTrigger && !MapGridSnapper.shouldAutoDownloadForLocation(
                lat = lat,
                lon = lon,
                readyRegions = readyTuples,
                edgeThresholdKm = MapGridSnapper.DEFAULT_EDGE_TRIGGER_KM,
                latestVersion = latestVersion
            )
        ) {
            return Result.success()
        }

        runCatching {
            setForeground(createForegroundInfo("Downloading offline area (${radiusKm} km)..."))
        }

        // Fallback chain:
        // 1. Per-cell backend generator -> 2. Automatic India regional zone extract -> 3. Online/No-map UI
        val cellSuccess = mapDataManager.downloadCellRegionForLocation(lat, lon, radiusKm) { progress, down, total ->
            val pct = (progress * 100).toInt().coerceIn(0, 100)
            val mbDown = down / (1024 * 1024)
            val mbTot = (total / (1024 * 1024)).coerceAtLeast(1)
            setProgressAsync(Data.Builder().putInt("progress", pct).putLong("downloadedMb", mbDown).build())
            runCatching { setForegroundAsync(createForegroundInfo("Downloading offline map: $pct% ($mbDown / $mbTot MB)")) }
        }
        if (cellSuccess) {
            return Result.success()
        }

        val cellRegionId = MapGridSnapper.buildRegionId(MapGridSnapper.snapToCell(lat, lon), radiusKm)
        val zoneId = MapGridSnapper.pickFallbackIndiaZoneId(lat, lon)
        if (mapDataManager.isDownloaded(zoneId)) {
            mapDataManager.deleteRegion(cellRegionId)
            return Result.success()
        }
        if (mapDataManager.getAvailableOfflineMaps().isEmpty() || !mapDataManager.isDownloaded(zoneId)) {
            val region = mapDataManager.availableRegions.firstOrNull { it.id == zoneId }
            if (region != null) {
                Timber.i("OfflineMapSyncWorker: cell backend unavailable, attempting fallback zone ${region.id}")
                mapDataManager.deleteRegion(cellRegionId)
                runCatching { setForegroundAsync(createForegroundInfo("Downloading regional map: ${region.name}...")) }
                val fallbackOk = mapDataManager.downloadRegionalMap(region.id, region.downloadUrl)
                if (fallbackOk) return Result.success()
            }
        }
        return if (manualTrigger) Result.failure() else Result.retry()
    }

    private fun isMeteredConnection(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun createForegroundInfo(text: String): ForegroundInfo {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(NotificationManager::class.java)
            if (nm?.getNotificationChannel(CHANNEL_ID) == null) {
                nm?.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Offline Map Downloads", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Nexus Support Offline Maps")
            .setContentText(text)
            .setOngoing(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val UNIQUE_AUTO_WORK = "offline_map_auto_sync"
        const val UNIQUE_PERIODIC_REFRESH = "offline_map_monthly_refresh"
        const val CHANNEL_ID = "offline_maps_channel"
        const val NOTIFICATION_ID = 4207

        const val KEY_MANUAL_TRIGGER = "manual_trigger"
        const val KEY_ALLOW_METERED = "allow_metered"
        const val KEY_LAT = "lat"
        const val KEY_LON = "lon"
        const val KEY_RADIUS_KM = "radius_km"

        fun enqueueOneTime(
            context: Context,
            manualTrigger: Boolean,
            allowMetered: Boolean = false,
            wifiOnly: Boolean = true,
            lat: Double? = null,
            lon: Double? = null,
            radiusKm: Int? = null
        ) {
            val constraints = androidx.work.Constraints.Builder()
                .setRequiredNetworkType(
                    if (wifiOnly && !allowMetered) NetworkType.UNMETERED else NetworkType.CONNECTED
                )
                .setRequiresStorageNotLow(true)
                .build()

            val dataBuilder = Data.Builder()
                .putBoolean(KEY_MANUAL_TRIGGER, manualTrigger)
                .putBoolean(KEY_ALLOW_METERED, allowMetered)
            if (lat != null && lon != null) {
                dataBuilder.putDouble(KEY_LAT, lat)
                dataBuilder.putDouble(KEY_LON, lon)
            }
            if (radiusKm != null) {
                dataBuilder.putInt(KEY_RADIUS_KM, radiusKm)
            }

            val req = OneTimeWorkRequestBuilder<OfflineMapSyncWorker>()
                .setConstraints(constraints)
                .setInputData(dataBuilder.build())
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_AUTO_WORK,
                if (manualTrigger) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                req
            )
        }

        fun schedulePeriodicRefresh(
            context: Context,
            workManager: WorkManager = WorkManager.getInstance(context),
        ) {
            val constraints = androidx.work.Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresStorageNotLow(true)
                .build()
            val req = PeriodicWorkRequestBuilder<OfflineMapSyncWorker>(7, TimeUnit.DAYS)
                .setConstraints(constraints)
                .build()
            workManager.enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_REFRESH,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }
    }
}
