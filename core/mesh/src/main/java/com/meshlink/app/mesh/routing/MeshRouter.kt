package com.meshlink.app.mesh.routing

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.util.Base64
import com.meshlink.app.crypto.cipher.EciesService
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.session.SessionKeyStore
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.MeshPacket.PacketType
import com.meshlink.app.domain.model.Message
import com.meshlink.app.domain.model.NodeStatus
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.MessageRepository
import com.meshlink.app.domain.repository.PendingMessageRepository
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.domain.repository.SosRepository
import com.meshlink.app.domain.repository.UserProfileManager
import com.meshlink.app.mesh.transport.TransportType
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

/**
 * Core mesh routing engine — pure logic, no Nearby transport calls.
 *
 * [NearbyRepositoryImpl] calls [route] for every incoming packet and [buildAndRoute] for
 * every outgoing message, then acts on the returned [RoutingResult].
 *
 * Routing algorithm:
 *   1. Deduplication   — [SeenMessageCache] drops packets we've already forwarded.
 *   2. TTL check       — drop if hopCount >= maxHops.
 *   3. Local delivery  — if finalDestId == myDeviceId (or broadcast), decrypt and deliver.
 *   4. Forwarding      — if route exists in [RoutingTable], unicast to next hop;
 *                        otherwise flood to all connected peers except the sender.
 *   5. Store-and-fwd   — if no peers available at all, enqueue in [PendingMessageRepository].
 *
 * State & coroutine ownership:
 * - [isNearbyCached], [isMeshtasticCached]: `@Volatile` fields updated on [routerScope]
 *   (`Dispatchers.Default + SupervisorJob()`) collecting [settingsRepository].
 * - [heartbeatLastSeen]: `ConcurrentHashMap<String, Long>` mutated/read on [Dispatchers.IO]
 *   inside [route].
 * - [beaconCorrelator]: per-router [SosBeaconCorrelator] holding thread-safe beacon tracking
 *   collections accessed on [Dispatchers.IO] inside [route].
 */
@Singleton
class MeshRouter(
    @ApplicationContext private val context: Context,
    @Named("localDeviceId") private val myDeviceId: String,
    private val routingTable: RoutingTable,
    private val seenMessageCache: SeenMessageCache,
    private val encryptionService: EncryptionService,
    private val eciesService: EciesService,
    private val sessionKeyStore: SessionKeyStore,
    private val messageRepository: MessageRepository,
    private val deviceRepository: DeviceRepository,
    private val pendingMessageRepository: PendingMessageRepository,
    private val userProfileManager: UserProfileManager,
    seenBeaconCache: SeenMessageCache = SeenMessageCache(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val settingsRepository: SettingsRepository? = null,
    private val sosRepository: SosRepository? = null,
    private val onReplayDropped: ((MeshPacket) -> Unit)? = null
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @Named("localDeviceId") myDeviceId: String,
        routingTable: RoutingTable,
        seenMessageCache: SeenMessageCache,
        encryptionService: EncryptionService,
        eciesService: EciesService,
        sessionKeyStore: SessionKeyStore,
        messageRepository: MessageRepository,
        deviceRepository: DeviceRepository,
        pendingMessageRepository: PendingMessageRepository,
        userProfileManager: UserProfileManager,
        settingsRepository: SettingsRepository,
        sosRepository: SosRepository
    ) : this(
        context = context,
        myDeviceId = myDeviceId,
        routingTable = routingTable,
        seenMessageCache = seenMessageCache,
        encryptionService = encryptionService,
        eciesService = eciesService,
        sessionKeyStore = sessionKeyStore,
        messageRepository = messageRepository,
        deviceRepository = deviceRepository,
        pendingMessageRepository = pendingMessageRepository,
        userProfileManager = userProfileManager,
        seenBeaconCache = SeenMessageCache(),
        clock = { System.currentTimeMillis() },
        settingsRepository = settingsRepository,
        sosRepository = sosRepository
    )

    private val notificationManager: NotificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    @Volatile private var isNearbyCached: Boolean = true

    @Volatile private var isMeshtasticCached: Boolean = false
    private val routerScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    /** Rate-limit table: peerDeviceId -> timestamp of last accepted heartbeat. */
    private val heartbeatLastSeen = ConcurrentHashMap<String, Long>()

    private val queueCoordinator = PendingQueueCoordinator(
        myDeviceId = myDeviceId,
        routingTable = routingTable,
        messageRepository = messageRepository,
        pendingMessageRepository = pendingMessageRepository,
        clock = clock
    )

    private val beaconCorrelator = SosBeaconCorrelator(
        seenBeaconCache = seenBeaconCache,
        messageRepository = messageRepository,
        clock = clock
    )

    private val packetProcessor = IncomingPacketProcessor(
        context = context,
        myDeviceId = myDeviceId,
        notificationManager = notificationManager,
        routingTable = routingTable,
        eciesService = eciesService,
        messageRepository = messageRepository,
        deviceRepository = deviceRepository,
        sosRepository = sosRepository,
        queueCoordinator = queueCoordinator,
        clock = clock
    )

    init {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val channel = NotificationChannel("sos_channel", "Emergency SOS", NotificationManager.IMPORTANCE_HIGH)
            channel.description = "Emergency SOS alerts from nearby peers"
            notificationManager.createNotificationChannel(channel)
        }

        settingsRepository?.let { settings ->
            routerScope.launch {
                settings.useNearby.collect { isNearbyCached = it }
            }
            routerScope.launch {
                settings.useMeshtastic.collect { isMeshtasticCached = it }
            }
        }
    }

    private val isNearbyActive: Boolean
        get() = (settingsRepository?.useNearby as? StateFlow<Boolean>)?.value ?: isNearbyCached

    private val isMeshtasticActive: Boolean
        get() = (settingsRepository?.useMeshtastic as? StateFlow<Boolean>)?.value ?: isMeshtasticCached

    companion object {
        /** Bounded pending outbox capacity to avoid unbounded SQLite growth; lower-priority items evict first. */
        const val MAX_PENDING_QUEUE_SIZE = 100

        /** Minimum interval between accepted heartbeats from any single peer (anti-flood). */
        private const val HEARTBEAT_MIN_INTERVAL_MS = 5_000L

        /** Maximum number of unverified beacon alert records kept in memory to prevent exhaustion. */
        const val MAX_UNVERIFIED_BEACONS = 100

        /** Minimum interval between unverified beacon alerts from the same source hash (anti-flood). */
        const val BEACON_MIN_INTERVAL_PER_SOURCE_MS = 2_000L

        /** Sliding window limit: maximum unverified beacon alerts processed globally per minute. */
        const val MAX_BEACONS_PER_MINUTE_GLOBAL = 30
    }

    data class AuthenticatedSosRecord(
        val messageId: String,
        val originId: String,
        val beaconKey: String?,
        val timestamp: Long
    )

    data class UnverifiedBeaconRecord(
        val messageId: String,
        val deviceHash: Int,
        val timestamp: Long
    )

    /**
     * Process an incoming [packet] received from [fromEndpointId].
     *
     * @param fromEndpointId Nearby endpointId of the immediate sender (one hop back).
     * @param packet The deserialized [MeshPacket].
     * @param connectedPeers Current snapshot of endpointId -> peerDeviceId for all CONNECTED peers.
     */
    suspend fun route(fromEndpointId: String, packet: MeshPacket, connectedPeers: Map<String, String>): RoutingResult =
        withContext(Dispatchers.IO) {
            if (fromEndpointId == "sos-beacon") {
                return@withContext beaconCorrelator.processIncomingBeacon(packet) { unverifiedPacket ->
                    packetProcessor.decryptAndPersist(unverifiedPacket)
                }
            }

            if (!acceptIncomingPacket(packet)) {
                return@withContext RoutingResult.Drop
            }

            val isForMe = packet.finalDestId == myDeviceId
            val isBroadcast = packet.isBroadcast
            val needForward = !isForMe

            val localMessage = if (isForMe || isBroadcast) {
                packetProcessor.decryptAndPersist(packet)
            } else {
                null
            }

            if (packet.type == PacketType.SOS) {
                beaconCorrelator.recordAndMergeAuthenticatedSos(packet)
            }

            val forwardTargets = mutableListOf<ForwardTarget>()
            if (needForward || isBroadcast) {
                forwardTargets.addAll(
                    queueCoordinator.buildForwardTargets(
                        packet = packet,
                        fromEndpointId = fromEndpointId,
                        connectedPeers = connectedPeers,
                        isForMe = isForMe
                    )
                )
            }

            addAckTargetIfNeeded(packet, isForMe, connectedPeers, forwardTargets)

            RoutingResult.Processed(
                localMessage = localMessage,
                forwardTargets = forwardTargets
            )
        }

    /**
     * Encrypt and route an outgoing message from the local device.
     */
    suspend fun buildAndRoute(
        finalDestDeviceId: String,
        plaintext: String,
        connectedPeers: Map<String, String>,
        timestamp: Long = System.currentTimeMillis()
    ): RoutingResult = withContext(Dispatchers.IO) {
        val plaintextBytes = plaintext.toByteArray(Charsets.UTF_8)
        val messageId = UUID.randomUUID().toString()
        val localDisplayName = userProfileManager.getDisplayName()

        val useNearby = isNearbyActive
        val useMeshtastic = isMeshtasticActive

        val directResult = tryDirectSessionChat(
            finalDestDeviceId = finalDestDeviceId,
            plaintextBytes = plaintextBytes,
            messageId = messageId,
            localDisplayName = localDisplayName,
            connectedPeers = connectedPeers,
            useNearby = useNearby,
            timestamp = timestamp
        )
        if (directResult != null) return@withContext directResult

        val destDevice = deviceRepository.getDeviceById(finalDestDeviceId)
            ?: run {
                Timber.w("MeshRouter: unknown destination $finalDestDeviceId — no public key stored")
                return@withContext RoutingResult.UnknownDestination(finalDestDeviceId)
            }

        routeEciesChat(
            finalDestDeviceId = finalDestDeviceId,
            destPublicKey = destDevice.publicKey,
            plaintextBytes = plaintextBytes,
            messageId = messageId,
            localDisplayName = localDisplayName,
            connectedPeers = connectedPeers,
            useNearby = useNearby,
            useMeshtastic = useMeshtastic,
            timestamp = timestamp
        )
    }

    /**
     * Build a [PacketType.BROADCAST] packet originating from this device and flood it.
     */
    fun buildBroadcast(content: String, connectedPeers: Map<String, String>): RoutingResult {
        val messageId = UUID.randomUUID().toString()
        seenMessageCache.markSeen(messageId)

        val packet = MeshPacket(
            senderId = myDeviceId,
            receiverId = MeshPacket.BROADCAST_DEST,
            content = content,
            timestamp = System.currentTimeMillis(),
            type = PacketType.BROADCAST,
            messageId = messageId,
            originId = myDeviceId,
            finalDestId = MeshPacket.BROADCAST_DEST,
            hopCount = 0,
            maxHops = 10,
            senderName = userProfileManager.getDisplayName()
        )

        return RoutingResult.Processed(
            localMessage = null,
            forwardTargets = buildChannelBroadcastTargets(packet, connectedPeers)
        )
    }

    fun buildSos(content: String, connectedPeers: Map<String, String>): RoutingResult {
        val parsedId = try {
            JSONObject(content).optString("uuid").ifEmpty { null }
        } catch (_: Exception) {
            null
        }
        val messageId = parsedId ?: UUID.randomUUID().toString()
        seenMessageCache.markSeen(messageId)

        val packet = MeshPacket(
            senderId = myDeviceId,
            receiverId = MeshPacket.BROADCAST_DEST,
            content = content,
            timestamp = System.currentTimeMillis(),
            type = PacketType.SOS,
            messageId = messageId,
            originId = myDeviceId,
            finalDestId = MeshPacket.BROADCAST_DEST,
            hopCount = 0,
            maxHops = 10,
            priority = 10,
            senderName = userProfileManager.getDisplayName()
        )

        val msg = Message(
            id = messageId,
            senderId = myDeviceId,
            receiverId = MeshPacket.BROADCAST_DEST,
            ciphertext = content.toByteArray(Charsets.UTF_8),
            timestamp = packet.timestamp,
            delivered = false,
            senderName = packet.senderName,
            status = 1,
            isSos = true
        )
        runBlocking {
            messageRepository.insertMessage(msg)
            queueCoordinator.enqueuePending(packet, MeshPacket.BROADCAST_DEST, packet.timestamp)
        }

        return RoutingResult.Processed(
            localMessage = null,
            forwardTargets = buildChannelBroadcastTargets(packet, connectedPeers)
        )
    }

    fun buildHeartbeat(battery: Int, connectedPeers: Map<String, String>): RoutingResult {
        val messageId = UUID.randomUUID().toString()
        seenMessageCache.markSeen(messageId)

        val neighbors = routingTable.getDirectNeighbors()
        val json = JSONObject()
        json.put("battery", battery)
        val arr = JSONArray()
        neighbors.forEach { arr.put(it) }
        json.put("neighbors", arr)

        val packet = MeshPacket(
            senderId = myDeviceId,
            receiverId = MeshPacket.BROADCAST_DEST,
            content = json.toString(),
            timestamp = System.currentTimeMillis(),
            type = PacketType.HEARTBEAT,
            messageId = messageId,
            originId = myDeviceId,
            finalDestId = MeshPacket.BROADCAST_DEST,
            hopCount = 0,
            // Only propagate 1-2 hops to save battery
            maxHops = 2,
            priority = 0,
            senderName = userProfileManager.getDisplayName()
        )

        val targets = connectedPeers.keys.map { ep -> ForwardTarget(ep, packet) }
        return RoutingResult.Processed(localMessage = null, forwardTargets = targets)
    }

    fun buildLocationSync(content: String, connectedPeers: Map<String, String>): RoutingResult {
        val messageId = UUID.randomUUID().toString()
        seenMessageCache.markSeen(messageId)

        val packet = MeshPacket(
            senderId = myDeviceId,
            receiverId = MeshPacket.BROADCAST_DEST,
            content = content,
            timestamp = System.currentTimeMillis(),
            type = PacketType.LOCATION_SYNC,
            messageId = messageId,
            originId = myDeviceId,
            finalDestId = MeshPacket.BROADCAST_DEST,
            hopCount = 0,
            // Location events have lower TTL to prevent stale flooding
            maxHops = 5,
            priority = 2,
            senderName = userProfileManager.getDisplayName()
        )

        val targets = connectedPeers.keys.map { ep -> ForwardTarget(ep, packet) }
        return RoutingResult.Processed(localMessage = null, forwardTargets = targets)
    }

    /**
     * Build a [PacketType.STATUS_UPDATE] packet to announce this node's role and resources.
     */
    fun buildStatusUpdate(nodeStatus: NodeStatus, connectedPeers: Map<String, String>): RoutingResult {
        val messageId = UUID.randomUUID().toString()
        seenMessageCache.markSeen(messageId)

        routingTable.updateNodeStatus(nodeStatus)

        val packet = MeshPacket(
            senderId = myDeviceId,
            receiverId = MeshPacket.BROADCAST_DEST,
            content = nodeStatus.toJson(),
            timestamp = System.currentTimeMillis(),
            type = PacketType.STATUS_UPDATE,
            messageId = messageId,
            originId = myDeviceId,
            finalDestId = MeshPacket.BROADCAST_DEST,
            hopCount = 0,
            maxHops = 5,
            priority = 1,
            senderName = userProfileManager.getDisplayName()
        )

        val targets = connectedPeers.keys.map { ep -> ForwardTarget(ep, packet) }
        return RoutingResult.Processed(localMessage = null, forwardTargets = targets)
    }

    /**
     * Called when a new peer connects. Returns [ForwardTarget]s for any queued messages
     * that can now be delivered via the newly connected peers.
     */
    suspend fun flushPendingQueue(connectedPeers: Map<String, String>): List<ForwardTarget> = withContext(Dispatchers.IO) {
        queueCoordinator.flushPendingQueue(connectedPeers)
    }

    /** Removes a targeted queued message from `pending_messages` only after transport dispatch succeeds. */
    suspend fun confirmPendingDispatched(pendingId: String, messageId: String) {
        queueCoordinator.confirmPendingDispatched(pendingId, messageId)
    }

    private fun acceptIncomingPacket(packet: MeshPacket): Boolean {
        val isCritical = packet.type == PacketType.SOS || packet.priority >= 10
        if (seenMessageCache.isAlreadySeen(packet.messageId, isCritical)) {
            Timber.d("MeshRouter: DROP duplicate messageId=${packet.messageId}")
            onReplayDropped?.invoke(packet)
            return false
        }
        seenMessageCache.markSeen(packet.messageId)

        if (packet.type == PacketType.HEARTBEAT) {
            val now = System.currentTimeMillis()
            val lastSeen = heartbeatLastSeen[packet.originId] ?: 0L
            if (now - lastSeen < HEARTBEAT_MIN_INTERVAL_MS) {
                Timber.w("MeshRouter: Rate-limiting HEARTBEAT flood from ${packet.originId}")
                return false
            }
            heartbeatLastSeen[packet.originId] = now
        }

        if (packet.routeHistory.contains(myDeviceId)) {
            Timber.d("MeshRouter: DROP routing loop detected — myDeviceId already in routeHistory: ${packet.routeHistory}")
            return false
        }

        if (packet.hopCount >= packet.maxHops) {
            Timber.d("MeshRouter: DROP TTL exceeded hopCount=${packet.hopCount} maxHops=${packet.maxHops}")
            return false
        }

        return true
    }

    private suspend fun addAckTargetIfNeeded(
        packet: MeshPacket,
        isForMe: Boolean,
        connectedPeers: Map<String, String>,
        forwardTargets: MutableList<ForwardTarget>
    ) {
        val isSosFromPeer = packet.type == PacketType.SOS && packet.originId != myDeviceId
        val shouldAckDirect = isForMe && packet.type != PacketType.ACK && packet.type != PacketType.BROADCAST
        if (!shouldAckDirect && !isSosFromPeer) {
            return
        }
        val ackPacket = MeshPacket(
            senderId = myDeviceId,
            receiverId = packet.originId,
            content = packet.messageId,
            timestamp = System.currentTimeMillis(),
            type = PacketType.ACK,
            originId = myDeviceId,
            finalDestId = packet.originId,
            hopCount = 0,
            maxHops = 10,
            priority = if (packet.type == PacketType.SOS) 10 else 1
        )
        val nextHop = queueCoordinator.findNextHop(packet.originId, connectedPeers)
        if (nextHop != null) {
            forwardTargets.add(ForwardTarget(nextHop, ackPacket))
        } else {
            queueCoordinator.enqueuePending(ackPacket, packet.originId, System.currentTimeMillis())
        }
    }

    private suspend fun tryDirectSessionChat(
        finalDestDeviceId: String,
        plaintextBytes: ByteArray,
        messageId: String,
        localDisplayName: String,
        connectedPeers: Map<String, String>,
        useNearby: Boolean,
        timestamp: Long
    ): RoutingResult? {
        val directEndpoint = if (useNearby) {
            connectedPeers.entries.firstOrNull { it.value == finalDestDeviceId }?.key
        } else {
            null
        } ?: return null
        val sessionKey = sessionKeyStore.getSessionKey(directEndpoint) ?: return null

        val encryptedBytes = encryptionService.encrypt(plaintextBytes, sessionKey)
        val encryptedContent = Base64.encodeToString(encryptedBytes, Base64.NO_WRAP)

        val packet = MeshPacket(
            senderId = myDeviceId,
            receiverId = finalDestDeviceId,
            content = encryptedContent,
            timestamp = timestamp,
            type = PacketType.CHAT,
            messageId = messageId,
            originId = myDeviceId,
            finalDestId = finalDestDeviceId,
            hopCount = 0,
            maxHops = 7,
            senderName = localDisplayName
        )

        messageRepository.insertMessage(
            Message(
                id = messageId,
                senderId = myDeviceId,
                receiverId = finalDestDeviceId,
                ciphertext = plaintextBytes,
                timestamp = timestamp,
                delivered = false,
                senderName = localDisplayName,
                // 1 = SENT to network
                status = 1
            )
        )

        seenMessageCache.markSeen(messageId)
        return RoutingResult.Processed(
            localMessage = null,
            forwardTargets = listOf(ForwardTarget(directEndpoint, packet, TransportType.NEARBY))
        )
    }

    private suspend fun routeEciesChat(
        finalDestDeviceId: String,
        destPublicKey: ByteArray,
        plaintextBytes: ByteArray,
        messageId: String,
        localDisplayName: String,
        connectedPeers: Map<String, String>,
        useNearby: Boolean,
        useMeshtastic: Boolean,
        timestamp: Long
    ): RoutingResult {
        val eciesContent = eciesService.encryptToBase64(plaintextBytes, destPublicKey)
        val packet = MeshPacket(
            senderId = myDeviceId,
            // Will be updated per-hop by forwarder
            receiverId = finalDestDeviceId,
            content = eciesContent,
            timestamp = timestamp,
            type = PacketType.ROUTED_CHAT,
            messageId = messageId,
            originId = myDeviceId,
            finalDestId = finalDestDeviceId,
            hopCount = 0,
            maxHops = 7,
            senderName = localDisplayName
        )

        val forwardTargets = if (useNearby) {
            queueCoordinator.buildForwardTargets(
                packet = packet,
                fromEndpointId = null,
                connectedPeers = connectedPeers,
                isForMe = false
            ).toMutableList()
        } else {
            mutableListOf()
        }

        if (useMeshtastic && forwardTargets.isEmpty()) {
            forwardTargets.add(ForwardTarget("meshtastic", packet, TransportType.MESHTASTIC))
        }

        val initialStatus = if (forwardTargets.isEmpty()) 0 else 1
        messageRepository.insertMessage(
            Message(
                id = messageId,
                senderId = myDeviceId,
                receiverId = finalDestDeviceId,
                ciphertext = plaintextBytes,
                timestamp = timestamp,
                delivered = false,
                senderName = localDisplayName,
                routeHistory = packet.routeHistory,
                status = initialStatus
            )
        )

        seenMessageCache.markSeen(messageId)

        if (forwardTargets.isEmpty()) {
            queueCoordinator.enqueuePending(packet, finalDestDeviceId, timestamp)
            return RoutingResult.Queued(messageId)
        }

        return RoutingResult.Processed(
            localMessage = null,
            forwardTargets = forwardTargets
        )
    }

    private fun buildChannelBroadcastTargets(packet: MeshPacket, connectedPeers: Map<String, String>): List<ForwardTarget> {
        val targets = mutableListOf<ForwardTarget>()
        if (isNearbyActive) {
            targets.addAll(
                connectedPeers.keys.map { ep -> ForwardTarget(ep, packet, TransportType.NEARBY) }
            )
        }
        if (isMeshtasticActive) {
            targets.add(ForwardTarget("meshtastic", packet, TransportType.MESHTASTIC))
        }
        return targets
    }
}
