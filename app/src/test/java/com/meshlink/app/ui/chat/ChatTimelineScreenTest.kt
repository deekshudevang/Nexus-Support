package com.meshlink.app.ui.chat

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.meshlink.app.domain.message.ChatTimelineBuilder
import com.meshlink.app.domain.model.Message
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.testing.composeRuleChain
import com.meshlink.app.ui.theme.MeshLinkTheme
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatTimelineScreenTest {

    val composeRule = createComposeRule()

    @get:Rule
    val ruleChain = composeRuleChain(composeRule)

    @Test
    fun `renders all known payload types cleanly with zero raw JSON braces`() {
        val localId = "me"
        val nowMs = 1_795_878_000_000L
        val messages = listOf(
            Message(
                id = "chat-1",
                senderId = localId,
                receiverId = "peer",
                ciphertext = "Supply drop arriving".toByteArray(),
                timestamp = nowMs - 10_000L,
                delivered = false,
                status = -1
            ),
            Message(
                id = "sos-1",
                senderId = "peer",
                receiverId = localId,
                ciphertext = SosPacketData(
                    uuid = "sos-1",
                    senderId = "peer",
                    senderName = "Alice",
                    emergencyType = SosPacketData.EmergencyType.MEDICAL,
                    severity = 9,
                    latitude = 28.6139,
                    longitude = 77.2090,
                    message = "Injured hiker on ridge"
                ).toJson().toByteArray(),
                timestamp = nowMs - 5_000L,
                delivered = true,
                senderName = "Alice",
                isSos = true
            ),
            Message(
                id = "ack-1",
                senderId = "peer",
                receiverId = localId,
                ciphertext = """{"type":"ACK","ackMessageId":"chat-1","status":"ACKNOWLEDGED"}""".toByteArray(),
                timestamp = nowMs - 4_000L,
                delivered = true
            ),
            Message(
                id = "loc-1",
                senderId = "peer",
                receiverId = localId,
                ciphertext = """{"type":"LOCATION_SYNC","latitude":12.9716,"longitude":77.5946,"accuracy":5.0}""".toByteArray(),
                timestamp = nowMs - 3_000L,
                delivered = true
            ),
            Message(
                id = "assign-1",
                senderId = "peer",
                receiverId = localId,
                ciphertext = listOf(
                    """{"type":"ASSIGNMENT","assignment_id":"a-1","callsign":"MED-1",""",
                    """"status":"DISPATCHED","notes":"Go north"}"""
                ).joinToString("").toByteArray(),
                timestamp = nowMs - 2_000L,
                delivered = true
            ),
            Message(
                id = "unk-1",
                senderId = "peer",
                receiverId = localId,
                ciphertext = """{"mysteryField":"shouldNotLeak"}""".toByteArray(),
                timestamp = nowMs - 1_000L,
                delivered = true
            )
        )

        val items = ChatTimelineBuilder.build(
            messages = messages,
            localDeviceId = localId,
            lastReadTimestampMs = nowMs - 6_000L,
            nowMs = nowMs,
            timeZone = TimeZone.getTimeZone("UTC")
        )

        var retriedId: String? = null
        var openedMap: Boolean = false

        composeRule.setContent {
            MeshLinkTheme {
                LazyColumn(modifier = Modifier.testTag("chat_list")) {
                    items(items, key = { it.stableKey }) { item ->
                        ChatTimelineItemRow(
                            item = item,
                            onRetryClick = { retriedId = it },
                            onOpenMapClick = { _, _, _ -> openedMap = true }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("Today").assertIsDisplayed()
        composeRule.onNodeWithText("Supply drop arriving").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").performClick()
        assertEquals("chat-1", retriedId)

        composeRule.onNodeWithTag("chat_list").performScrollToNode(hasText("SOS • MEDICAL • CRITICAL (9)"))
        composeRule.onNodeWithText("SOS • MEDICAL • CRITICAL (9)").assertIsDisplayed()
        composeRule.onNodeWithText("Injured hiker on ridge").assertIsDisplayed()
        composeRule.onNodeWithText("Open on Map").performClick()
        assertEquals(true, openedMap)

        composeRule.onNodeWithTag("chat_list").performScrollToNode(hasText("Dispatch Assignment (MED-1)"))
        composeRule.onNodeWithText("Dispatch Assignment (MED-1)").assertIsDisplayed()
        composeRule.onNodeWithText("Go north").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_list").performScrollToNode(hasText("Unsupported message", substring = true))
        composeRule.onNodeWithText("Unsupported message", substring = true).assertIsDisplayed()

        // Regression guard: zero raw JSON keys or braces appear in displayed copy
        assertTrue(composeRule.onAllNodesWithText("\"emergencyType\"", substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("\"mysteryField\"", substring = true).fetchSemanticsNodes().isEmpty())
    }
}
