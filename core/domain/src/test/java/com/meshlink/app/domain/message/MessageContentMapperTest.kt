package com.meshlink.app.domain.message

import com.meshlink.app.domain.model.Message
import com.meshlink.app.domain.model.SosPacketData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class MessageContentMapperTest {

    private val localId = "local-node"

    private fun msg(
        id: String = "m1",
        content: String,
        isSos: Boolean = false,
        status: Int = 1,
        delivered: Boolean = false,
        senderId: String = "peer-1",
        timestamp: Long = 1_700_000_000_000L,
        senderName: String = "Alice"
    ) = Message(
        id = id,
        senderId = senderId,
        receiverId = localId,
        ciphertext = content.toByteArray(Charsets.UTF_8),
        timestamp = timestamp,
        delivered = delivered,
        senderName = senderName,
        status = status,
        isSos = isSos
    )

    @Test
    fun `maps plain UTF-8 chat text to Chat model without modifying content`() {
        val model = MessageContentMapper.map(msg(content = "Need water at sector 4"), localId)
        assertTrue(model is MessageUiModel.Chat)
        val chat = model as MessageUiModel.Chat
        assertEquals("Need water at sector 4", chat.text)
        assertFalse(model.previewText().contains("{"))
    }

    @Test
    fun `maps SosPacketData JSON to Sos model even when isSos flag is false`() {
        val sosJson = SosPacketData(
            uuid = "sos-uuid-1",
            senderId = "peer-1",
            senderName = "Alice",
            emergencyType = SosPacketData.EmergencyType.MEDICAL,
            severity = 5,
            latitude = 28.6139,
            longitude = 77.2090,
            message = "Fractured ankle near ridge",
            hopCount = 2,
            status = SosPacketData.SosStatus.RELAYED
        ).toJson()

        val model = MessageContentMapper.map(msg(content = sosJson, isSos = false), localId)
        assertTrue("Expected Sos model, got $model", model is MessageUiModel.Sos)
        val sos = model as MessageUiModel.Sos
        assertEquals(SosPacketData.EmergencyType.MEDICAL, sos.emergencyType)
        assertEquals(5, sos.severity)
        assertEquals("Fractured ankle near ridge", sos.message)
        assertEquals(2, sos.hopCount)
        assertTrue(sos.hasValidLocation)
        assertFalse(model.previewText().contains("{"))
    }

    @Test
    fun `maps typed MeshPacket SOS JSON wrapper cleanly without raw braces`() {
        val wrapped = """
            {
              "type": "SOS",
              "senderId": "peer-9",
              "senderName": "Bob",
              "severity": 4,
              "emergencyType": "FIRE",
              "message": "Smoke near generator",
              "latitude": 12.9716,
              "longitude": 77.5946
            }
        """.trimIndent()

        val model = MessageContentMapper.map(msg(content = wrapped), localId)
        assertTrue(model is MessageUiModel.Sos)
        val sos = model as MessageUiModel.Sos
        assertEquals(SosPacketData.EmergencyType.FIRE, sos.emergencyType)
        assertEquals(4, sos.severity)
        assertEquals("Smoke near generator", sos.message)
        assertFalse(model.previewText().contains("{"))
    }

    @Test
    fun `maps ACK JSON to compact Ack model`() {
        val json = """{"type":"ACK","ackMessageId":"orig-123","status":"ACKNOWLEDGED"}"""
        val model = MessageContentMapper.map(msg(content = json), localId)
        assertTrue(model is MessageUiModel.Ack)
        val ack = model as MessageUiModel.Ack
        assertEquals("orig-123", ack.acknowledgedMessageId)
        assertFalse(model.previewText().contains("{"))
    }

    @Test
    fun `maps HANDSHAKE and HEARTBEAT and STATUS_UPDATE to System model`() {
        val handshake = MessageContentMapper.map(
            msg(content = """{"type":"HANDSHAKE","event":"VERIFIED","senderName":"Alice"}"""),
            localId
        )
        assertTrue(handshake is MessageUiModel.System)
        assertFalse(handshake.previewText().contains("{"))

        val heartbeat = MessageContentMapper.map(
            msg(content = """{"battery":78,"neighbors":["n1","n2"]}"""),
            localId
        )
        assertTrue(heartbeat is MessageUiModel.System)
        assertTrue(heartbeat.previewText().contains("78%"))
        assertFalse(heartbeat.previewText().contains("{"))

        val status = MessageContentMapper.map(
            msg(content = """{"deviceId":"peer-1","role":"MEDIC","batteryLevel":64,"status":"ACTIVE"}"""),
            localId
        )
        assertTrue(status is MessageUiModel.System)
        assertTrue(status.previewText().contains("MEDIC"))
        assertFalse(status.previewText().contains("{"))
    }

    @Test
    fun `maps LOCATION_SYNC single point and array cleanly`() {
        val singleLoc = MessageContentMapper.map(
            msg(content = """{"type":"LOCATION_SYNC","latitude":37.7749,"longitude":-122.4194,"accuracy":8.5}"""),
            localId
        )
        assertTrue(singleLoc is MessageUiModel.Location)
        assertEquals(37.7749, (singleLoc as MessageUiModel.Location).latitude!!, 0.0001)
        assertFalse(singleLoc.previewText().contains("{"))

        val batchLoc = MessageContentMapper.map(
            msg(content = """[{"latitude":37.77,"longitude":-122.41},{"latitude":37.78,"longitude":-122.42}]"""),
            localId
        )
        assertTrue(batchLoc is MessageUiModel.Location)
        assertEquals(2, (batchLoc as MessageUiModel.Location).pointCount)
        assertFalse(batchLoc.previewText().contains("["))
    }

    @Test
    fun `maps ASSIGNMENT payload to Assignment model`() {
        val json = """
            {
              "type": "ASSIGNMENT",
              "assignment_id": "asg-42",
              "incident_id": "inc-9",
              "callsign": "MEDIC-1",
              "priority": 1,
              "status": "DISPATCHED",
              "notes": "Proceed to north ridge",
              "latitude": 28.61,
              "longitude": 77.21
            }
        """.trimIndent()
        val model = MessageContentMapper.map(msg(content = json), localId)
        assertTrue(model is MessageUiModel.Assignment)
        val assignment = model as MessageUiModel.Assignment
        assertEquals("asg-42", assignment.assignmentId)
        assertEquals("MEDIC-1", assignment.callsign)
        assertEquals("DISPATCHED", assignment.status)
        assertEquals("Proceed to north ridge", assignment.notes)
        assertFalse(model.previewText().contains("{"))
    }

    @Test
    fun `maps unknown JSON object to Unknown fallback without leaking raw JSON`() {
        val raw = """{"secretKey":"abc","nested":{"token":"xyz"}}"""
        val model = MessageContentMapper.map(msg(content = raw), localId)
        assertTrue(model is MessageUiModel.Unknown)
        val unknown = model as MessageUiModel.Unknown
        assertEquals("Unsupported message", unknown.fallbackMessage)
        assertFalse(unknown.fallbackMessage.contains("{"))
        assertFalse(model.previewText().contains("{"))
        assertFalse(unknown.previewText().contains("secretKey"))
        assertNotNull(unknown.debugPayloadSummary)
    }

    @Test
    fun `maps malformed JSON and oversized payload safely without crashing`() {
        val malformed = MessageContentMapper.map(msg(content = """{"type":"SOS","severity":"bad","broken"""), localId)
        assertTrue(malformed is MessageUiModel.Unknown)
        assertFalse(malformed.previewText().contains("{"))

        val oversized = "A".repeat(MessageContentMapper.MAX_PARSE_BYTES + 100)
        val tooLarge = MessageContentMapper.map(msg(content = oversized), localId)
        assertTrue(tooLarge is MessageUiModel.Unknown)
        assertTrue((tooLarge as MessageUiModel.Unknown).fallbackMessage.contains("too large", ignoreCase = true))
    }

    @Test
    fun `maps delivery states accurately from message status and delivered flag`() {
        assertEquals(
            DeliveryState.QUEUED,
            MessageContentMapper.map(msg(senderId = localId, content = "hi", status = 0, delivered = false), localId).deliveryState
        )
        assertEquals(
            DeliveryState.SENT,
            MessageContentMapper.map(msg(senderId = localId, content = "hi", status = 1, delivered = false), localId).deliveryState
        )
        assertEquals(
            DeliveryState.DELIVERED,
            MessageContentMapper.map(msg(senderId = localId, content = "hi", status = 1, delivered = true), localId).deliveryState
        )
        assertEquals(
            DeliveryState.ACKNOWLEDGED,
            MessageContentMapper.map(msg(senderId = localId, content = "hi", status = 2, delivered = true), localId).deliveryState
        )
        assertEquals(
            DeliveryState.FAILED,
            MessageContentMapper.map(msg(senderId = localId, content = "hi", status = -1, delivered = false), localId).deliveryState
        )
    }

    @Test
    fun `timeline builder sorts deterministically deduplicates inserts date headers and unread divider`() {
        val tz = TimeZone.getTimeZone("UTC")
        // Fixed reference: 2026-11-28 15:00:00 UTC
        val nowMs = 1795878000_000L
        val todayNoon = 1795867200_000L
        val yesterdayNoon = todayNoon - 86_400_000L
        val twoDaysAgoNoon = todayNoon - 2 * 86_400_000L

        val mOld = msg(id = "a", content = "Earlier day", timestamp = twoDaysAgoNoon)
        val mYest = msg(id = "b", content = "Yesterday msg", timestamp = yesterdayNoon)
        val mTie2 = msg(id = "d", content = "Tie second", timestamp = todayNoon)
        val mTie1 = msg(id = "c", content = "Tie first", timestamp = todayNoon)
        val mDupLatest = msg(id = "c", content = "Tie first updated", timestamp = todayNoon, status = 2, delivered = true)

        val items = ChatTimelineBuilder.build(
            messages = listOf(mTie2, mOld, mTie1, mYest, mDupLatest),
            localDeviceId = localId,
            lastReadTimestampMs = yesterdayNoon,
            nowMs = nowMs,
            timeZone = tz
        )

        val headers = items.filterIsInstance<ChatListItem.DateHeader>()
        assertEquals(listOf("26 Nov 2026", "Yesterday", "Today"), headers.map { it.label })

        val msgItems = items.filterIsInstance<ChatListItem.MessageRow>()
        // Deduplicated from 5 to 4, sorted strictly by (timestamp, id)
        assertEquals(listOf("a", "b", "c", "d"), msgItems.map { it.uiModel.id })
        assertEquals(DeliveryState.ACKNOWLEDGED, msgItems[2].uiModel.deliveryState)

        // Unread divider placed right before first unread incoming message ("c")
        val dividerIndex = items.indexOfFirst { it is ChatListItem.UnreadDivider }
        assertTrue(dividerIndex > 0)
        assertEquals("c", (items[dividerIndex + 1] as ChatListItem.MessageRow).uiModel.id)
        assertEquals(2, (items[dividerIndex] as ChatListItem.UnreadDivider).unreadCount)
    }

    @Test
    fun `timeline builder omits unread divider when all messages are already read`() {
        val m1 = msg(id = "m1", content = "Read", timestamp = 1_000L)
        val items = ChatTimelineBuilder.build(
            messages = listOf(m1),
            localDeviceId = localId,
            lastReadTimestampMs = 1_000L,
            nowMs = 2_000L,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertNull(items.filterIsInstance<ChatListItem.UnreadDivider>().firstOrNull())
    }
}
