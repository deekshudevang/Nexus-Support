package com.meshlink.app

import android.app.Application
import androidx.work.Configuration
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.meshlink.app.map.OfflineMapSyncWorker
import com.meshlink.app.sync.GatewaySyncWorker
import com.meshlink.app.worker.CloudSyncWorker
import com.meshlink.app.worker.MeshCleanupWorker
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.launch
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.osmdroid.mapsforge.MapsForgeTileSource
import timber.log.Timber
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@HiltAndroidApp
class MeshLinkApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: androidx.hilt.work.HiltWorkerFactory

    @Inject
    lateinit var aiCoordinator: dagger.Lazy<com.meshlink.app.ai.domain.OfflineAiCoordinator>

    @Inject
    lateinit var crashReporter: com.meshlink.app.telemetry.CrashReporter

    private val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        try {
            appScope.launch {
                try {
                    aiCoordinator.get().onTrimMemory(level)
                } catch (t: Throwable) {
                    Timber.w(t, "Error notifying OfflineAiCoordinator of memory trim level $level")
                }
            }
        } catch (t: Throwable) {
            Timber.w(t, "Failed to dispatch onTrimMemory to AI coordinator")
        }
    }

    override fun onCreate() {
        super.onCreate()
        runCatching {
            MapsForgeTileSource.createInstance(this)
            AndroidGraphicFactory.createInstance(this)
        }.onFailure { t ->
            Timber.w(t, "Failed to initialize Mapsforge graphics engine at startup")
        }
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
        crashReporter.initialize()
        scheduleCleanupWork()
        scheduleCloudSyncWork()
        scheduleGatewaySyncWork()
        OfflineMapSyncWorker.schedulePeriodicRefresh(this)
    }

    /**
     * Schedules [MeshCleanupWorker] to run every 6 hours.
     * [ExistingPeriodicWorkPolicy.KEEP] means an existing schedule survives app restarts
     * without being reset — the 6-hour clock keeps ticking from the last execution.
     */
    private fun scheduleCleanupWork() {
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)  // skip cleanup if battery is critically low
            .build()
        val request = PeriodicWorkRequestBuilder<MeshCleanupWorker>(6, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "mesh_cleanup",
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
        Timber.d("MeshCleanupWorker scheduled (every 6h)")
    }

    /**
     * Schedules [CloudSyncWorker] to run every 15 minutes whenever the device has an unmetered
     * or active internet connection.
     */
    private fun scheduleCloudSyncWork() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<CloudSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "cloud_sync",
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
        Timber.d("CloudSyncWorker scheduled (every 15m when connected)")
    }

    private fun scheduleGatewaySyncWork() {
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            GatewaySyncWorker.WORK_NAME_PERIODIC,
            ExistingPeriodicWorkPolicy.KEEP,
            GatewaySyncWorker.buildPeriodicWorkRequest()
        )
        Timber.d("GatewaySyncWorker scheduled (every 15m when connected)")
    }
}
