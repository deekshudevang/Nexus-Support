package com.meshlink.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.data.local.AppDatabase
import com.meshlink.app.domain.model.PendingMessage
import com.meshlink.app.domain.model.SosPacketData
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.KeyPair

/**
 * Task 1.5a process-death Room SQLite durability tests for local + relayed SOS outbox
 * (`sos_packets` and `pending_messages`) across full [AppDatabase] close/reopen cycles.
 */
@RunWith(RobolectricTestRunner::class)
class SosOutboxDurabilityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var dbFile: File

    private val localKeyProvider = object : KeyProvider {
        override val keyPair: KeyPair get() = throw UnsupportedOperationException()
        override val publicKeyBytes: ByteArray get() = ByteArray(0)
        override val deviceId: String = "local-node-room-001"
        override fun computeSharedSecret(peerPublicKeyBytes: ByteArray): ByteArray = ByteArray(0)
        override fun sign(data: ByteArray): String = ""
        override fun verify(data: ByteArray, signatureBase64: String, publicKeyBase64: String): Boolean = true
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dbFile = tempFolder.newFile("room_sos_durability.db")
    }

    private fun openDb(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()

    @Test
    fun `active SENT and RELAYED SOS rows and priority-10 pending_messages survive Room close and reopen`() = runTest {
        val db1 = openDb()
        try {
            val sosRepo1 = SosRepositoryImpl(db1.sosPacketDao(), localKeyProvider)
            val pendingRepo1 = PendingMessageRepositoryImpl(db1.pendingMessageDao())

            val localSos = SosPacketData(
                uuid = "room-local-sos-1",
                senderId = localKeyProvider.deviceId,
                emergencyType = SosPacketData.EmergencyType.MEDICAL,
                severity = 5,
                latitude = 12.9716,
                longitude = 77.5946,
                message = "Persist across kill",
                timestamp = 1_750_000_000L,
                status = SosPacketData.SosStatus.PENDING
            )
            assertTrue(sosRepo1.enqueueSos(localSos))
            sosRepo1.updateSosStatus(localSos.uuid, SosPacketData.SosStatus.SENT)

            val relayedSos = SosPacketData(
                uuid = "room-relayed-sos-2",
                senderId = "remote-peer-42",
                emergencyType = SosPacketData.EmergencyType.TRAPPED,
                severity = 5,
                latitude = 12.98,
                longitude = 77.60,
                message = "Relayed peer SOS",
                timestamp = 1_750_000_100L,
                hopCount = 2,
                status = SosPacketData.SosStatus.RELAYED
            )
            assertTrue(sosRepo1.enqueueSos(relayedSos))

            val nowMs = System.currentTimeMillis()
            pendingRepo1.enqueue(
                PendingMessage(
                    id = "pend-sos-1",
                    packetJson = """{"messageId":"room-local-sos-1","type":"SOS","priority":10}""",
                    targetDeviceId = "*",
                    enqueuedAt = nowMs,
                    expiresAt = nowMs + 48L * 3600L * 1000L,
                    priority = 10
                )
            )
        } finally {
            db1.close()
        }

        val db2 = openDb()
        try {
            val sosRepo2 = SosRepositoryImpl(db2.sosPacketDao(), localKeyProvider)
            val pendingRepo2 = PendingMessageRepositoryImpl(db2.pendingMessageDao())

            val recoveredLocal = sosRepo2.getActiveLocalSos()
            assertNotNull("Active SENT SOS must survive process death", recoveredLocal)
            assertEquals("room-local-sos-1", recoveredLocal?.uuid)
            assertEquals(SosPacketData.SosStatus.SENT, recoveredLocal?.status)

            val relayedEntity = db2.sosPacketDao().getByUuid("room-relayed-sos-2")
            assertNotNull("Relayed SOS must survive process death", relayedEntity)
            assertFalse(relayedEntity!!.cloudSynced)
            assertEquals("RELAYED", relayedEntity.status)
            assertEquals(2, relayedEntity.hopCount)

            val pending = pendingRepo2.getAllPending()
            assertEquals(1, pending.size)
            assertEquals(10, pending.first().priority)
            assertTrue(pending.first().packetJson.contains("room-local-sos-1"))

            // Simulate cloud reconciliation on reopened instance
            db2.sosPacketDao().markCloudSynced("room-relayed-sos-2")
            db2.sosPacketDao().updateStatus("room-relayed-sos-2", "DELIVERED")
        } finally {
            db2.close()
        }

        val db3 = openDb()
        try {
            val synced = db3.sosPacketDao().getByUuid("room-relayed-sos-2")!!
            assertTrue(synced.cloudSynced)
            assertEquals("DELIVERED", synced.status)
        } finally {
            db3.close()
        }
    }

    @Test
    fun `DAO updateStatusIfNotTerminal preserves DELIVERED and ACKNOWLEDGED while allowing PENDING SENT FAILED updates`() = runTest {
        val db = openDb()
        try {
            val dao = db.sosPacketDao()
            val repo = SosRepositoryImpl(dao, localKeyProvider)

            val pendingPacket = SosPacketData(
                uuid = "dao-guard-pending",
                senderId = localKeyProvider.deviceId,
                emergencyType = SosPacketData.EmergencyType.MEDICAL,
                severity = 5,
                message = "Test guard",
                timestamp = 1_750_000_000L,
                status = SosPacketData.SosStatus.PENDING
            )
            assertTrue(repo.enqueueSos(pendingPacket))

            // PENDING -> SENT -> FAILED -> SENT transitions succeed via guarded update
            repo.updateSosStatus("dao-guard-pending", SosPacketData.SosStatus.SENT)
            assertEquals("SENT", dao.getByUuid("dao-guard-pending")?.status)
            repo.updateSosStatus("dao-guard-pending", SosPacketData.SosStatus.FAILED)
            assertEquals("FAILED", dao.getByUuid("dao-guard-pending")?.status)
            assertNotNull("Unsynced FAILED row must remain recoverable", dao.getActiveLocal(localKeyProvider.deviceId))
            repo.updateSosStatus("dao-guard-pending", SosPacketData.SosStatus.SENT)
            assertEquals("SENT", dao.getByUuid("dao-guard-pending")?.status)

            // Promote to DELIVERED -> guarded updates must NOT overwrite DELIVERED
            dao.markCloudSynced("dao-guard-pending")
            dao.updateStatus("dao-guard-pending", "DELIVERED")
            repo.updateSosStatus("dao-guard-pending", SosPacketData.SosStatus.SENT)
            repo.updateSosStatus("dao-guard-pending", SosPacketData.SosStatus.FAILED)
            assertEquals("DELIVERED", dao.getByUuid("dao-guard-pending")?.status)

            // ACKNOWLEDGED is also terminal against SENT/FAILED overwrites
            val ackedPacket = pendingPacket.copy(uuid = "dao-guard-acked", timestamp = 1_750_000_100L)
            assertTrue(repo.enqueueSos(ackedPacket))
            assertTrue(repo.acknowledgeSos("dao-guard-acked"))
            repo.updateSosStatus("dao-guard-acked", SosPacketData.SosStatus.SENT)
            repo.updateSosStatus("dao-guard-acked", SosPacketData.SosStatus.FAILED)
            assertEquals("ACKNOWLEDGED", dao.getByUuid("dao-guard-acked")?.status)
        } finally {
            db.close()
        }
    }

    @Test
    fun `getActiveLocal recovers unsynced FAILED rows and skips cloudSynced FAILED rows`() = runTest {
        val db = openDb()
        try {
            val dao = db.sosPacketDao()
            val repo = SosRepositoryImpl(dao, localKeyProvider)
            val sos = SosPacketData(
                uuid = "dao-failed-recovery",
                senderId = localKeyProvider.deviceId,
                emergencyType = SosPacketData.EmergencyType.FIRE,
                severity = 4,
                message = "Offline failure",
                timestamp = 1_750_000_200L,
                status = SosPacketData.SosStatus.FAILED
            )
            assertTrue(repo.enqueueSos(sos))

            assertEquals("dao-failed-recovery", dao.getActiveLocal(localKeyProvider.deviceId)?.uuid)

            dao.markCloudSynced("dao-failed-recovery")
            assertEquals(null, dao.getActiveLocal(localKeyProvider.deviceId))
        } finally {
            db.close()
        }
    }

    @Test
    fun `deleteOldest skips cloudSynced=0 and active PENDING or SENT rows`() = runTest {
        val db = openDb()
        try {
            val dao = db.sosPacketDao()
            val repo = SosRepositoryImpl(dao, localKeyProvider)

            repo.enqueueSos(
                SosPacketData(
                    uuid = "sos-unsynced-oldest",
                    senderId = "remote-peer",
                    emergencyType = SosPacketData.EmergencyType.TRAPPED,
                    severity = 5,
                    timestamp = 100L,
                    status = SosPacketData.SosStatus.RELAYED
                )
            )
            repo.enqueueSos(
                SosPacketData(
                    uuid = "sos-active-pending",
                    senderId = localKeyProvider.deviceId,
                    emergencyType = SosPacketData.EmergencyType.MEDICAL,
                    severity = 5,
                    timestamp = 200L,
                    status = SosPacketData.SosStatus.PENDING
                )
            )
            dao.markCloudSynced("sos-active-pending")

            repo.enqueueSos(
                SosPacketData(
                    uuid = "sos-active-sent",
                    senderId = localKeyProvider.deviceId,
                    emergencyType = SosPacketData.EmergencyType.FIRE,
                    severity = 5,
                    timestamp = 300L,
                    status = SosPacketData.SosStatus.SENT
                )
            )
            dao.markCloudSynced("sos-active-sent")

            repo.enqueueSos(
                SosPacketData(
                    uuid = "sos-synced-delivered",
                    senderId = "remote-peer",
                    emergencyType = SosPacketData.EmergencyType.OTHER,
                    severity = 3,
                    timestamp = 400L,
                    status = SosPacketData.SosStatus.DELIVERED
                )
            )
            dao.markCloudSynced("sos-synced-delivered")

            dao.deleteOldest(2)

            assertNotNull("Unsynced row must not be deleted", dao.getByUuid("sos-unsynced-oldest"))
            assertNotNull("Active PENDING row must not be deleted", dao.getByUuid("sos-active-pending"))
            assertNotNull("Active SENT row must not be deleted", dao.getByUuid("sos-active-sent"))
            assertEquals("Only synced terminal DELIVERED row should be eligible", null, dao.getByUuid("sos-synced-delivered"))
        } finally {
            db.close()
        }
    }

    @Test
    fun `ACK stages progress monotonically from QUEUED to HOP_ACKED to GATEWAY_ACKED to RESPONDER_ACKED`() = runTest {
        val db = openDb()
        try {
            val dao = db.sosPacketDao()
            val repo = SosRepositoryImpl(dao, localKeyProvider)

            val meshSos = SosPacketData(
                uuid = "ack-stage-mesh-1",
                senderId = localKeyProvider.deviceId,
                emergencyType = SosPacketData.EmergencyType.MEDICAL,
                severity = 5,
                timestamp = 1_750_010_000L,
                status = SosPacketData.SosStatus.PENDING
            )
            assertTrue(repo.enqueueSos(meshSos))
            assertEquals(SosPacketData.AckStage.QUEUED, repo.getSosByUuid("ack-stage-mesh-1")?.ackStage)

            // 1. Hop-ACK from mesh peer
            assertTrue(repo.recordHopAck("ack-stage-mesh-1", 1_750_010_100L))
            val hopAcked = repo.getSosByUuid("ack-stage-mesh-1")!!
            assertEquals(SosPacketData.AckStage.HOP_ACKED, hopAcked.ackStage)
            assertEquals(1_750_010_100L, hopAcked.hopAckAt)
            assertEquals(null, hopAcked.gatewayAckAt)

            // 2. Gateway-ACK from cloud receipt
            assertTrue(repo.recordGatewayAck("ack-stage-mesh-1", 1_750_010_200L))
            val gwAcked = repo.getSosByUuid("ack-stage-mesh-1")!!
            assertEquals(SosPacketData.AckStage.GATEWAY_ACKED, gwAcked.ackStage)
            assertEquals(1_750_010_100L, gwAcked.hopAckAt)
            assertEquals(1_750_010_200L, gwAcked.gatewayAckAt)

            // 3. Responder-ACK from command downlink
            assertTrue(repo.recordResponderAck("ack-stage-mesh-1", 1_750_010_300L))
            // Late Hop-ACK or Gateway-ACK must never downgrade RESPONDED or overwrite timestamps
            repo.recordHopAck("ack-stage-mesh-1", 9_999L)
            repo.recordGatewayAck("ack-stage-mesh-1", 9_999L)
            val respAcked = repo.getSosByUuid("ack-stage-mesh-1")!!
            assertEquals(SosPacketData.AckStage.RESPONDER_ACKED, respAcked.ackStage)
            assertEquals(SosPacketData.SosStatus.RESPONDED, respAcked.status)
            assertEquals(1_750_010_100L, respAcked.hopAckAt)
            assertEquals(1_750_010_200L, respAcked.gatewayAckAt)
            assertEquals(1_750_010_300L, respAcked.responderAckAt)

            // Direct cellular Gateway-ACK without mesh Hop-ACK preserves hopAckAt = null
            val directSos = meshSos.copy(uuid = "ack-stage-direct-2")
            assertTrue(repo.enqueueSos(directSos))
            assertTrue(repo.recordGatewayAck("ack-stage-direct-2", 1_750_010_400L))
            val directGw = repo.getSosByUuid("ack-stage-direct-2")!!
            assertEquals(SosPacketData.AckStage.GATEWAY_ACKED, directGw.ackStage)
            assertEquals(null, directGw.hopAckAt)
            assertEquals(1_750_010_400L, directGw.gatewayAckAt)
        } finally {
            db.close()
        }
    }
}
