package com.meshlink.app.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.meshlink.app.MainActivity
import com.meshlink.app.R
import com.meshlink.app.map.OfflineMapSyncWorker
import com.meshlink.app.sync.GatewaySyncWorker
import com.meshlink.app.util.MeshEnvironmentChecker
import com.meshlink.app.worker.CloudSyncWorker
import com.meshlink.app.worker.MeshCleanupWorker
import timber.log.Timber
import java.util.concurrent.TimeUnit

/**
 * Restores periodic WorkManager synchronization after device reboot or app update and posts an
 * Android 14+ compliant tap-to-resume notification instead of starting restricted foreground
 * services directly from BOOT_COMPLETED.
 */
class BootCompletedReceiver(
    private val workManagerFactory: (Context) -> WorkManager,
) : BroadcastReceiver() {

    constructor() : this({ WorkManager.getInstance(it) })

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        Timber.i("BootCompletedReceiver: handling %s", action)
        rescheduleWorkers(context)
        postResumeNotification(context, action)
    }

    private fun rescheduleWorkers(context: Context) {
        runCatching {
            val wm = workManagerFactory(context)
            wm.enqueueUniquePeriodicWork(
                GatewaySyncWorker.WORK_NAME_PERIODIC,
                ExistingPeriodicWorkPolicy.KEEP,
                GatewaySyncWorker.buildPeriodicWorkRequest(),
            )
            wm.enqueueUniquePeriodicWork(
                "cloud_sync",
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<CloudSyncWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build(),
            )
            wm.enqueueUniquePeriodicWork(
                "mesh_cleanup",
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<MeshCleanupWorker>(6, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                    .build(),
            )
            OfflineMapSyncWorker.schedulePeriodicRefresh(context, wm)
        }.onFailure { err ->
            Timber.e(err, "BootCompletedReceiver: failed rescheduling WorkManager tasks")
        }
    }

    private fun postResumeNotification(context: Context, triggerAction: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            Timber.w("BootCompletedReceiver: POST_NOTIFICATIONS missing; skipping boot resume prompt")
            return
        }

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_BOOT_RECOVERY,
                "Emergency Mesh Recovery",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Prompts operator/user to resume emergency mesh relay after device reboot."
            }
            manager.createNotificationChannel(channel)
        }

        val hasMeshPerms = MeshEnvironmentChecker.hasNearbyRuntimePermissions(context)
        val title = if (hasMeshPerms) {
            "Tap to resume Nexus emergency mesh"
        } else {
            "Mesh relay paused — grant permissions to resume"
        }
        val text = if (triggerAction == Intent.ACTION_MY_PACKAGE_REPLACED) {
            "App updated cleanly. Open Nexus Support to reactivate nearby peer discovery."
        } else {
            "Device restarted. Open Nexus Support so nearby SOS relay can stay active."
        }

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_BOOT_RECOVERY, true)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_BOOT_RECOVERY)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        manager.notify(NOTIFICATION_ID, notification)
    }

    companion object {
        const val CHANNEL_BOOT_RECOVERY = "mesh_boot_recovery"
        const val NOTIFICATION_ID = 4102
        const val EXTRA_BOOT_RECOVERY = "extra_boot_recovery"
    }
}
