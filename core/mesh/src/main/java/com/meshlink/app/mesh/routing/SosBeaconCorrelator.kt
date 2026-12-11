package com.meshlink.app.mesh.routing

import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.Message
import com.meshlink.app.domain.repository.MessageRepository
import com.meshlink.app.mesh.routing.MeshRouter.AuthenticatedSosRecord
import com.meshlink.app.mesh.routing.MeshRouter.UnverifiedBeaconRecord
import com.meshlink.app.mesh.transport.SosBeaconCodec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject
import timber.log.Timber

/**
 * Handles Path A (unauthenticated BLE SOS beacon) rate limiting and bidirectional
 * deduplication/merge correlation against authenticated mesh SOS alerts.
 *
 * State ownership:
 * - [beaconLastSeenPerSource], [globalBeaconTimestamps], [activeAuthenticatedSos],
 *   and [unverifiedBeaconAlerts] are thread-safe collections owned per [MeshRouter]
 *   instance and mutated/read on [kotlinx.coroutines.Dispatchers.IO] coroutines
 *   entering `MeshRouter.route`.
 */
internal class SosBeaconCorrelator(
    private val seenBeaconCache: SeenMessageCache,
    private val messageRepository: MessageRepository,
    private val clock: () -> Long
) {
    private val beaconLastSeenPerSource = ConcurrentHashMap<Int, Long>()
    private val globalBeaconTimestamps = ConcurrentLinkedQueue<Long>()
    private val activeAuthenticatedSos = CopyOnWriteArrayList<AuthenticatedSosRecord>()
    private val unverifiedBeaconAlerts = CopyOnWriteArrayList<UnverifiedBeaconRecord>()

    suspend fun processIncomingBeacon(packet: MeshPacket, decryptAndPersist: suspend (MeshPacket) -> Message?): RoutingResult {
        if (seenBeaconCache.isAlreadySeen(packet.messageId, isCritical = true)) {
            Timber.d("MeshRouter: DROP duplicate beacon messageId=${packet.messageId}")
            return RoutingResult.Drop
        }

        val parts = packet.messageId.split("-")
        val idHash = if (parts.size >= 2) parts[1].toIntOrNull() ?: 0 else 0
        val beaconDeviceHash = packet.originId.toIntOrNull() ?: idHash

        val now = clock()
        if (!allowBeaconRate(beaconDeviceHash, now)) {
            return RoutingResult.Drop
        }

        seenBeaconCache.markSeen(packet.messageId)
        pruneExpiredRecords(now)

        val matchingAuth = activeAuthenticatedSos.filter { auth ->
            isBeaconMatchingAuth(auth, packet.messageId, beaconDeviceHash, idHash)
        }
        if (matchingAuth.size == 1) {
            Timber.i(
                "MeshRouter: Beacon ${packet.messageId} linked to authenticated alert ${matchingAuth.first().messageId}"
            )
            return RoutingResult.Processed(localMessage = null, forwardTargets = emptyList())
        }

        unverifiedBeaconAlerts.add(
            UnverifiedBeaconRecord(
                messageId = packet.messageId,
                deviceHash = beaconDeviceHash,
                timestamp = now
            )
        )

        val unverifiedPacket = packet.copy(senderName = UNVERIFIED_BEACON_SENDER)
        val localMessage = decryptAndPersist(unverifiedPacket)

        // Invariants: A beacon NEVER generates an ACK, and NEVER forwards/floods to mesh peers.
        return RoutingResult.Processed(
            localMessage = localMessage,
            forwardTargets = emptyList()
        )
    }

    suspend fun recordAndMergeAuthenticatedSos(packet: MeshPacket) {
        val beaconKey = try {
            JSONObject(packet.content).optString("beaconKey").ifEmpty { null }
        } catch (_: Exception) {
            null
        }

        val originHash = SosBeaconCodec.crc32(packet.originId.toByteArray())
        val authRecord = AuthenticatedSosRecord(
            messageId = packet.messageId,
            originId = packet.originId,
            beaconKey = beaconKey,
            timestamp = clock()
        )
        activeAuthenticatedSos.add(authRecord)

        if (beaconKey != null) {
            val candidateBeacons = unverifiedBeaconAlerts.filter { b ->
                b.messageId == beaconKey && b.deviceHash == originHash
            }
            val candidateAuthEvents = activeAuthenticatedSos.filter { a ->
                a.beaconKey == beaconKey && SosBeaconCodec.crc32(a.originId.toByteArray()) == originHash
            }
            // Only merge if exactly ONE beacon matches and exactly ONE auth event matches (unambiguous)
            if (candidateBeacons.size == 1 && candidateAuthEvents.size == 1) {
                val matchingBeacon = candidateBeacons.first()
                Timber.i(
                    "MeshRouter: Merging unverified beacon ${matchingBeacon.messageId} " +
                        "into authenticated SOS ${packet.messageId}"
                )
                messageRepository.deleteMessage(matchingBeacon.messageId)
                unverifiedBeaconAlerts.remove(matchingBeacon)
            }
        }
    }

    private fun allowBeaconRate(beaconDeviceHash: Int, now: Long): Boolean {
        val lastSeen = beaconLastSeenPerSource[beaconDeviceHash] ?: 0L
        if (now - lastSeen < MeshRouter.BEACON_MIN_INTERVAL_PER_SOURCE_MS) {
            Timber.w("MeshRouter: Rate-limiting beacon flood from deviceHash $beaconDeviceHash")
            return false
        }
        while (globalBeaconTimestamps.peek()?.let { now - it > GLOBAL_RATE_WINDOW_MS } == true) {
            globalBeaconTimestamps.poll()
        }
        if (globalBeaconTimestamps.size >= MeshRouter.MAX_BEACONS_PER_MINUTE_GLOBAL) {
            Timber.w("MeshRouter: Global beacon rate limit exceeded (${MeshRouter.MAX_BEACONS_PER_MINUTE_GLOBAL}/min)")
            return false
        }
        beaconLastSeenPerSource[beaconDeviceHash] = now
        globalBeaconTimestamps.add(now)
        return true
    }

    private fun pruneExpiredRecords(now: Long) {
        unverifiedBeaconAlerts.removeAll { now - it.timestamp > RECORD_EXPIRY_MS }
        while (unverifiedBeaconAlerts.size >= MeshRouter.MAX_UNVERIFIED_BEACONS) {
            unverifiedBeaconAlerts.removeAt(0)
        }
        activeAuthenticatedSos.removeAll { now - it.timestamp > RECORD_EXPIRY_MS }
    }

    private fun isBeaconMatchingAuth(auth: AuthenticatedSosRecord, beaconMessageId: String, beaconDeviceHash: Int, idHash: Int): Boolean {
        if (auth.beaconKey != beaconMessageId || beaconDeviceHash != idHash) {
            return false
        }
        return SosBeaconCodec.crc32(auth.originId.toByteArray()) == beaconDeviceHash
    }

    companion object {
        const val UNVERIFIED_BEACON_SENDER = "Unverified Nearby SOS"
        private const val GLOBAL_RATE_WINDOW_MS = 60_000L
        private const val RECORD_EXPIRY_MS = 10 * 60 * 1_000L
    }
}
