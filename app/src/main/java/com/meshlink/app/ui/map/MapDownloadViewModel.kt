package com.meshlink.app.ui.map

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.meshlink.app.data.local.entity.OfflineMapRegionEntity
import com.meshlink.app.domain.map.MapGridSnapper
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.location.LocationTracker
import com.meshlink.app.map.DownloadState
import com.meshlink.app.map.MapDataManager
import com.meshlink.app.map.MapRegion
import com.meshlink.app.map.OfflineMapSyncWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class MeteredDownloadPrompt(
    val latitude: Double?,
    val longitude: Double?,
    val radiusKm: Int,
    val estimatedMb: Int,
    val fallbackRegion: MapRegion? = null
)

@HiltViewModel
class MapDownloadViewModel @Inject constructor(
    private val mapDataManager: MapDataManager,
    private val settingsRepository: SettingsRepository,
    private val locationTracker: LocationTracker,
    @ApplicationContext private val context: Context
) : ViewModel() {

    val availableRegions: List<MapRegion> = mapDataManager.availableRegions

    val regions: StateFlow<List<OfflineMapRegionEntity>> = mapDataManager.regionsFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val downloadStates: StateFlow<Map<String, DownloadState>> = mapDataManager.downloadStates
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyMap()
        )

    val autoDownloadEnabled: StateFlow<Boolean> = settingsRepository.autoDownloadOfflineMaps
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val wifiOnly: StateFlow<Boolean> = settingsRepository.offlineMapWifiOnly
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val radiusKm: StateFlow<Int> = settingsRepository.offlineMapRadiusKm
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), MapGridSnapper.DEFAULT_RADIUS_KM)

    val cacheMaxMb: StateFlow<Int> = settingsRepository.offlineMapCacheMaxMb
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 512)

    val estimatedSizeMb: StateFlow<Int> = radiusKm
        .map { MapGridSnapper.estimatedSizeMb(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), MapGridSnapper.estimatedSizeMb(MapGridSnapper.DEFAULT_RADIUS_KM))

    private val _storageUsedBytes = MutableStateFlow(0L)
    val storageUsedBytes: StateFlow<Long> = _storageUsedBytes.asStateFlow()

    private val _availableStorageBytes = MutableStateFlow(0L)
    val availableStorageBytes: StateFlow<Long> = _availableStorageBytes.asStateFlow()

    private val _customCenter = MutableStateFlow<Pair<Double, Double>?>(null)
    val customCenter: StateFlow<Pair<Double, Double>?> = _customCenter.asStateFlow()

    private val _pendingMeteredPrompt = MutableStateFlow<MeteredDownloadPrompt?>(null)
    val pendingMeteredPrompt: StateFlow<MeteredDownloadPrompt?> = _pendingMeteredPrompt.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    init {
        refreshStorageStats()
    }

    fun refreshStorageStats() {
        viewModelScope.launch {
            val (used, avail) = withContext(Dispatchers.IO) {
                mapDataManager.totalOfflineStorageBytes() to mapDataManager.availableStorageBytes()
            }
            _storageUsedBytes.value = used
            _availableStorageBytes.value = avail
        }
    }

    fun isDownloaded(regionId: String): Boolean = mapDataManager.isDownloaded(regionId)

    fun setAutoDownload(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoDownloadOfflineMaps(enabled) }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setOfflineMapWifiOnly(enabled) }
    }

    fun setRadiusKm(km: Int) {
        val clamped = MapGridSnapper.clampRadiusKm(km)
        viewModelScope.launch { settingsRepository.setOfflineMapRadiusKm(clamped) }
    }

    fun setCustomCenter(lat: Double?, lon: Double?) {
        _customCenter.value = if (lat != null && lon != null) {
            MapGridSnapper.clampLat(lat) to MapGridSnapper.clampLon(lon)
        } else {
            null
        }
        _statusMessage.value = null
    }

    fun dismissStatusMessage() {
        _statusMessage.value = null
    }

    fun downloadMyArea(overrideMetered: Boolean = false) {
        viewModelScope.launch {
            _statusMessage.value = null
            val r = MapGridSnapper.clampRadiusKm(radiusKm.value)
            val estMb = MapGridSnapper.estimatedSizeMb(r)

            val center = _customCenter.value ?: run {
                val loc = locationTracker.getCurrentLocation(timeoutMs = 5000L)
                if (loc != null) loc.latitude to loc.longitude else null
            }

            if (center == null) {
                _statusMessage.value = "No GPS fix yet. Enable location or choose a center on the map."
                return@launch
            }

            if (wifiOnly.value && !overrideMetered && isMeteredConnection(context)) {
                _pendingMeteredPrompt.value = MeteredDownloadPrompt(
                    latitude = center.first,
                    longitude = center.second,
                    radiusKm = r,
                    estimatedMb = estMb
                )
                return@launch
            }

            launchCellDownload(center.first, center.second, r, allowMetered = true)
        }
    }

    fun startDownload(region: MapRegion, overrideMetered: Boolean = false) {
        viewModelScope.launch {
            val estMb = ((region.sizeBytes / (1024 * 1024)).toInt()).coerceAtLeast(1)
            if (wifiOnly.value && !overrideMetered && isMeteredConnection(context)) {
                _pendingMeteredPrompt.value = MeteredDownloadPrompt(
                    latitude = null,
                    longitude = null,
                    radiusKm = 30,
                    estimatedMb = estMb,
                    fallbackRegion = region
                )
                return@launch
            }
            mapDataManager.downloadRegionalMap(region.id, region.downloadUrl)
            refreshStorageStats()
        }
    }

    fun confirmMeteredDownload() {
        val prompt = _pendingMeteredPrompt.value ?: return
        _pendingMeteredPrompt.value = null
        if (prompt.fallbackRegion != null) {
            startDownload(prompt.fallbackRegion, overrideMetered = true)
        } else if (prompt.latitude != null && prompt.longitude != null) {
            launchCellDownload(prompt.latitude, prompt.longitude, prompt.radiusKm, allowMetered = true)
        }
    }

    fun dismissMeteredDownload() {
        _pendingMeteredPrompt.value = null
    }

    fun pauseDownload(regionId: String) {
        mapDataManager.pauseDownload(regionId)
    }

    fun resumeRegion(region: OfflineMapRegionEntity) {
        val centerLat = (region.bboxMinLat + region.bboxMaxLat) / 2.0
        val centerLon = (region.bboxMinLon + region.bboxMaxLon) / 2.0
        launchCellDownload(centerLat, centerLon, region.radiusKm, allowMetered = !wifiOnly.value)
    }

    fun cancelDownload(regionId: String) {
        mapDataManager.cancelDownload(regionId)
        refreshStorageStats()
    }

    fun deleteRegion(regionId: String) {
        viewModelScope.launch {
            mapDataManager.deleteRegion(regionId)
            refreshStorageStats()
        }
    }

    private fun launchCellDownload(lat: Double, lon: Double, r: Int, allowMetered: Boolean) {
        val enqueuedWorker = runCatching {
            OfflineMapSyncWorker.enqueueOneTime(
                context = context,
                manualTrigger = true,
                allowMetered = allowMetered,
                wifiOnly = wifiOnly.value && !allowMetered,
                lat = lat,
                lon = lon,
                radiusKm = r
            )
            true
        }.getOrDefault(false)

        if (!enqueuedWorker) {
            viewModelScope.launch {
                val ok = mapDataManager.downloadCellRegionForLocation(lat, lon, r)
                if (!ok) {
                    val cellRegionId = MapGridSnapper.buildRegionId(MapGridSnapper.snapToCell(lat, lon), r)
                    val zoneId = MapGridSnapper.pickFallbackIndiaZoneId(lat, lon)
                    val region = mapDataManager.availableRegions.firstOrNull { it.id == zoneId }
                    if (mapDataManager.isDownloaded(zoneId)) {
                        mapDataManager.deleteRegion(cellRegionId)
                    } else if (region != null) {
                        mapDataManager.deleteRegion(cellRegionId)
                        _statusMessage.value = "Server OSM extract unseeded; downloading ${region.name} regional map instead."
                        val fallbackOk = mapDataManager.downloadRegionalMap(region.id, region.downloadUrl)
                        if (fallbackOk) {
                            _statusMessage.value = null
                        } else {
                            _statusMessage.value = "Regional fallback download (${region.name}) failed. Check internet & free space."
                        }
                    } else {
                        _statusMessage.value = "Area download unavailable right now. Check server URL or use fallback zone."
                    }
                }
                refreshStorageStats()
            }
        }
    }

    internal fun isMeteredConnection(ctx: Context): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}
