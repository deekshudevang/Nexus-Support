package com.meshlink.app.mesh.routing

import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.MeshPacket.PacketType
import com.meshlink.app.domain.model.PendingMessage
import com.meshlink.app.domain.repository.MessageRepository
import com.meshlink.app.domain.repository.PendingMessageRepository
import java.util.UUID
import timber.log.Timber

/**
 * Manages next-hop resolution, forward target planning, bounded store-and-forward
 * queueing (with P10+ SOS preemption/overflow protection), and ACK/dispatch dequeue.
 *
 * Holds no mutable in-memory collections; all suspend operations run under the
 * caller's [kotlinx.coroutines.Dispatchers.IO] (or `runBlocking` in `buildSos`) context.
 */
internal class PendingQueueCoordinator(
    private val myDeviceId: String,
    private val routingTable: RoutingTable,
    private val messageRepository: MessageRepository,
    private val pendingMessageRepository: PendingMessageRepository,
    private val clock: () -> Long
) {
    fun findNextHop(finalDestDeviceId: String, connectedPeers: Map<String, String>): String? {
        val directEp = connectedPeers.entries.firstOrNull { it.value == finalDestDeviceId }?.key
        if (directEp != null) return directEp

        val tableHopDeviceId = routingTable.getNextHop(finalDestDeviceId)
        if (tableHopDeviceId != null) {
            val tableHopEndpoint = connectedPeers.entries.firstOrNull { it.value == tableHopDeviceId }?.key
            if (tableHopEndpoint != null) return tableHopEndpoint
        }
        return null
    }

    suspend fun buildForwardTargets(
        packet: MeshPacket,
        fromEndpointId: String?,
        connectedPeers: Map<String, String>,
        isForMe: Boolean
    ): List<ForwardTarget> {
        val forwardedPacket = packet.copy(
            hopCount = packet.hopCount + 1,
            routeHistory = packet.routeHistory + myDeviceId,
            // We are the current hop sender
            senderId = myDeviceId
        )

        val targets = if (packet.isBroadcast) {
            connectedPeers.keys
                .filter { it != fromEndpointId }
                .map { ep -> ForwardTarget(ep, forwardedPacket) }
        } else {
            val nextHop = findNextHop(packet.finalDestId, connectedPeers)
            if (nextHop != null && nextHop != fromEndpointId) {
                listOf(ForwardTarget(nextHop, forwardedPacket))
            } else {
                connectedPeers.keys
                    .filter { it != fromEndpointId }
                    .map { ep -> ForwardTarget(ep, forwardedPacket) }
            }
        }

        if (targets.isEmpty() && !isForMe && packet.type != PacketType.SOS) {
            Timber.d("MeshRouter: no peers to forward to — packet will be lost")
        }

        if (targets.isEmpty() && shouldEnqueueRelayedSos(packet, forwardedPacket)) {
            enqueuePending(forwardedPacket, packet.finalDestId, clock())
        }

        return targets
    }

    suspend fun enqueuePending(packet: MeshPacket, targetDeviceId: String, now: Long) {
        val currentQueue = pendingMessageRepository.getAllPending()
        if (currentQueue.any {
                it.targetDeviceId == targetDeviceId &&
                    it.packetJson.toMeshPacketOrNull()?.messageId == packet.messageId
            }
        ) {
            return
        }
        if (currentQueue.size >= MeshRouter.MAX_PENDING_QUEUE_SIZE) {
            val victim = currentQueue.minWithOrNull(
                compareBy<PendingMessage> { it.priority }.thenBy { it.enqueuedAt }
            )
            if (victim != null && victim.priority < 10 && victim.priority <= packet.priority) {
                pendingMessageRepository.remove(victim.id)
                Timber.w(
                    "MeshRouter: Pending queue at capacity (${MeshRouter.MAX_PENDING_QUEUE_SIZE}); " +
                        "evicted id=${victim.id} (prio=${victim.priority})"
                )
            } else if (packet.priority >= 10) {
                Timber.w(
                    "MeshRouter: Pending queue full of protected P10+ SOS entries " +
                        "(${currentQueue.size}); allowing overflow for ${packet.messageId}"
                )
            } else {
                Timber.w(
                    "MeshRouter: Dropping low-priority packet ${packet.messageId} (prio=${packet.priority}); " +
                        "queue full of higher-priority traffic"
                )
                return
            }
        }
        pendingMessageRepository.enqueue(
            PendingMessage(
                id = UUID.randomUUID().toString(),
                packetJson = packet.toWireJson(),
                targetDeviceId = targetDeviceId,
                enqueuedAt = now,
                expiresAt = now + PENDING_TTL_MS,
                priority = packet.priority
            )
        )
        Timber.i("MeshRouter: queued pending message for $targetDeviceId prio=${packet.priority} (expires in 48h)")
    }

    suspend fun flushPendingQueue(connectedPeers: Map<String, String>): List<ForwardTarget> {
        val allPending = pendingMessageRepository.getAllPending()
        if (allPending.isEmpty()) return emptyList()

        val targets = mutableListOf<ForwardTarget>()
        for (pending in allPending) {
            val packet = pending.packetJson.toMeshPacketOrNull() ?: continue

            val nextHop = findNextHop(packet.finalDestId, connectedPeers)
            if (nextHop != null) {
                val refreshed = packet.copy(hopCount = 0)
                targets.add(ForwardTarget(nextHop, refreshed, pendingMessageId = pending.id))
                Timber.i("MeshRouter: flushing pending ${packet.messageId} -> $nextHop (awaiting transport send before dequeue)")
            } else if (packet.priority >= 10 || packet.type == PacketType.SOS) {
                // Epidemic Store-and-Forward: opportunistically hand critical packets to connected peers.
                val refreshed = packet.copy(hopCount = 0)
                connectedPeers.keys.forEach { ep ->
                    targets.add(ForwardTarget(ep, refreshed))
                }
                Timber.i("MeshRouter: epidemic forwarding for pending SOS ${packet.messageId}")
            }
        }
        return targets
    }

    suspend fun confirmPendingDispatched(pendingId: String, messageId: String) {
        pendingMessageRepository.remove(pendingId)
        messageRepository.updateMessageStatus(messageId, 1)
        Timber.i("MeshRouter: confirmed pending dispatch $messageId (pendingId=$pendingId)")
    }

    suspend fun clearPendingForAck(ackedMessageId: String) {
        val allPending = pendingMessageRepository.getAllPending()
        allPending.firstOrNull { it.packetJson.contains(ackedMessageId) }?.let {
            pendingMessageRepository.remove(it.id)
        }
    }

    private fun shouldEnqueueRelayedSos(original: MeshPacket, forwarded: MeshPacket): Boolean {
        if (original.type != PacketType.SOS || original.originId == myDeviceId) {
            return false
        }
        return forwarded.hopCount < forwarded.maxHops
    }

    companion object {
        private const val PENDING_TTL_MS = 48 * 60 * 60 * 1_000L
    }
}
