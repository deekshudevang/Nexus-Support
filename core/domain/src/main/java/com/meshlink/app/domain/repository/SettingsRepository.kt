package com.meshlink.app.domain.repository

import com.meshlink.app.domain.model.HardwareSosGesture
import com.meshlink.app.domain.model.PowerOperationMode
import com.meshlink.app.domain.model.SyncTelemetry
import com.meshlink.app.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow

/**
 * Repository interface for managing persisted application settings and backend connectivity config.
 */
interface SettingsRepository {
    val useNearby: Flow<Boolean>
    val useMeshtastic: Flow<Boolean>
    val batteryOptimization: Flow<Boolean>
    val crashReportingOptIn: Flow<Boolean>
    val themeMode: Flow<ThemeMode>
        get() = kotlinx.coroutines.flow.flowOf(ThemeMode.DARK)
    val autoDownloadOfflineMaps: Flow<Boolean>
        get() = kotlinx.coroutines.flow.flowOf(true)
    val offlineMapWifiOnly: Flow<Boolean>
        get() = kotlinx.coroutines.flow.flowOf(true)
    val offlineMapRadiusKm: Flow<Int>
        get() = kotlinx.coroutines.flow.flowOf(20)
    val offlineMapCacheMaxMb: Flow<Int>
        get() = kotlinx.coroutines.flow.flowOf(512)
    val hardwareSosGesture: Flow<HardwareSosGesture>
        get() = kotlinx.coroutines.flow.flowOf(HardwareSosGesture.TRIPLE_VOLUME_DOWN)
    val sosCancelWindowSec: Flow<Int>
        get() = kotlinx.coroutines.flow.flowOf(5)
    val powerOperationMode: Flow<PowerOperationMode>
        get() = kotlinx.coroutines.flow.flowOf(PowerOperationMode.BALANCED)

    val backendBaseUrl: Flow<String>
    val gatewayKey: Flow<String>
    val syncTelemetry: Flow<SyncTelemetry>

    fun getEffectiveBackendBaseUrl(): String
    fun getEffectiveGatewayKey(): String

    suspend fun setUseNearby(enabled: Boolean)
    suspend fun setUseMeshtastic(enabled: Boolean)
    suspend fun setBatteryOptimization(enabled: Boolean)
    suspend fun setCrashReportingOptIn(enabled: Boolean)
    suspend fun setThemeMode(mode: ThemeMode) {}
    suspend fun setAutoDownloadOfflineMaps(enabled: Boolean) {}
    suspend fun setOfflineMapWifiOnly(wifiOnly: Boolean) {}
    suspend fun setOfflineMapRadiusKm(radiusKm: Int) {}
    suspend fun setOfflineMapCacheMaxMb(maxMb: Int) {}
    suspend fun setHardwareSosGesture(gesture: HardwareSosGesture) {}
    suspend fun setSosCancelWindowSec(seconds: Int) {}
    suspend fun setPowerOperationMode(mode: PowerOperationMode) {}

    suspend fun setBackendBaseUrl(url: String)
    suspend fun setGatewayKey(key: String)
    suspend fun recordSyncResult(
        timestampMs: Long,
        success: Boolean,
        syncedCount: Int = 0,
        httpStatus: Int? = null,
        error: String? = null
    )
}
