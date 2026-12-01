package com.meshlink.app.mesh.transport

import android.app.NotificationManager
import android.content.Context
import com.meshlink.app.crypto.cipher.EciesService
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.session.SessionKeyStore
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.MessageRepository
import com.meshlink.app.domain.repository.PendingMessageRepository
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.domain.repository.SosRepository
import com.meshlink.app.domain.repository.UserProfileManager
import com.meshlink.app.mesh.routing.MeshRouter
import com.meshlink.app.mesh.routing.RoutingTable
import com.meshlink.app.mesh.routing.SeenMessageCache
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SosBeaconAuthenticatorTest {

    @Test
    fun `known peer valid v2 beacon authenticates once and replay is quarantined`() {
        var fakeNow = 1_750_000_000_000L
        val keyStore = SosBeaconKeyStore()
        val peerSecret = ByteArray(32) { (it + 3).toByte() }
        keyStore.registerPeerBeaconSecret("peer-node-1", "Rescue 1", peerSecret)

        val authenticator = SosBeaconAuthenticator(keyStore = keyStore, clock = { fakeNow })
        val raw = SosBeaconCodec.encode(
            deviceId = "peer-node-1",
            latitude = 28.6139,
            longitude = 77.2090,
            emergencyType = SosBeaconCodec.EmergencyType.MEDICAL,
            severity = 5,
            nowMs = fakeNow,
            nonce = 0x22,
            authSecret = peerSecret
        )
        val beacon = SosBeaconCodec.decode(raw)!!

        val first = authenticator.verifyAndClassify(beacon)
        assertTrue(first is SosBeaconAuthenticator.VerificationOutcome.Verified)
        assertEquals("peer-node-1", (first as SosBeaconAuthenticator.VerificationOutcome.Verified).deviceId)
        assertEquals(0, authenticator.quarantinedBeacons.value.size)

        // Exact replay must be rejected and quarantined
        fakeNow += 5_000L
        val replay = authenticator.verifyAndClassify(beacon)
        assertTrue(replay is SosBeaconAuthenticator.VerificationOutcome.Quarantined)
        assertEquals("Replayed BLE SOS beacon", (replay as SosBeaconAuthenticator.VerificationOutcome.Quarantined).reason)
        assertEquals(1, authenticator.quarantinedBeacons.value.size)
        assertTrue(authenticator.quarantinedBeacons.value.first().label.contains("Quarantined"))
    }

    @Test
    fun `forged and unauthenticated beacons are quarantined and strictly rate limited`() {
        var fakeNow = 1_750_000_000_000L
        val keyStore = SosBeaconKeyStore()
        keyStore.registerPeerBeaconSecret("peer-node-1", "Rescue 1", ByteArray(32) { 0x44 })

        val authenticator = SosBeaconAuthenticator(keyStore = keyStore, clock = { fakeNow })

        // Forged MAC claiming peer-node-1 identity
        val forgedRaw = SosBeaconCodec.encode(
            deviceId = "peer-node-1",
            latitude = 28.6139,
            longitude = 77.2090,
            emergencyType = SosBeaconCodec.EmergencyType.SECURITY,
            severity = 5,
            nowMs = fakeNow,
            nonce = 0x01,
            authSecret = ByteArray(32) { 0x99.toByte() }
        )
        val forgedBeacon = SosBeaconCodec.decode(forgedRaw)!!
        val out1 = authenticator.verifyAndClassify(forgedBeacon)
        assertTrue(out1 is SosBeaconAuthenticator.VerificationOutcome.Quarantined)
        assertTrue((out1 as SosBeaconAuthenticator.VerificationOutcome.Quarantined).acceptedIntoList)

        // Immediate second forged beacon from same source is dropped by 30s per-source cooldown
        fakeNow += 2_000L
        val out2 = authenticator.verifyAndClassify(forgedBeacon)
        assertTrue(out2 is SosBeaconAuthenticator.VerificationOutcome.Quarantined)
        assertFalse((out2 as SosBeaconAuthenticator.VerificationOutcome.Quarantined).acceptedIntoList)
        assertEquals(1, authenticator.quarantinedBeacons.value.size)

        // Global rate limit caps at 5 different forged senders per minute
        for (i in 1..7) {
            fakeNow += 1_000L
            val strangerRaw = SosBeaconCodec.encode(
                deviceId = "rogue-sender-$i",
                latitude = 10.0,
                longitude = 20.0,
                emergencyType = SosBeaconCodec.EmergencyType.OTHER,
                severity = 5,
                nowMs = fakeNow,
                nonce = i.toByte()
            )
            authenticator.verifyAndClassify(SosBeaconCodec.decode(strangerRaw)!!)
        }
        assertEquals(SosBeaconAuthenticator.MAX_QUARANTINED_PER_MINUTE, authenticator.quarantinedBeacons.value.size)
    }

    @Test
    fun `unverified BLE beacon routed through MeshRouter never triggers alarm notification`() = runTest {
        val context = io.mockk.mockk<Context>(relaxed = true)
        val notificationManager = io.mockk.mockk<NotificationManager>(relaxed = true)
        io.mockk.every { context.getSystemService(Context.NOTIFICATION_SERVICE) } returns notificationManager

        val router = MeshRouter(
            context = context,
            myDeviceId = "local-dev",
            routingTable = RoutingTable("local-dev"),
            seenMessageCache = SeenMessageCache(),
            encryptionService = mockk<EncryptionService>(relaxed = true),
            eciesService = mockk<EciesService>(relaxed = true),
            sessionKeyStore = mockk<SessionKeyStore>(relaxed = true),
            messageRepository = mockk<MessageRepository>(relaxed = true),
            deviceRepository = mockk<DeviceRepository>(relaxed = true),
            pendingMessageRepository = mockk<PendingMessageRepository>(relaxed = true),
            userProfileManager = mockk<UserProfileManager>(relaxed = true),
            settingsRepository = mockk<SettingsRepository>(relaxed = true),
            sosRepository = mockk<SosRepository>(relaxed = true)
        )

        val unverifiedPacket = MeshPacket(
            type = MeshPacket.PacketType.SOS,
            senderId = "123456",
            receiverId = MeshPacket.BROADCAST_DEST,
            content = """{"emergencyType":"TRAPPED","unverifiedBleBeacon":true}""",
            messageId = "sos-123456-10-1",
            originId = "123456",
            senderName = "Unverified Nearby SOS",
            timestamp = System.currentTimeMillis()
        )

        router.route("sos-beacon", unverifiedPacket, emptyMap())
        verify(exactly = 0) { notificationManager.notify(any(), any()) }
    }
}
