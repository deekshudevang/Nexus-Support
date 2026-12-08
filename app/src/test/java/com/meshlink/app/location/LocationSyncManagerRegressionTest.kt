package com.meshlink.app.location

import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.data.local.dao.LocationEventDao
import com.meshlink.app.data.local.dao.LocationSyncQueueDao
import com.meshlink.app.data.local.dao.ProcessedEventDao
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.VectorClock
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.mesh.routing.ForwardTarget
import com.meshlink.app.mesh.routing.MeshRouter
import com.meshlink.app.mesh.routing.RoutingResult
import dagger.Lazy
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocationSyncManagerRegressionTest {

    @Test
    fun processIncomingSync_vectorClockReplyFlagPreventsPingPongLoop() = runTest {
        val dao = mockk<LocationEventDao>(relaxed = true)
        coEvery { dao.getVectorClock() } returns listOf(VectorClock("local-dev", 3))
        coEvery { dao.getEventsAfterSequence(any(), any()) } returns emptyList()

        val meshRouter = mockk<MeshRouter>()
        val payloadSlot = slot<String>()
        every { meshRouter.buildLocationSync(capture(payloadSlot), any()) } answers {
            val pkt = MeshPacket(
                senderId = "local-dev",
                receiverId = "peer-1",
                content = payloadSlot.captured,
                timestamp = 1L,
                type = MeshPacket.PacketType.STATUS_UPDATE
            )
            RoutingResult.Processed(localMessage = null, forwardTargets = listOf(ForwardTarget("ep-1", pkt)))
        }

        val nearbyRepo = mockk<NearbyRepository>(relaxed = true)
        every { nearbyRepo.getConnectedPeers() } returns mapOf("ep-1" to "peer-1")

        val keyProvider = mockk<KeyProvider>(relaxed = true)
        every { keyProvider.publicKeyBytes } returns ByteArray(32)

        val manager = LocationSyncManagerImpl(
            locationEventDao = dao,
            locationSyncQueueDao = mockk<LocationSyncQueueDao>(relaxed = true),
            processedEventDao = mockk<ProcessedEventDao>(relaxed = true),
            meshRouter = meshRouter,
            deviceRepository = mockk<DeviceRepository>(relaxed = true),
            localDeviceId = "local-dev",
            keyProvider = keyProvider,
            nearbyRepository = Lazy { nearbyRepo }
        )

        // 1. Initial vector_clock (isReply=false) triggers exactly one reply with isReply=true
        val initialClock = JSONObject()
            .put("type", "vector_clock")
            .put("sourceDeviceId", "peer-1")
            .put("isReply", false)
            .put("clocks", org.json.JSONArray())
            .toString()

        manager.processIncomingSync(initialClock, "peer-1")
        coVerify(exactly = 1) { nearbyRepo.dispatchRawPacket("ep-1", any()) }
        assertTrue(JSONObject(payloadSlot.captured).getBoolean("isReply"))

        // 2. Incoming reply (isReply=true) must NOT trigger another vector_clock reply
        val replyClock = JSONObject()
            .put("type", "vector_clock")
            .put("sourceDeviceId", "peer-1")
            .put("isReply", true)
            .put("clocks", org.json.JSONArray())
            .toString()

        manager.processIncomingSync(replyClock, "peer-1")
        coVerify(exactly = 1) { nearbyRepo.dispatchRawPacket("ep-1", any()) }
        assertEquals(true, JSONObject(payloadSlot.captured).getBoolean("isReply"))
    }
}
