package com.meshlink.app.ui.sos

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.service.quicksettings.Tile
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.meshlink.app.BuildConfig
import com.meshlink.app.MainActivity
import com.meshlink.app.R
import com.meshlink.app.ai.domain.OfflineAiCoordinator
import com.meshlink.app.crypto.session.HandshakeManager
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.ThemeMode
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.SosRepository
import com.meshlink.app.location.LocationTracker
import com.meshlink.app.mesh.routing.MeshRouter
import com.meshlink.app.mesh.transport.SosBeaconAdvertiser
import com.meshlink.app.mesh.transport.SosNonceGenerator
import com.meshlink.app.service.BootCompletedReceiver
import com.meshlink.app.service.SosQuickTileService
import com.meshlink.app.testing.MainDispatcherRule
import com.meshlink.app.testing.composeRuleChain
import com.meshlink.app.ui.theme.MeshLinkTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SosQuickAccessAndF7RecoveryTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    val composeRule = createComposeRule()

    @get:Rule
    val ruleChain = composeRuleChain(composeRule)

    @Test
    fun `LockScreenSosContent renders cancel countdown window and cancels safely before transmission`() {
        var cancelled = false
        composeRule.setContent {
            MeshLinkTheme(themeMode = ThemeMode.DARK) {
                LockScreenSosContent(
                    countdownSec = 4,
                    isBroadcasting = false,
                    deliveryStatus = SosViewModel.SosDeliveryState.IDLE,
                    cancelWindowSec = 5,
                    onTriggerCountdown = {},
                    onCancelCountdown = { cancelled = true },
                    onToggleActiveSos = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithText("LOCK-SCREEN SOS").assertIsDisplayed()
        composeRule.onNodeWithText("Sending SOS in 4s...").assertIsDisplayed()
        composeRule.onNodeWithText("CANCEL SOS NOW")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(cancelled)
    }

    @Test
    fun `manifest locks down LockScreenSosActivity exported=false and binds SosQuickTileService`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager

        val activityInfo = pm.getActivityInfo(
            ComponentName(context, LockScreenSosActivity::class.java),
            PackageManager.GET_META_DATA
        )
        assertFalse(activityInfo.exported)

        val serviceInfo = pm.getServiceInfo(
            ComponentName(context, SosQuickTileService::class.java),
            PackageManager.GET_META_DATA
        )
        assertTrue(serviceInfo.exported)
        assertEquals(android.Manifest.permission.BIND_QUICK_SETTINGS_TILE, serviceInfo.permission)
    }

    @Test
    fun `SosQuickTileService updates active and inactive tile state`() {
        val service = Robolectric.buildService(SosQuickTileService::class.java).create().get()
        val tile = mockk<Tile>(relaxed = true)

        service.applyTileVisuals(tile, isActive = true)
        verify { tile.state = Tile.STATE_ACTIVE }
        verify { tile.label = service.getString(R.string.qs_tile_label) }
        verify { tile.subtitle = service.getString(R.string.qs_tile_active_sub) }
        verify { tile.updateTile() }

        service.applyTileVisuals(tile, isActive = false)
        verify { tile.state = Tile.STATE_INACTIVE }
        verify { tile.subtitle = service.getString(R.string.qs_tile_ready_sub) }
    }

    @Test
    fun `MainActivity processBootRecoveryIntent starts mesh and enqueues gateway sync`() {
        var startedService = false
        var enqueuedSync = false

        val regular = MainActivity.processBootRecoveryIntent(
            intent = Intent(),
            hasMeshPermissions = true,
            startMeshService = { startedService = true },
            enqueueImmediateSync = { enqueuedSync = true }
        )
        assertFalse(regular)
        assertFalse(startedService)
        assertFalse(enqueuedSync)

        val bootIntent = Intent().putExtra(BootCompletedReceiver.EXTRA_BOOT_RECOVERY, true)
        val handled = MainActivity.processBootRecoveryIntent(
            intent = bootIntent,
            hasMeshPermissions = true,
            startMeshService = { startedService = true },
            enqueueImmediateSync = { enqueuedSync = true }
        )
        assertTrue(handled)
        assertTrue(startedService)
        assertTrue(enqueuedSync)
    }

    @Test
    fun `SosBeaconAdvertiser F7 pauseAdvertisingForRadioOff preserves suspended payload until resume or explicit stop`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val advertiser = SosBeaconAdvertiser(context)
        val payload = ByteArray(24) { 0x4E }

        advertiser.startAdvertising(payload)
        advertiser.pauseAdvertisingForRadioOff()
        assertTrue(advertiser.hasSuspendedBeacon())

        assertTrue(advertiser.resumeAdvertisingIfSuspended())
        advertiser.stopAdvertising()
        assertFalse(advertiser.hasSuspendedBeacon())
    }

    @Test
    fun `SosViewModel quick countdown cancels cleanly and attaches F7 late GPS fix after initial timeout`() =
        mainDispatcherRule.testScope.runTest {
            val locationTracker = mockk<LocationTracker>(relaxed = true)
            val lateLocation = mockk<Location>(relaxed = true).apply {
                every { latitude } returns 12.9716
                every { longitude } returns 77.5946
            }
            // Calls: 1) init refreshGpsStatus -> null, 2) broadcastSos 3s timeout -> null, 3) F7 late enrichment -> valid fix
            coEvery { locationTracker.getCurrentLocation(any()) } returnsMany listOf(null, null, lateLocation)
            every { locationTracker.formatLocationUrl(lateLocation) } returns "https://maps.google.com/?q=12.9716,77.5946"

            val sosRepo = mockk<SosRepository>(relaxed = true).apply {
                every { getAllSosPackets() } returns MutableStateFlow(emptyList())
                coEvery { enqueueSos(any()) } returns true
                coEvery { updateSosCoordinates(any(), any(), any(), any()) } returns true
            }
            val nearbyRepo = mockk<NearbyRepository>(relaxed = true).apply {
                every { incomingPackets } returns MutableSharedFlow<MeshPacket>()
                every { connectionStates } returns MutableStateFlow(emptyMap())
                every { quarantinedBeacons } returns MutableStateFlow(emptyList())
            }
            val deviceRepo = mockk<DeviceRepository>(relaxed = true).apply {
                every { getAllDevices() } returns MutableStateFlow(emptyList())
            }

            val vm = mainDispatcherRule.track {
                SosViewModel(
                    context = ApplicationProvider.getApplicationContext(),
                    myDeviceId = "node-1",
                    locationTracker = locationTracker,
                    meshRouter = mockk<MeshRouter>(relaxed = true),
                    nearbyRepository = nearbyRepo,
                    sosRepository = sosRepo,
                    deviceRepository = deviceRepo,
                    handshakeManager = mockk<HandshakeManager>(relaxed = true),
                    sosBeaconAdvertiser = mockk<SosBeaconAdvertiser>(relaxed = true),
                    sosNonceGenerator = mockk<SosNonceGenerator>(relaxed = true),
                    aiCoordinator = mockk<OfflineAiCoordinator>(relaxed = true)
                )
            }

            // 1) Start 4s countdown and cancel after 1s -> NO SOS persisted
            vm.triggerQuickSosWithCountdown(4)
            advanceTimeBy(1_100L)
            assertEquals(3, vm.quickTriggerCountdownSec.value)
            vm.cancelQuickSosCountdown()
            assertNull(vm.quickTriggerCountdownSec.value)
            assertFalse(vm.isBroadcasting.value)
            coVerify(exactly = 0) { sosRepo.enqueueSos(any()) }

            // 2) Trigger 3s countdown and let it complete -> SOS transmits immediately even without GPS, then late GPS enriches it
            vm.triggerQuickSosWithCountdown(3)
            advanceTimeBy(3_100L)
            assertTrue(vm.isBroadcasting.value)
            coVerify(exactly = 1) { sosRepo.enqueueSos(match { it.latitude == null && it.longitude == null }) }

            // Advance past F7 late GPS delay -> coordinates enriched asynchronously
            advanceTimeBy(SosViewModel.LATE_GPS_POLL_DELAY_MS + 500L)
            coVerify(atLeast = 1) { sosRepo.updateSosCoordinates(any(), 12.9716, 77.5946, any()) }
            assertTrue(vm.gpsFixAvailable.value)

            vm.toggleSos() // clean shutdown
        }

    @Test
    fun `manifest and BuildConfig align to Nexus Support official product identity`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(
            "Expected applicationId under com.nexussupport.app, got ${BuildConfig.APPLICATION_ID}",
            BuildConfig.APPLICATION_ID == "com.nexussupport.app" ||
                BuildConfig.APPLICATION_ID.startsWith("com.nexussupport.app.")
        )
        assertEquals("Nexus Support", context.getString(R.string.app_name))
        assertEquals("Nexus Support SAS QR", context.getString(R.string.verify_clipboard_label))
    }
}
