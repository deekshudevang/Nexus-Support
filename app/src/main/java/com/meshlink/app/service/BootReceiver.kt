package com.meshlink.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import com.meshlink.app.sync.GatewaySyncWorker
import timber.log.Timber

/**
 * Restarts mesh foreground discovery and gateway sync after device reboot or app update
 * so queued/unsynced SOS packets survive crashes, updates, and power cycles.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Timber.i("BootReceiver triggered by $action — scheduling gateway sync & starting mesh service")
            WorkManager.getInstance(context).enqueueUniqueWork(
                "gateway_sos_sync_boot",
                ExistingWorkPolicy.KEEP,
                GatewaySyncWorker.buildWorkRequest()
            )
            try {
                NearbyService.start(context)
            } catch (t: Throwable) {
                // Android 12+ may restrict background FGS start from some states; WorkManager still runs
                Timber.w(t, "BootReceiver: NearbyService start deferred by OS background restriction")
            }
        }
    }
}
