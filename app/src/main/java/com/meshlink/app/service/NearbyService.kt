package com.meshlink.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import com.meshlink.app.MainActivity
import com.meshlink.app.R
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.PowerOperationMode
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.mesh.battery.AdaptiveScanController
import com.meshlink.app.mesh.battery.BatteryMonitor
import com.meshlink.app.mesh.transport.SosBeaconAdvertiser
import com.meshlink.app.sync.GatewaySyncWorker
import com.meshlink.app.util.MeshEnvironmentChecker
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Foreground service that keeps Nearby Connections advertising + discovery alive.
 *
 * Phase 5 battery optimizations:
 *  • Registers [BatteryReceiver] — pauses scanning when battery level drops below 10%,
 *    resumes when the device is plugged in or battery recovers above the threshold.
 *  • Registers [ScreenReceiver] — resumes fast scanning whenever the screen turns ON so
 *    the user sees fresh results when they open the phone.
 *  • [AdaptiveScanController] inside [NearbyRepositoryImpl] further ratchets the restart
 *    delay up to 30 s when no devices have been found for 60 s (no changes needed here).
 */
@AndroidEntryPoint
class NearbyService : Service() {

    @Inject lateinit var nearbyRepository: NearbyRepository

    @Inject lateinit var sosBeaconAdvertiser: SosBeaconAdvertiser

    @Inject lateinit var adaptiveScanController: AdaptiveScanController

    @Inject lateinit var settingsRepository: SettingsRepository

    private val serviceScope = CoroutineScope(Dispatchers.Main + Job())
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile private var preferredPowerMode: PowerOperationMode = PowerOperationMode.BALANCED

    private fun acquireWakeLock() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "NexusSupport::NearbyMeshWakeLock"
                )?.apply {
                    setReferenceCounted(false)
                }
            }
            wakeLock?.acquire(WAKELOCK_TIMEOUT_MS)
        } catch (e: Exception) {
            Timber.w(e, "Failed to acquire PARTIAL_WAKE_LOCK")
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (e: Exception) {
            Timber.w(e, "Failed to release PARTIAL_WAKE_LOCK")
        }
    }

    @Volatile private var pausedByBattery = false

    @Volatile private var pausedByBluetooth = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                    val percent = if (scale > 0) level * 100 / scale else 100
                    val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                        status == BatteryManager.BATTERY_STATUS_FULL

                    val effectiveMode = BatteryMonitor.effectivePowerMode(
                        preferredMode = preferredPowerMode,
                        batteryPercent = percent,
                        isCharging = isCharging
                    )
                    adaptiveScanController.setPowerMode(effectiveMode)

                    if ((percent < BATTERY_PAUSE_THRESHOLD && !isCharging) || effectiveMode == PowerOperationMode.SOS_ONLY) {
                        if (!pausedByBattery) {
                            pausedByBattery = true
                            Timber.w("Low-Battery SOS-Only ($percent%, mode=$effectiveMode) — pausing passive scanning")
                            nearbyRepository.pauseScanning()
                            updateNotification("SOS-Only mode ($percent% battery) — mesh scan paused")
                        }
                    } else if (pausedByBattery && (isCharging || percent >= BATTERY_PAUSE_THRESHOLD)) {
                        pausedByBattery = false
                        Timber.i("Battery recovered ($percent%, charging=$isCharging) — resuming scanning")
                        if (!pausedByBluetooth) {
                            nearbyRepository.resumeScanning()
                            updateNotification("Looking for people nearby…")
                        }
                    }
                }
            }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON) {
                Timber.d("Screen ON — reset to fast scan")
                nearbyRepository.onUserActive()
            }
        }
    }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED) {
                val state = intent.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, android.bluetooth.BluetoothAdapter.ERROR)
                when (state) {
                    android.bluetooth.BluetoothAdapter.STATE_OFF -> {
                        pausedByBluetooth = true
                        Timber.w("Bluetooth turned OFF — pausing discovery")
                        nearbyRepository.pauseScanning()
                        sosBeaconAdvertiser.pauseAdvertisingForRadioOff()
                        updateNotification("Bluetooth disabled — discovery paused")
                    }
                    android.bluetooth.BluetoothAdapter.STATE_ON -> {
                        pausedByBluetooth = false
                        Timber.i("Bluetooth turned ON — resuming discovery")
                        if (!pausedByBattery) {
                            nearbyRepository.resumeScanning()
                            updateNotification("Looking for people nearby…")
                        }
                        if (sosBeaconAdvertiser.resumeAdvertisingIfSuspended()) {
                            Timber.i("NearbyService: restarted active SOS BLE beacon after Bluetooth ON")
                        }
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Timber.tag("NexusMesh").d("NearbyService created")
        createNotificationChannel()
        if (!MeshEnvironmentChecker.hasNearbyRuntimePermissions(this)) {
            Timber.tag("NexusMesh").w("NearbyService started without required runtime permissions; stopping safely")
            stopSelf()
            return
        }
        try {
            startForegroundCompat()
        } catch (se: SecurityException) {
            Timber.tag("NexusMesh").e(se, "NearbyService failed to enter foreground due to missing connectedDevice permission")
            stopSelf()
            return
        }
        nearbyRepository.startAdvertisingAndDiscovery()
        acquireWakeLock()
        registerReceivers()

        serviceScope.launch {
            settingsRepository.powerOperationMode.collect { mode ->
                preferredPowerMode = mode
                adaptiveScanController.setPowerMode(mode)
                if (mode == PowerOperationMode.SOS_ONLY && !pausedByBattery) {
                    pausedByBattery = true
                    nearbyRepository.pauseScanning()
                    updateNotification("Low-Battery SOS-Only mode active")
                } else if (mode != PowerOperationMode.SOS_ONLY && pausedByBattery && !pausedByBluetooth) {
                    pausedByBattery = false
                    nearbyRepository.resumeScanning()
                    updateNotification("Looking for people nearby…")
                }
            }
        }

        serviceScope.launch {
            nearbyRepository.scanStrategy.collect { strategy ->
                if (strategy == com.meshlink.app.domain.model.ScanStrategy.PAUSED) {
                    releaseWakeLock()
                    updateNotification("Mesh network paused")
                } else {
                    acquireWakeLock()
                    updateNotification("Looking for people nearby…")
                }
            }
        }

        serviceScope.launch {
            nearbyRepository.connectionStates
                .map { states ->
                    states.filterValues { it == ConnectionState.AUTHENTICATED || it == ConnectionState.CONNECTED }.keys.sorted()
                }
                .distinctUntilChanged()
                .collect {
                    runCatching {
                        WorkManager.getInstance(this@NearbyService).enqueueUniqueWork(
                            GatewaySyncWorker.WORK_NAME_NODES_SYNC,
                            ExistingWorkPolicy.REPLACE,
                            GatewaySyncWorker.buildWorkRequest(syncNodes = true)
                        )
                    }.onFailure { err ->
                        Timber.d(err, "NearbyService: unable to enqueue connected node sync")
                    }
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        serviceScope.cancel()
        releaseWakeLock()
        safeUnregisterReceiver(batteryReceiver)
        safeUnregisterReceiver(screenReceiver)
        safeUnregisterReceiver(bluetoothReceiver)
        nearbyRepository.stopAdvertisingAndDiscovery()
        Timber.d("NearbyService destroyed")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun registerReceivers() {
        // Android 14+ (API 34) requires RECEIVER_EXPORTED / RECEIVER_NOT_EXPORTED flag.
        // These are system broadcasts so RECEIVER_NOT_EXPORTED is correct.
        ContextCompat.registerReceiver(
            this,
            batteryReceiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            IntentFilter(Intent.ACTION_SCREEN_ON),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        // Bluetooth broadcasts are sent by the system globally
        ContextCompat.registerReceiver(
            this,
            bluetoothReceiver,
            IntentFilter(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    private fun safeUnregisterReceiver(receiver: BroadcastReceiver) {
        try {
            unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {}
    }

    private fun startForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                buildNotification("Looking for people nearby…"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, buildNotification("Looking for people nearby…"))
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "MeshLink Connection",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "MeshLink is looking for people nearby"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MeshLink")
            .setContentText(contentText)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "meshlink_nearby_service"
        private const val BATTERY_PAUSE_THRESHOLD = 10 // percent
        private const val WAKELOCK_TIMEOUT_MS = 10 * 60 * 1000L

        fun start(context: Context) {
            val intent = Intent(context, NearbyService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) = context.stopService(Intent(context, NearbyService::class.java))
    }
}
