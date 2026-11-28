package com.meshlink.app.util

import android.Manifest
import android.os.Build
import com.google.android.gms.common.ConnectionResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshEnvironmentCheckerTest {

    @Test
    fun `requiredNearbyPermissionsForApi maps Android 11 and below correctly`() {
        val perms = MeshEnvironmentChecker.requiredNearbyPermissionsForApi(Build.VERSION_CODES.R)
        assertTrue(perms.contains(Manifest.permission.ACCESS_FINE_LOCATION))
        assertTrue(perms.contains(Manifest.permission.ACCESS_COARSE_LOCATION))
        assertFalse(perms.contains(Manifest.permission.BLUETOOTH_SCAN))
        assertFalse(perms.contains(Manifest.permission.NEARBY_WIFI_DEVICES))
        assertFalse(perms.contains(Manifest.permission.POST_NOTIFICATIONS))
    }

    @Test
    fun `requiredNearbyPermissionsForApi maps Android 12 correctly`() {
        val perms = MeshEnvironmentChecker.requiredNearbyPermissionsForApi(Build.VERSION_CODES.S)
        assertTrue(perms.contains(Manifest.permission.BLUETOOTH_SCAN))
        assertTrue(perms.contains(Manifest.permission.BLUETOOTH_ADVERTISE))
        assertTrue(perms.contains(Manifest.permission.BLUETOOTH_CONNECT))
        assertTrue(perms.contains(Manifest.permission.ACCESS_FINE_LOCATION))
        assertFalse(perms.contains(Manifest.permission.NEARBY_WIFI_DEVICES))
        assertFalse(perms.contains(Manifest.permission.POST_NOTIFICATIONS))
    }

    @Test
    fun `requiredNearbyPermissionsForApi maps Android 13 through 16 correctly`() {
        listOf(33, 34, 35, 36).forEach { api ->
            val perms = MeshEnvironmentChecker.requiredNearbyPermissionsForApi(api)
            assertTrue("API $api needs BLUETOOTH_SCAN", perms.contains(Manifest.permission.BLUETOOTH_SCAN))
            assertTrue("API $api needs BLUETOOTH_ADVERTISE", perms.contains(Manifest.permission.BLUETOOTH_ADVERTISE))
            assertTrue("API $api needs BLUETOOTH_CONNECT", perms.contains(Manifest.permission.BLUETOOTH_CONNECT))
            assertTrue("API $api needs NEARBY_WIFI_DEVICES", perms.contains(Manifest.permission.NEARBY_WIFI_DEVICES))
            assertTrue("API $api needs POST_NOTIFICATIONS", perms.contains(Manifest.permission.POST_NOTIFICATIONS))
            assertTrue("API $api needs ACCESS_FINE_LOCATION", perms.contains(Manifest.permission.ACCESS_FINE_LOCATION))
        }
    }

    @Test
    fun `firstBlockingIssue reports missing permissions, Play Services, BT, Wi-Fi, and Location in order`() {
        val missingPerms = MeshEnvironmentStatus(missingPermissions = listOf(Manifest.permission.BLUETOOTH_SCAN))
        assertTrue(missingPerms.firstBlockingIssue!!.contains("BLUETOOTH_SCAN"))

        val noPlayServices = MeshEnvironmentStatus(
            playServicesAvailable = false,
            playServicesStatusCode = ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED
        )
        assertTrue(noPlayServices.firstBlockingIssue!!.contains("Play Services"))

        val btOff = MeshEnvironmentStatus(bluetoothEnabled = false)
        assertTrue(btOff.firstBlockingIssue!!.contains("Bluetooth is OFF"))

        val wifiOff = MeshEnvironmentStatus(wifiEnabled = false)
        assertTrue(wifiOff.firstBlockingIssue!!.contains("Wi-Fi is OFF"))

        val locOff = MeshEnvironmentStatus(locationEnabled = false)
        assertTrue(locOff.firstBlockingIssue!!.contains("Location Services are OFF"))

        val ready = MeshEnvironmentStatus()
        assertNull(ready.firstBlockingIssue)
    }

    @Test
    fun `criticalMeshPermissionsForApi excludes POST_NOTIFICATIONS so notification denial does not crash FGS`() {
        val critical = MeshEnvironmentChecker.criticalMeshPermissionsForApi(35)
        assertFalse(critical.contains(Manifest.permission.POST_NOTIFICATIONS))
        assertTrue(critical.contains(Manifest.permission.BLUETOOTH_CONNECT))
        assertEquals(6, critical.size)
    }
}
