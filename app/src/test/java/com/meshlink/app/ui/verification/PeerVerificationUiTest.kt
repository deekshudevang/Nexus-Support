package com.meshlink.app.ui.verification

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.meshlink.app.ai.domain.OfflineAiCoordinator
import com.meshlink.app.crypto.session.HandshakeManager
import com.meshlink.app.domain.message.ChatListItem
import com.meshlink.app.domain.message.DeliveryState
import com.meshlink.app.domain.message.MessageUiModel
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.DiscoveredDevice
import com.meshlink.app.domain.model.KnownDevice
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.MessageRepository
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.SosRepository
import com.meshlink.app.location.LocationTracker
import com.meshlink.app.mesh.battery.BatteryMonitor
import com.meshlink.app.mesh.routing.MeshRouter
import com.meshlink.app.mesh.transport.SosBeaconAdvertiser
import com.meshlink.app.mesh.transport.SosNonceGenerator
import com.meshlink.app.testing.MainDispatcherRule
import com.meshlink.app.testing.composeRuleChain
import com.meshlink.app.ui.chat.ChatScreen
import com.meshlink.app.ui.chat.ChatTimelineItemRow
import com.meshlink.app.ui.chat.ChatViewModel
import com.meshlink.app.ui.components.QrV4LowMatrix
import com.meshlink.app.ui.discovery.DiscoveryViewModel
import com.meshlink.app.ui.sos.SosScreen
import com.meshlink.app.ui.sos.SosViewModel
import com.meshlink.app.ui.theme.MeshLinkTheme
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PeerVerificationUiTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    val composeRule = createComposeRule()

    @get:Rule
    val ruleChain = composeRuleChain(composeRule)

    @Test
    fun `unverified peer SOS is still displayed with UNVERIFIED PEER warning and verifies via QR-SAS`() {
        val unverifiedPeerId = "peer-unverified-001"
        val peerPubKey = ByteArray(32) { (it + 5).toByte() }
        val knownDevices = MutableStateFlow(
            listOf(
                KnownDevice(
                    deviceId = unverifiedPeerId,
                    displayName = "Hiker Bob",
                    publicKey = peerPubKey,
                    lastSeen = 1000L,
                    isVerified = false
                )
            )
        )
        val sosAlert = SosPacketData(
            uuid = "sos-unverified-1",
            senderId = unverifiedPeerId,
            senderName = "Hiker Bob",
            emergencyType = SosPacketData.EmergencyType.MEDICAL,
            severity = 9,
            latitude = 12.9716,
            longitude = 77.5946,
            message = "Broken ankle on ridge trail",
            status = SosPacketData.SosStatus.SENT,
            hopCount = 1
        )
        val peerMetaFlow = MutableStateFlow(
            mapOf(
                unverifiedPeerId to SosViewModel.PeerVerificationMeta(
                    peerId = unverifiedPeerId,
                    isVerified = false,
                    sasCode = "482910",
                    keyFingerprint = "AB12 CD34 EF56 7890"
                )
            )
        )

        val mockVm = mockk<SosViewModel>(relaxed = true).apply {
            every { isBroadcasting } returns MutableStateFlow(false)
            every { deliveryStatus } returns MutableStateFlow(SosViewModel.SosDeliveryState.IDLE)
            every { activeSosRecord } returns MutableStateFlow(null)
            every { ackStage } returns MutableStateFlow(SosPacketData.AckStage.QUEUED)
            every { gpsFixAvailable } returns MutableStateFlow(true)
            every { activeUplink } returns MutableStateFlow(SosViewModel.UplinkType.NEARBY_BLE)
            every { incidentType } returns MutableStateFlow(SosViewModel.IncidentType.NONE)
            every { includeGps } returns MutableStateFlow(true)
            every { includeMedical } returns MutableStateFlow(false)
            every { description } returns MutableStateFlow("")
            every { severity } returns MutableStateFlow(5)
            every { sentCount } returns MutableStateFlow(0)
            every { connectedPeerCount } returns MutableStateFlow(1)
            every { lastMeshError } returns MutableStateFlow(null)
            every { receivedSosAlerts } returns MutableStateFlow(listOf(sosAlert))
            every { peerVerificationMap } returns peerMetaFlow
            every { quarantinedBeacons } returns MutableStateFlow(emptyList())
            every { quickTriggerCountdownSec } returns MutableStateFlow(null)
            every { powerStatus } returns MutableStateFlow(BatteryMonitor.BatteryStatus())
            every { verifyPeer(unverifiedPeerId) } answers {
                peerMetaFlow.value = mapOf(
                    unverifiedPeerId to SosViewModel.PeerVerificationMeta(
                        peerId = unverifiedPeerId,
                        isVerified = true,
                        sasCode = "482910",
                        keyFingerprint = "AB12 CD34 EF56 7890"
                    )
                )
            }
        }

        composeRule.setContent {
            MeshLinkTheme {
                SosScreen(viewModel = mockVm)
            }
        }

        // Unverified SOS must STILL be displayed with its payload and explicit warning
        composeRule.onNodeWithText("Received SOS alerts (1)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Broken ankle on ridge trail", substring = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("UNVERIFIED PEER — Identity unconfirmed (QR/SAS pending)").performScrollTo().assertIsDisplayed()

        // Verify button meets >= 48dp target and opens QR/SAS modal
        val verifyBtn = composeRule.onNodeWithText("Verify Peer (QR / SAS)")
        verifyBtn.performScrollTo()
        verifyBtn.assertHeightIsAtLeast(48.dp)
        verifyBtn.performClick()

        composeRule.onNodeWithText("Verify Peer Identity").assertIsDisplayed()
        composeRule.onNodeWithText("482 910").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Key Fingerprint: AB12 CD34 EF56 7890").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("QR verification code for Hiker Bob").performScrollTo().assertIsDisplayed()

        // Entering a mismatched SAS must block confirmation and explain mismatch
        composeRule.onNodeWithText("Enter 6-digit SAS or paste QR (optional)").performScrollTo().performTextInput("999999")
        composeRule.onNodeWithText("Confirm Match & Verify").performClick()
        composeRule.onNodeWithText("Code does not match peer SAS or key fingerprint").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `ChatScreen hides ambiguous Encrypted badge for unverified peer and requires match on verify`() =
        mainDispatcherRule.testScope.runTest {
            val messageRepo = mockk<MessageRepository>(relaxed = true)
            val nearbyRepo = mockk<NearbyRepository>(relaxed = true)
            val deviceRepo = mockk<DeviceRepository>(relaxed = true)
            val handshakeManager = mockk<HandshakeManager>(relaxed = true)
            val batteryMonitor = mockk<BatteryMonitor>(relaxed = true)

            val peerId = "peer-chat-unverified"
            val peerPubKey = ByteArray(32) { (it + 11).toByte() }
            val deviceFlow = MutableStateFlow(
                listOf(KnownDevice(peerId, "Alice", peerPubKey, 1000L, isVerified = false))
            )

            every { batteryMonitor.getBatteryLevel() } returns 90
            every { nearbyRepo.connectionStates } returns MutableStateFlow(mapOf("ep-alice" to ConnectionState.CONNECTED))
            every { nearbyRepo.currentEndpointForName("Alice") } returns "ep-alice"
            every { nearbyRepo.peerDeviceIdForEndpoint("ep-alice") } returns peerId
            every { messageRepo.getMessagesByConversation(peerId) } returns flowOf(emptyList())
            every { deviceRepo.getAllDevices() } returns deviceFlow
            every { handshakeManager.computeSAS(peerPubKey) } returns "123456"

            val vm = mainDispatcherRule.track {
                ChatViewModel(
                    savedStateHandle = SavedStateHandle(mapOf("deviceId" to "ep-alice", "deviceName" to "Alice")),
                    messageRepository = messageRepo,
                    nearbyRepository = nearbyRepo,
                    deviceRepository = deviceRepo,
                    handshakeManager = handshakeManager,
                    batteryMonitor = batteryMonitor,
                    localDeviceId = "me-local"
                )
            }

            composeRule.setContent {
                MeshLinkTheme {
                    ChatScreen(viewModel = vm, onBackClick = {})
                }
            }
            mainDispatcherRule.testDispatcher.scheduler.advanceUntilIdle()
            composeRule.waitForIdle()

            // Ambiguous "Encrypted" badge must NOT appear for unverified peers
            composeRule.onNodeWithText("Encrypted").assertDoesNotExist()
            composeRule.onNodeWithText("Unverified Peer").assertIsDisplayed()
            composeRule.onNodeWithText("UNVERIFIED PEER").assertIsDisplayed()
            composeRule.onNodeWithText("Verify").assertHeightIsAtLeast(48.dp)
            composeRule.onNodeWithText("Verify Peer").assertHeightIsAtLeast(48.dp)

            composeRule.onNodeWithText("Verify").performClick()
            composeRule.onNodeWithText("123 456").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Confirm Match & Verify").performClick()
            mainDispatcherRule.testDispatcher.scheduler.advanceUntilIdle()

            coVerify { deviceRepo.markDeviceAsVerified(peerId) }
        }

    @Test
    fun `Chat SosMessageCard displays UNVERIFIED PEER warning on unverified incoming SOS`() {
        val sosItem = ChatListItem.MessageRow(
            uiModel = MessageUiModel.Sos(
                id = "chat-sos-1",
                senderId = "peer-unknown",
                senderName = "Relay Node",
                receiverId = "local-node",
                timestamp = 1_750_000_000_000L,
                deliveryState = DeliveryState.SENT,
                routeHistory = listOf("peer-unknown"),
                isOutgoing = false,
                emergencyType = SosPacketData.EmergencyType.FIRE,
                severity = 8,
                latitude = 28.6139,
                longitude = 77.2090,
                message = "Wildfire approaching camp",
                hopCount = 2,
                sosStatus = SosPacketData.SosStatus.SENT
            )
        )

        composeRule.setContent {
            MeshLinkTheme {
                ChatTimelineItemRow(
                    item = sosItem,
                    isSenderVerified = false
                )
            }
        }

        composeRule.onNodeWithText("UNVERIFIED PEER").assertIsDisplayed()
        composeRule.onNodeWithText("Wildfire approaching camp").assertIsDisplayed()
    }

    @Test
    fun `SosViewModel retains unverified SOS in receivedSosAlerts and DiscoveryViewModel tracks unverified peers`() =
        mainDispatcherRule.testScope.runTest {
            val peerId = "peer-unverified-sos"
            val peerPub = ByteArray(32) { 0x22 }
            val sosList = MutableStateFlow(
                listOf(
                    SosPacketData(
                        uuid = "sos-keep-1",
                        senderId = peerId,
                        senderName = "Stranded Hiker",
                        emergencyType = SosPacketData.EmergencyType.LOST,
                        severity = 7,
                        status = SosPacketData.SosStatus.SENT
                    )
                )
            )
            val devicesFlow = MutableStateFlow(
                listOf(KnownDevice(peerId, "Stranded Hiker", peerPub, 1000L, isVerified = false))
            )

            val nearbyRepo = mockk<NearbyRepository>(relaxed = true).apply {
                every { incomingPackets } returns MutableSharedFlow<MeshPacket>()
                every { connectionStates } returns MutableStateFlow(mapOf("ep-1" to ConnectionState.CONNECTED))
                every { peerDeviceIdForEndpoint("ep-1") } returns peerId
            }
            val sosRepo = mockk<SosRepository>(relaxed = true).apply {
                every { getAllSosPackets() } returns sosList
            }
            val deviceRepo = mockk<DeviceRepository>(relaxed = true).apply {
                every { getAllDevices() } returns devicesFlow
            }
            val handshake = mockk<HandshakeManager>(relaxed = true).apply {
                every { computeSAS(peerPub) } returns "654321"
            }

            val sosVm = mainDispatcherRule.track {
                SosViewModel(
                    context = mockk(relaxed = true),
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
            val discoveryVm = mainDispatcherRule.track {
                DiscoveryViewModel(nearbyRepository = nearbyRepo, deviceRepository = deviceRepo)
            }

            sosVm.receivedSosAlerts.test {
                val items = awaitItem().ifEmpty { awaitItem() }
                assertEquals(1, items.size)
                assertEquals("sos-keep-1", items.first().uuid)
                cancelAndIgnoreRemainingEvents()
            }
            sosVm.peerVerificationMap.test {
                val map = awaitItem().ifEmpty { awaitItem() }
                assertEquals(false, map[peerId]?.isVerified)
                cancelAndIgnoreRemainingEvents()
            }
            discoveryVm.endpointVerifications.test {
                val eps = awaitItem().ifEmpty { awaitItem() }
                assertEquals(false, eps["ep-1"]?.isVerified)
                cancelAndIgnoreRemainingEvents()
            }

            // Verify QR matrix encoder generates intact 33x33 Version 4 finder patterns deterministically
            val payload = HandshakeManager.buildVerificationQrPayload(peerId, "654321", HandshakeManager.computeKeyFingerprint(peerPub))
            val matrix = QrV4LowMatrix.encode(payload)
            assertEquals(33, matrix.size)
            assertTrue(matrix.all { it.size == 33 })
            // Top-left 7x7 finder outer border & inner 3x3 center
            assertTrue(matrix[0][0] && matrix[0][6] && matrix[6][0] && matrix[6][6])
            assertTrue(matrix[3][3] && !matrix[1][1])
        }
}
