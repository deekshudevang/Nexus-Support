package com.meshlink.app.service

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BootCompletedReceiverTest {

    private lateinit var app: Application
    private lateinit var mockWorkManager: WorkManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        mockWorkManager = mockk(relaxed = true)
    }

    @Test
    fun `boot completed reschedules workers and posts tap-to-resume notification without starting restricted FGS`() {
        val shadowApp = Shadows.shadowOf(app)
        shadowApp.grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.NEARBY_WIFI_DEVICES,
        )

        BootCompletedReceiver { mockWorkManager }.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))

        // Must NOT launch a restricted connectedDevice FGS directly from BOOT_COMPLETED on Android 14+
        assertEquals(null, shadowApp.nextStartedService)

        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notifications = Shadows.shadowOf(nm).allNotifications
        assertFalse(notifications.isEmpty())
        val notif = notifications.first()
        assertNotNull(notif.contentIntent)
        val title = notif.extras.getString(android.app.Notification.EXTRA_TITLE)
        assertTrue(title?.contains("resume", ignoreCase = true) == true)

        verify {
            mockWorkManager.enqueueUniquePeriodicWork(
                "gateway_periodic_sync",
                ExistingPeriodicWorkPolicy.KEEP,
                any<PeriodicWorkRequest>(),
            )
            mockWorkManager.enqueueUniquePeriodicWork(
                "cloud_sync",
                ExistingPeriodicWorkPolicy.KEEP,
                any<PeriodicWorkRequest>(),
            )
            mockWorkManager.enqueueUniquePeriodicWork(
                "mesh_cleanup",
                ExistingPeriodicWorkPolicy.KEEP,
                any<PeriodicWorkRequest>(),
            )
            mockWorkManager.enqueueUniquePeriodicWork(
                com.meshlink.app.map.OfflineMapSyncWorker.UNIQUE_PERIODIC_REFRESH,
                ExistingPeriodicWorkPolicy.KEEP,
                any<PeriodicWorkRequest>(),
            )
        }
    }

    @Test
    fun `skips boot notification gracefully if POST_NOTIFICATIONS denied`() {
        val shadowApp = Shadows.shadowOf(app)
        shadowApp.denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        BootCompletedReceiver { mockWorkManager }.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertTrue(Shadows.shadowOf(nm).allNotifications.isEmpty())
    }

    @Test
    fun `ignores spoofed non-boot intent actions`() {
        BootCompletedReceiver { mockWorkManager }.onReceive(app, Intent("com.evil.SPOOFED_ACTION"))

        verify(exactly = 0) {
            mockWorkManager.enqueueUniquePeriodicWork(any(), any(), any())
        }
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertTrue(Shadows.shadowOf(nm).allNotifications.isEmpty())
    }
}
