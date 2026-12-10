package com.meshlink.app.ui.sos

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.mesh.battery.BatteryMonitor
import com.meshlink.app.testing.composeRuleChain
import com.meshlink.app.ui.theme.MeshLinkTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SosScreenAckStageUiTest {

    val composeRule = createComposeRule()

    @get:Rule
    val ruleChain = composeRuleChain(composeRule)

    @Test
    fun sosScreenDistinguishesHopAckGatewayAckAndResponderAckStages() {
        val isBroadcasting = MutableStateFlow(true)
        val deliveryStatus = MutableStateFlow(SosViewModel.SosDeliveryState.PEER_ACKNOWLEDGED)
        val activeSosRecord = MutableStateFlow<SosPacketData?>(
            SosPacketData(
                uuid = "ui-sos-1",
                senderId = "me",
                emergencyType = SosPacketData.EmergencyType.MEDICAL,
                severity = 5,
                status = SosPacketData.SosStatus.ACKNOWLEDGED,
                hopAckAt = 1000L
            )
        )
        val ackStage = MutableStateFlow(SosPacketData.AckStage.HOP_ACKED)

        val mockVm = mockk<SosViewModel>(relaxed = true).apply {
            every { this@apply.isBroadcasting } returns isBroadcasting
            every { this@apply.deliveryStatus } returns deliveryStatus
            every { this@apply.activeSosRecord } returns activeSosRecord
            every { this@apply.ackStage } returns ackStage
            every { gpsFixAvailable } returns MutableStateFlow(true)
            every { activeUplink } returns MutableStateFlow(SosViewModel.UplinkType.NEARBY_BLE)
            every { incidentType } returns MutableStateFlow(SosViewModel.IncidentType.MED_EVAC)
            every { includeGps } returns MutableStateFlow(true)
            every { includeMedical } returns MutableStateFlow(false)
            every { description } returns MutableStateFlow("")
            every { severity } returns MutableStateFlow(5)
            every { sentCount } returns MutableStateFlow(1)
            every { connectedPeerCount } returns MutableStateFlow(1)
            every { lastMeshError } returns MutableStateFlow(null)
            every { receivedSosAlerts } returns MutableStateFlow(emptyList())
            every { peerVerificationMap } returns MutableStateFlow(emptyMap())
            every { quarantinedBeacons } returns MutableStateFlow(emptyList())
            every { quickTriggerCountdownSec } returns MutableStateFlow(null)
            every { powerStatus } returns MutableStateFlow(BatteryMonitor.BatteryStatus())
        }

        composeRule.setContent {
            MeshLinkTheme {
                SosScreen(viewModel = mockVm)
            }
        }

        // 1. Hop-ACK must explicitly clarify peer relay != cloud delivery
        composeRule.onNodeWithText("Hop-ACK: Relayed by mesh peer (awaiting gateway)").assertIsDisplayed()
        composeRule.onNodeWithText("Queued").assertIsDisplayed()
        composeRule.onNodeWithText("Hop-ACK").assertIsDisplayed()
        composeRule.onNodeWithText("Gateway-ACK").assertIsDisplayed()
        composeRule.onNodeWithText("Responder-ACK").assertIsDisplayed()

        // 2. Gateway-ACK update renders distinct cloud command confirmation
        deliveryStatus.value = SosViewModel.SosDeliveryState.GATEWAY_ACKNOWLEDGED
        ackStage.value = SosPacketData.AckStage.GATEWAY_ACKED
        activeSosRecord.value = activeSosRecord.value?.copy(
            status = SosPacketData.SosStatus.DELIVERED,
            gatewayAckAt = 2000L
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Gateway-ACK: Received by cloud command").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("SOS delivery stage: gateway acked").assertExists()

        // 3. Responder-ACK update renders responder dispatch confirmation
        deliveryStatus.value = SosViewModel.SosDeliveryState.RESPONDER_ACKNOWLEDGED
        ackStage.value = SosPacketData.AckStage.RESPONDER_ACKED
        activeSosRecord.value = activeSosRecord.value?.copy(
            status = SosPacketData.SosStatus.RESPONDED,
            responderAckAt = 3000L
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Responder-ACK: Responder confirmed dispatch").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("SOS delivery stage: responder acked").assertExists()
    }
}
