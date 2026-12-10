package com.meshlink.app.mesh.battery

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.meshlink.app.domain.model.PowerOperationMode
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BatteryMonitor @Inject constructor(
    @ApplicationContext private val context: Context
) {
    data class BatteryStatus(
        val levelPercent: Int = 100,
        val isCharging: Boolean = false,
        val effectiveMode: PowerOperationMode = PowerOperationMode.BALANCED
    )

    /**
     * Retrieves the current battery level as a percentage (0 to 100).
     */
    fun getBatteryLevel(): Int = readBatteryStatus().levelPercent

    fun readBatteryStatus(preferredMode: PowerOperationMode = PowerOperationMode.BALANCED): BatteryStatus {
        val batteryStatus: Intent? = IntentFilter(Intent.ACTION_BATTERY_CHANGED).let { ifilter ->
            context.registerReceiver(null, ifilter)
        }

        val level: Int = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale: Int = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status: Int = batteryStatus?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1

        val percent = if (level != -1 && scale > 0) {
            (level * 100 / scale.toFloat()).toInt().coerceIn(0, 100)
        } else {
            100
        }
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        return BatteryStatus(
            levelPercent = percent,
            isCharging = isCharging,
            effectiveMode = effectivePowerMode(preferredMode, percent, isCharging)
        )
    }

    companion object {
        const val CRITICAL_SOS_ONLY_BATTERY_PCT = 15
        const val SAVER_BATTERY_PCT = 30

        fun effectivePowerMode(
            preferredMode: PowerOperationMode,
            batteryPercent: Int,
            isCharging: Boolean
        ): PowerOperationMode {
            if (preferredMode == PowerOperationMode.SOS_ONLY) {
                return PowerOperationMode.SOS_ONLY
            }
            if (!isCharging && batteryPercent <= CRITICAL_SOS_ONLY_BATTERY_PCT) {
                return PowerOperationMode.SOS_ONLY
            }
            if (preferredMode == PowerOperationMode.BATTERY_SAVER ||
                (!isCharging && batteryPercent <= SAVER_BATTERY_PCT)
            ) {
                return PowerOperationMode.BATTERY_SAVER
            }
            return PowerOperationMode.BALANCED
        }
    }
}
