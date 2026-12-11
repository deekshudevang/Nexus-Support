package com.meshlink.app.ui.sos

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.meshlink.app.domain.model.PowerOperationMode
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.domain.model.ThemeMode
import com.meshlink.app.testing.composeRuleChain
import com.meshlink.app.ui.theme.MeshLinkTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SosFieldUxUiTest {

    val composeRule = createComposeRule()

    @get:Rule
    val ruleChain = composeRuleChain(composeRule)

    @Test
    fun `WhatHappensNextCard renders all 4 SOS lifecycle steps and highlights active stage`() {
        composeRule.setContent {
            MeshLinkTheme(themeMode = ThemeMode.DARK) {
                WhatHappensNextCard(
                    isBroadcasting = true,
                    deliveryStatus = SosViewModel.SosDeliveryState.PEER_ACKNOWLEDGED,
                    ackStage = SosPacketData.AckStage.HOP_ACKED
                )
            }
        }

        composeRule.onNodeWithText("WHAT HAPPENS NEXT").assertIsDisplayed()
        composeRule.onNodeWithText("1. Queued in encrypted outbox").assertIsDisplayed()
        composeRule.onNodeWithText("2. Relayed across nearby phones & LoRa").assertIsDisplayed()
        composeRule.onNodeWithText("3. Logged by cloud command gateway").assertIsDisplayed()
        composeRule.onNodeWithText("4. Responder confirmed dispatch").assertIsDisplayed()
        composeRule.onNodeWithText("CURRENT").assertIsDisplayed()
    }

    @Test
    fun `SosPowerModeBanner renders Low-Battery SOS-Only guidance and QuickSosCountdownBanner cancels`() {
        var cancelled = false
        composeRule.setContent {
            MeshLinkTheme(themeMode = ThemeMode.SUNLIGHT) {
                Column {
                    SosPowerModeBanner(
                        effectiveMode = PowerOperationMode.SOS_ONLY,
                        batteryPercent = 12
                    )
                    QuickSosCountdownBanner(
                        remainingSeconds = 5,
                        onCancel = { cancelled = true }
                    )
                }
            }
        }

        composeRule.onNodeWithText("Low-Battery SOS-Only Mode (12%)").assertIsDisplayed()
        composeRule.onNodeWithText("Sending SOS in 5s...").assertIsDisplayed()
        composeRule.onNodeWithText("CANCEL SOS NOW")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertTrue(cancelled)
    }

    @Test
    fun `SosEmergencyServiceDisclaimer displays 112 supplement notice`() {
        composeRule.setContent {
            MeshLinkTheme(themeMode = ThemeMode.DARK) {
                SosEmergencyServiceDisclaimer()
            }
        }

        composeRule.onNodeWithText(
            "Supplements and does not replace 112 or local emergency services. Dial 112 if cellular signal is available."
        ).assertIsDisplayed()
    }
}
