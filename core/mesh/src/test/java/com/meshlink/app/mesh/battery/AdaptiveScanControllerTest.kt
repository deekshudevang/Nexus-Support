package com.meshlink.app.mesh.battery

import com.meshlink.app.domain.model.PowerOperationMode
import com.meshlink.app.domain.model.ScanStrategy
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class AdaptiveScanControllerTest {

    private lateinit var controller: AdaptiveScanController

    @Before
    fun setUp() {
        controller = AdaptiveScanController()
    }

    @Test
    fun `starts in FAST mode with CONTINUOUS strategy`() {
        assertEquals(ScanStrategy.CONTINUOUS, controller.scanStrategy.value)
        assertEquals(1500L, controller.nextRestartDelayMs)
    }

    @Test
    fun `manual pause sets PAUSED strategy`() {
        controller.setManualPause(true)
        assertEquals(ScanStrategy.PAUSED, controller.scanStrategy.value)
    }

    @Test
    fun `manual resume restores CONTINUOUS strategy when in FAST mode`() {
        controller.setManualPause(true)
        assertEquals(ScanStrategy.PAUSED, controller.scanStrategy.value)
        controller.setManualPause(false)
        assertEquals(ScanStrategy.CONTINUOUS, controller.scanStrategy.value)
    }

    @Test
    fun `critical battery with optimization enabled sets PAUSED strategy`() {
        controller.updateSettings(batteryLevel = 10, optimizationEnabled = true)
        assertEquals(ScanStrategy.PAUSED, controller.scanStrategy.value)
    }

    @Test
    fun `critical battery with optimization disabled keeps CONTINUOUS strategy`() {
        controller.updateSettings(batteryLevel = 10, optimizationEnabled = false)
        assertEquals(ScanStrategy.CONTINUOUS, controller.scanStrategy.value)
    }

    @Test
    fun `onDeviceFound resets to FAST mode`() {
        // Force an artificial old lastDeviceFoundAt to simulate entering slow mode
        controller.lastDeviceFoundAt = System.currentTimeMillis() - 100_000L
        controller.onRestartComplete()
        assertEquals(ScanStrategy.INTERMITTENT, controller.scanStrategy.value)

        // Then finding a device should reset it
        controller.onDeviceFound()
        assertEquals(ScanStrategy.CONTINUOUS, controller.scanStrategy.value)
        assertEquals(1500L, controller.nextRestartDelayMs)
    }

    @Test
    fun `onUserActive resets to FAST mode`() {
        controller.lastDeviceFoundAt = System.currentTimeMillis() - 100_000L
        controller.onRestartComplete()
        assertEquals(ScanStrategy.INTERMITTENT, controller.scanStrategy.value)

        controller.onUserActive()
        assertEquals(ScanStrategy.CONTINUOUS, controller.scanStrategy.value)
        assertEquals(1500L, controller.nextRestartDelayMs)
    }

    @Test
    fun `SOS_ONLY power mode pauses background scanning and BATTERY_SAVER uses INTERMITTENT`() {
        controller.setPowerMode(PowerOperationMode.BATTERY_SAVER)
        assertEquals(PowerOperationMode.BATTERY_SAVER, controller.powerMode.value)
        assertEquals(ScanStrategy.INTERMITTENT, controller.scanStrategy.value)

        controller.setPowerMode(PowerOperationMode.SOS_ONLY)
        assertEquals(PowerOperationMode.SOS_ONLY, controller.powerMode.value)
        assertEquals(ScanStrategy.PAUSED, controller.scanStrategy.value)

        controller.setPowerMode(PowerOperationMode.BALANCED)
        controller.onUserActive()
        assertEquals(ScanStrategy.CONTINUOUS, controller.scanStrategy.value)
    }

    @Test
    fun `BatteryMonitor effectivePowerMode enforces critical threshold and manual SOS_ONLY override`() {
        assertEquals(
            PowerOperationMode.SOS_ONLY,
            BatteryMonitor.effectivePowerMode(PowerOperationMode.BALANCED, batteryPercent = 14, isCharging = false)
        )
        assertEquals(
            PowerOperationMode.BATTERY_SAVER,
            BatteryMonitor.effectivePowerMode(PowerOperationMode.BALANCED, batteryPercent = 25, isCharging = false)
        )
        assertEquals(
            PowerOperationMode.BALANCED,
            BatteryMonitor.effectivePowerMode(PowerOperationMode.BALANCED, batteryPercent = 12, isCharging = true)
        )
        assertEquals(
            PowerOperationMode.SOS_ONLY,
            BatteryMonitor.effectivePowerMode(PowerOperationMode.SOS_ONLY, batteryPercent = 95, isCharging = true)
        )
    }
}
