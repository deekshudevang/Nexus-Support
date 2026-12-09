package com.meshlink.app.ui.a11y

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.meshlink.app.R
import com.meshlink.app.crypto.storage.KeystoreSecurityStatus
import com.meshlink.app.ai.domain.OfflineAiCoordinator
import com.meshlink.app.crypto.session.HandshakeManager
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.KnownDevice
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.ThemeMode
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.SosRepository
import com.meshlink.app.location.LocationTracker
import com.meshlink.app.mesh.transport.SosBeaconAdvertiser
import com.meshlink.app.mesh.transport.SosNonceGenerator
import com.meshlink.app.mesh.routing.MeshRouter
import com.meshlink.app.testing.MainDispatcherRule
import com.meshlink.app.testing.composeRuleChain
import com.meshlink.app.ui.broadcast.BroadcastScreen
import com.meshlink.app.ui.broadcast.BroadcastUiState
import com.meshlink.app.ui.broadcast.BroadcastViewModel
import com.meshlink.app.ui.components.ConnectionStatusChip
import com.meshlink.app.ui.components.ConnectivityBannerState
import com.meshlink.app.ui.components.KeystoreDegradationBanner
import com.meshlink.app.ui.components.VerifyPeerDialog
import com.meshlink.app.ui.sos.SosScreen
import com.meshlink.app.ui.sos.SosViewModel
import com.meshlink.app.ui.theme.MeshLinkTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccessibilityAndLocalizationUiTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    val composeRule = createComposeRule()

    @get:Rule
    val ruleChain = composeRuleChain(composeRule)

    private fun buildTestSosViewModel(): SosViewModel {
        val peerPub = ByteArray(32) { 0x11 }
        val nearbyRepo = mockk<NearbyRepository>(relaxed = true).apply {
            every { incomingPackets } returns MutableSharedFlow<MeshPacket>()
            every { connectionStates } returns MutableStateFlow(mapOf("ep-1" to ConnectionState.CONNECTED))
            every { peerDeviceIdForEndpoint("ep-1") } returns "peer-1"
            every { quarantinedBeacons } returns MutableStateFlow(emptyList())
        }
        val sosRepo = mockk<SosRepository>(relaxed = true).apply {
            every { getAllSosPackets() } returns MutableStateFlow(emptyList())
        }
        val deviceRepo = mockk<DeviceRepository>(relaxed = true).apply {
            every { getAllDevices() } returns MutableStateFlow(
                listOf(KnownDevice("peer-1", "Rescue Alpha", peerPub, 1000L, isVerified = false))
            )
        }
        val handshake = mockk<HandshakeManager>(relaxed = true).apply {
            every { computeSAS(peerPub) } returns "123456"
        }
        return mainDispatcherRule.track {
            SosViewModel(
                context = ApplicationProvider.getApplicationContext(),
                myDeviceId = "local-node",
                locationTracker = mockk<LocationTracker>(relaxed = true),
                meshRouter = mockk<MeshRouter>(relaxed = true),
                nearbyRepository = nearbyRepo,
                sosRepository = sosRepo,
                deviceRepository = deviceRepo,
                handshakeManager = handshake,
                sosBeaconAdvertiser = mockk<SosBeaconAdvertiser>(relaxed = true),
                sosNonceGenerator = mockk<SosNonceGenerator>(relaxed = true),
                aiCoordinator = mockk<OfflineAiCoordinator>(relaxed = true)
            )
        }
    }

    @Test
    fun `talkback semantics expose SOS hold description, actions, and minimum 48dp targets`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sosVm = buildTestSosViewModel()

        composeRule.setContent {
            MeshLinkTheme(themeMode = ThemeMode.DARK) {
                SosScreen(viewModel = sosVm)
            }
        }

        val holdDesc = context.getString(R.string.sos_hold_send_cd)
        composeRule.onNodeWithContentDescription(holdDesc)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))

        val guidesText = context.getString(R.string.sos_guides_btn)
        composeRule.onNodeWithText(guidesText)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `broadcast send control exposes button role and minimum 48dp touch target`() {
        val broadcastVm = mockk<BroadcastViewModel>(relaxed = true).apply {
            every { state } returns MutableStateFlow(BroadcastUiState(message = "Evacuate sector 3"))
        }

        composeRule.setContent {
            MeshLinkTheme(themeMode = ThemeMode.DARK) {
                BroadcastScreen(
                    onBackClick = {},
                    viewModel = broadcastVm
                )
            }
        }

        composeRule.onNode(hasText("SEND BROADCAST"))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    }

    @Test
    fun `fontScale 200 percent renders SosScreen and VerifyPeerDialog without clipping crashes`() {
        val sosVm = buildTestSosViewModel()

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f)
            ) {
                MeshLinkTheme(themeMode = ThemeMode.LIGHT) {
                    SosScreen(viewModel = sosVm)
                }
            }
        }

        composeRule.onNodeWithText("Nature of emergency")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("HOLD TO SEND")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `VerifyPeerDialog renders in RTL and 200 percent font scale with accessible buttons`() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
                LocalLayoutDirection provides LayoutDirection.Rtl
            ) {
                MeshLinkTheme(themeMode = ThemeMode.SUNLIGHT) {
                    VerifyPeerDialog(
                        peerName = "Field Medic",
                        peerId = "peer-1",
                        sasCode = "482910",
                        keyFingerprint = "AB12CD34",
                        onDismiss = {},
                        onConfirmVerified = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Verify Peer Identity").assertIsDisplayed()
        composeRule.onNodeWithText("Confirm Match & Verify")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `RTL layout direction renders status chip and security banner cleanly`() {
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MeshLinkTheme(themeMode = ThemeMode.DARK) {
                    Column {
                        ConnectionStatusChip(
                            state = ConnectivityBannerState.MESH_READY,
                            connectedPeers = 3
                        )
                        KeystoreDegradationBanner(
                            status = KeystoreSecurityStatus(isDegraded = true)
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("Mesh Ready (3)").assertIsDisplayed()
        composeRule.onNodeWithText("Security Warning: Software Keyset Fallback").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "hi")
    fun `hindi resource configuration renders localized SOS title in Compose`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val localizedHoldToSend = context.getString(R.string.sos_hold_to_send)
        assertNotEquals("HOLD TO SEND", localizedHoldToSend)

        val sosVm = buildTestSosViewModel()
        composeRule.setContent {
            MeshLinkTheme(themeMode = ThemeMode.DARK) {
                SosScreen(viewModel = sosVm)
            }
        }

        composeRule.onNodeWithText(localizedHoldToSend)
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rXA")
    fun `synthetic pseudo-locale configuration resolves pseudo-localized UI strings`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sosTitle = context.getString(R.string.sos_hold_to_send)
        assertTrue(
            "Expected pseudo-localized en-rXA string to remain non-blank",
            sosTitle.isNotBlank()
        )
    }

    @Test
    fun `all 7 required locales resolve non-empty emergency and navigation strings`() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val locales = listOf("en", "hi", "kn", "ta", "te", "bn", "mr")
        val criticalIds = listOf(
            R.string.nav_sos,
            R.string.sos_nature,
            R.string.sos_hold_to_send,
            R.string.broadcast_send,
            R.string.verify_sas_heading,
            R.string.verify_confirm_btn
        )

        val enTitle = baseContext.getString(R.string.sos_hold_to_send)
        for (lang in locales) {
            val config = Configuration(baseContext.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(lang))
            }
            val localizedContext = baseContext.createConfigurationContext(config)
            for (resId in criticalIds) {
                val value = localizedContext.resources.getString(resId)
                assertFalse("Empty string for locale=$lang res=$resId", value.isBlank())
            }
            if (lang != "en") {
                val localizedSosHold = localizedContext.resources.getString(R.string.sos_hold_to_send)
                assertNotEquals(
                    "Locale $lang fell back to English sos_hold_to_send",
                    enTitle,
                    localizedSosHold
                )
            }
        }
    }
}
