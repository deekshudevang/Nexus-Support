package com.meshlink.app.mesh.repository

import android.util.Base64
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.session.HandshakeManager
import com.meshlink.app.crypto.session.SessionKeyStore
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.DiscoveredDevice
import com.meshlink.app.domain.model.KnownDevice
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.MessageRepository
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.UserProfileManager
import com.meshlink.app.mesh.battery.AdaptiveScanController
import com.meshlink.app.mesh.battery.BatteryMonitor
import com.meshlink.app.mesh.routing.ForwardTarget
import com.meshlink.app.mesh.routing.MeshRouter
import com.meshlink.app.mesh.routing.RoutingResult
import com.meshlink.app.mesh.routing.RoutingTable
import com.meshlink.app.mesh.util.toBytes
import com.meshlink.app.mesh.util.toMeshPacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

@Singleton
class NearbyRepositoryImpl @Inject constructor(
    private val connectionsClient: ConnectionsClient,
    @Named("localDeviceId") private val localDeviceId: String,
    private val messageRepository: MessageRepository,
    private val deviceRepository: DeviceRepository,
    private val handshakeManager: HandshakeManager,
    private val encryptionService: EncryptionService,
    private val sessionKeyStore: SessionKeyStore,
    // Phase 4
    private val meshRouter: MeshRouter,
    private val routingTable: RoutingTable,
    // Phase 5: battery
    private val adaptiveScanController: AdaptiveScanController,
    private val batteryMonitor: BatteryMonitor,
    // User identity
    private val userProfileManager: UserProfileManager,
    // Phase 7: Meshtastic
    private val meshtasticTransport: com.meshlink.app.mesh.transport.MeshtasticTransport,
    // Phase 4: Location Sync
    private val locationSyncManager: com.meshlink.app.domain.repository.LocationSyncManager,
    // Phase 8: SOS
    private val sosBeaconAdvertiser: com.meshlink.app.mesh.transport.SosBeaconAdvertiser,
    private val sosNonceGenerator: com.meshlink.app.mesh.transport.SosNonceGenerator = com.meshlink.app.mesh.transport.SosNonceGenerator(),
    private val settingsRepository: com.meshlink.app.domain.repository.SettingsRepository? = null
) : NearbyRepository {

    companion object {
        private const val SERVICE_ID = "com.meshlink.app"
        private val     STRATEGY     = Strategy.P2P_CLUSTER
    }

    @Volatile private var scanningPaused = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)


    private val _discoveredDevices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    override val discoveredDevices: StateFlow<List<DiscoveredDevice>> = _discoveredDevices.asStateFlow()

    private val _connectionStates = MutableStateFlow<Map<String, ConnectionState>>(emptyMap())
    override val connectionStates: StateFlow<Map<String, ConnectionState>> = _connectionStates.asStateFlow()

    private val _incomingPackets = MutableSharedFlow<MeshPacket>(extraBufferCapacity = 64)
    override val incomingPackets: SharedFlow<MeshPacket> = _incomingPackets.asSharedFlow()

    override val scanStrategy = adaptiveScanController.scanStrategy

    override val graphFlow = routingTable.graphFlow
        .map { map ->
            map.mapValues { (_, links) ->
                links.mapValues { (_, link) ->
                    com.meshlink.app.domain.model.DomainLink(
                        source = link.source,
                        target = link.target,
                        battery = link.battery
                    )
                }
            }
        }
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyMap())

    @Volatile private var isAdvertising = false
    @Volatile private var isDiscovering = false

    /** deviceName → current live endpointId (names are stable, endpointIds change per reconnect) */
    private val nameToEndpointId = ConcurrentHashMap<String, String>()

    /**
     * Volatile Nearby endpointId → stable peer crypto deviceId.
     * Populated after ECDH handshake. Cleared on disconnect.
     */
    private val endpointIdToDeviceId = ConcurrentHashMap<String, String>()

    /** endpointId → epoch ms of last received packet/handshake/result */
    private val lastSeenTimestamps = ConcurrentHashMap<String, Long>()

    /** endpointId → epoch ms of transition to DISCONNECTED (for bounded cache pruning) */
    private val disconnectedTimestamps = ConcurrentHashMap<String, Long>()



    private val endpointDiscoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            Timber.d("Endpoint found: $endpointId name=${info.endpointName}")
            adaptiveScanController.onDeviceFound()  // Phase 5: reset to fast scan
            nameToEndpointId[info.endpointName] = endpointId
            _discoveredDevices.update { current ->
                val filtered = current.filter { it.name != info.endpointName }
                filtered + DiscoveredDevice(endpointId, info.endpointName)
            }
            _connectionStates.update { it + (endpointId to ConnectionState.DISCOVERED) }
            
            // Auto-connect to discovered peer (tie-breaker to prevent STATUS_ALREADY_CONNECTED_TO_ENDPOINT)
            val localName = userProfileManager.getDisplayName()
            if (localName > info.endpointName) {
                Timber.d("Initiating connection to ${info.endpointName} (tie-breaker won)")
                requestConnection(endpointId)
            } else if (localName < info.endpointName) {
                Timber.d("Waiting for ${info.endpointName} to initiate connection (tie-breaker lost)")
            } else {
                Timber.d("Names equal, initiating connection to ${info.endpointName}")
                requestConnection(endpointId)
            }
        }

        override fun onEndpointLost(endpointId: String) {
            Timber.d("Endpoint lost: $endpointId")
            _discoveredDevices.update { it.filter { d -> d.endpointId != endpointId } }
            nameToEndpointId.entries.removeIf { it.value == endpointId }
            // Only update state for peers that were not yet established.
            // CONNECTED/AUTHENTICATED peers use onDisconnected (data-plane) as the gate;
            // Nearby may fire onEndpointLost for advertising-plane churn while the
            // data channel is still alive.
            _connectionStates.update { states ->
                val current = states[endpointId]
                if (current == ConnectionState.DISCOVERED ||
                    current == ConnectionState.CONNECTING ||
                    current == ConnectionState.HANDSHAKING) {
                    states + (endpointId to ConnectionState.DISCONNECTED)
                } else {
                    states
                }
            }
        }
    }

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            val existingEndpoint = nameToEndpointId[info.endpointName]
            if (existingEndpoint != null && existingEndpoint != endpointId) {
                val state = _connectionStates.value[existingEndpoint]
                if (state == ConnectionState.CONNECTED || state == ConnectionState.CONNECTING) {
                    Timber.w("Rejecting duplicate connection from ${info.endpointName} (ep=$endpointId)")
                    connectionsClient.rejectConnection(endpointId)
                    return
                }
            }

            Timber.d("Connection initiated: $endpointId (${info.endpointName}), auto-accepting")
            _connectionStates.update { it + (endpointId to ConnectionState.CONNECTING) }
            connectionsClient.acceptConnection(endpointId, payloadCallback)
                .addOnFailureListener { e -> Timber.e(e, "acceptConnection failed for $endpointId") }
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (result.status.isSuccess) {
                Timber.d("Nearby link established to $endpointId — starting ECDH handshake")
                lastSeenTimestamps[endpointId] = System.currentTimeMillis()
                _connectionStates.update { it + (endpointId to ConnectionState.HANDSHAKING) }
                sendHandshakePacket(endpointId)
                scope.launch {
                    delay(500)
                    if (!isDiscovering) startDiscoveryInternal()
                }
            } else {
                Timber.w("Connection to $endpointId failed: ${result.status.statusMessage}")
                lastSeenTimestamps.remove(endpointId)
                disconnectedTimestamps[endpointId] = System.currentTimeMillis()
                _connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
                scheduleRestart()
            }
        }

        override fun onDisconnected(endpointId: String) {
            Timber.d("Disconnected from $endpointId")
            handshakeManager.clearSession(endpointId)
            val deviceId = endpointIdToDeviceId.remove(endpointId)
            if (deviceId != null) {
                routingTable.removeRoutesFor(deviceId)  // Phase 4: invalidate stale routes
            }
            nameToEndpointId.entries.removeIf { it.value == endpointId }
            lastSeenTimestamps.remove(endpointId)
            disconnectedTimestamps[endpointId] = System.currentTimeMillis()
            _connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
            
            // Wake up and immediately try to reconnect to any lost peers
            adaptiveScanController.onUserActive()
            if (!scanningPaused) {
                startAdvertisingInternal()
                startDiscoveryInternal()
            }
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            lastSeenTimestamps[endpointId] = System.currentTimeMillis()
            if (payload.type != Payload.Type.BYTES) return
            val bytes  = payload.asBytes() ?: return
            val packet = bytes.toMeshPacket() ?: return

            when (packet.type) {
                MeshPacket.PacketType.HANDSHAKE    -> handleHandshake(endpointId, packet)
                // All message types (CHAT, ROUTED_CHAT, BROADCAST, ACK, SOS) go through MeshRouter
                MeshPacket.PacketType.CHAT,
                MeshPacket.PacketType.ROUTED_CHAT,
                MeshPacket.PacketType.ACK,
                MeshPacket.PacketType.BROADCAST,
                MeshPacket.PacketType.SOS,
                MeshPacket.PacketType.STATUS_UPDATE,
                MeshPacket.PacketType.HEARTBEAT  -> handleRoutedPacket(endpointId, packet)
                MeshPacket.PacketType.LOCATION_SYNC -> {
                    // Send to MeshRouter to forward (if TTL > 0), then process locally
                    handleRoutedPacket(endpointId, packet)
                    scope.launch { locationSyncManager.processIncomingSync(packet.content, endpointIdToDeviceId[endpointId]) }
                }
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            if (update.status == PayloadTransferUpdate.Status.SUCCESS) {
                Timber.v("Payload delivered to $endpointId payloadId=${update.payloadId}")
            }
        }
    }


    init {
        // Battery heartbeat loop and periodic peer liveness/cleanup maintenance
        scope.launch {
            while (true) {
                delay(30_000L) // Broadcast heartbeat and check liveness every 30 seconds
                checkStalePeers()
                pruneDisconnectedEntries()
                if (getConnectedPeers().isNotEmpty()) {
                    val battery = batteryMonitor.getBatteryLevel()
                    val result = meshRouter.buildHeartbeat(battery, getConnectedPeers())
                    if (result is RoutingResult.Processed) {
                        result.forwardTargets.forEach { dispatchToNearby(it) }
                    }
                }
            }
        }

        // Scan Strategy Observer Loop
        scope.launch {
            adaptiveScanController.scanStrategy.collect { strategy ->
                when (strategy) {
                    com.meshlink.app.domain.model.ScanStrategy.PAUSED -> {
                        Timber.w("Scan strategy PAUSED due to low battery.")
                        if (isDiscovering) {
                            connectionsClient.stopDiscovery()
                            meshtasticTransport.stopScanning()
                            isDiscovering = false
                        }
                    }
                    com.meshlink.app.domain.model.ScanStrategy.INTERMITTENT -> {
                        // In intermittent mode, we can cycle on/off, but for simplicity
                        // we just rely on adaptiveScanController.nextRestartDelayMs in the start loop.
                        // Here we just ensure we resume if we were paused.
                        if (!isDiscovering) {
                            startAdvertisingAndDiscovery()
                        }
                    }
                    com.meshlink.app.domain.model.ScanStrategy.CONTINUOUS -> {
                        if (!isDiscovering) {
                            startAdvertisingAndDiscovery()
                        }
                    }
                }
            }
        }

        // Phase 7: Start Meshtastic BLE Scanner
        meshtasticTransport.startScanning()
        
        // Phase 8: Start SOS Beacon Scanner
        sosBeaconAdvertiser.startScanning()

        // Listen to SOS Beacons
        scope.launch {
            sosBeaconAdvertiser.detectedBeacons.collect { beacon ->
                val beaconJson = if (beacon.hasValidLocation && beacon.latitude != null && beacon.longitude != null) {
                    """{"emergencyType": "${beacon.emergencyType.name}", "severity": ${beacon.severity}, "lat": ${beacon.latitude}, "lon": ${beacon.longitude}}"""
                } else {
                    """{"emergencyType": "${beacon.emergencyType.name}", "severity": ${beacon.severity}}"""
                }.trimIndent()
                
                val domainPacket = MeshPacket(
                    senderId = beacon.deviceIdHash.toString(),
                    receiverId = MeshPacket.BROADCAST_DEST,
                    content = beaconJson,
                    timestamp = System.currentTimeMillis(),
                    type = MeshPacket.PacketType.SOS,
                    messageId = if (beacon.nonce != null) {
                        "sos-${beacon.deviceIdHash}-${beacon.timestampDelta}-${beacon.nonce}"
                    } else {
                        "sos-${beacon.deviceIdHash}-${beacon.timestampDelta}"
                    },
                    originId = beacon.deviceIdHash.toString(),
                    finalDestId = MeshPacket.BROADCAST_DEST,
                    hopCount = 0,
                    maxHops = 3,
                    priority = 100 // High priority
                )
                
                val result = meshRouter.route("sos-beacon", domainPacket, _connectionStates.value.mapValues { it.key })
                handleRoutingResult(result, domainPacket, "sos-beacon")
                _incomingPackets.emit(domainPacket)
            }
        }
        
        // Listen to Meshtastic packets
        scope.launch {
            meshtasticTransport.incomingPackets.collect { domainPacket ->
                val result = meshRouter.route("meshtastic", domainPacket, _connectionStates.value.mapValues { it.key })
                handleRoutingResult(result, domainPacket, "meshtastic")
                _incomingPackets.emit(domainPacket)
            }
        }

        // Drive Meshtastic lifecycle based on persistent settings toggle
        settingsRepository?.let { settings ->
            scope.launch {
                settings.useMeshtastic.collect { enabled ->
                    if (enabled) {
                        Timber.i("NearbyRepository: Meshtastic enabled in settings, starting transport")
                        meshtasticTransport.start()
                    } else {
                        Timber.i("NearbyRepository: Meshtastic disabled in settings, stopping transport")
                        meshtasticTransport.stop()
                    }
                }
            }
        }
    }


    private fun sendHandshakePacket(endpointId: String) {
        val packet  = handshakeManager.createHandshakePacket(localDeviceId, endpointId)
        val payload = Payload.fromBytes(packet.toBytes())
        connectionsClient.sendPayload(endpointId, payload)
            .addOnSuccessListener { Timber.d("Handshake sent to $endpointId") }
            .addOnFailureListener { e -> Timber.e(e, "sendHandshake to $endpointId failed") }
    }

    private fun handleHandshake(endpointId: String, packet: MeshPacket) {
        Timber.d("HANDSHAKE received from $endpointId (peerId=${packet.senderId})")
        scope.launch(Dispatchers.IO) {
            val success = handshakeManager.processHandshake(endpointId, packet.senderId, packet.content)
            if (success) {
                lastSeenTimestamps[endpointId] = System.currentTimeMillis()
                // 1. Record endpointId → stable peerDeviceId mapping
                endpointIdToDeviceId[endpointId] = packet.senderId
                Timber.d("Identity mapped: $endpointId → ${packet.senderId}")

                // 2. Update routing table: direct 1-hop route
                routingTable.addLink(localDeviceId, packet.senderId)

                // 3. Mark CONNECTED/AUTHENTICATED — UI send button activates
                _connectionStates.update { it + (endpointId to ConnectionState.AUTHENTICATED) }

                // 4. Persist peer identity for future ECIES encryption
                val peerPubKeyBytes = Base64.decode(packet.content, Base64.NO_WRAP)
                deviceRepository.upsertDevice(
                    KnownDevice(
                        deviceId    = packet.senderId,
                        displayName = nameToEndpointId.entries
                            .firstOrNull { it.value == endpointId }?.key ?: packet.senderId,
                        publicKey   = peerPubKeyBytes,
                        lastSeen    = System.currentTimeMillis()
                    )
                )

                // 5. Phase 4: flush any queued messages for newly reachable devices
                val peers   = getConnectedPeers()
                val pending = meshRouter.flushPendingQueue(peers)
                pending.forEach { target -> dispatchToNearby(target) }

                // 6. Phase 4: trigger offline location exchange handshake
                locationSyncManager.onPeerConnected(packet.senderId)

                Timber.i("Session CONNECTED with $endpointId — E2E active, ${pending.size} pending flushed")
            } else {
                Timber.e("Handshake failed for $endpointId — disconnecting")
                disconnect(endpointId)
            }
        }
    }


    /**
     * All CHAT / ROUTED_CHAT / BROADCAST packets come here.
     * MeshRouter decides: deliver locally, forward, or drop.
     */
    private fun handleRoutedPacket(fromEndpointId: String, packet: MeshPacket) {
        scope.launch(Dispatchers.IO) {
            // Intercept direct CHAT packets (Phase 3 path) — need session key context
            val effectivePacket = if (packet.type == MeshPacket.PacketType.CHAT &&
                packet.hopCount == 0 && packet.finalDestId == localDeviceId) {
                // Decrypt inline here since we need fromEndpointId for session key lookup
                handleDirectChat(fromEndpointId, packet)
                return@launch
            } else {
                packet
            }

            val peers  = getConnectedPeers()
            val result = meshRouter.route(fromEndpointId, effectivePacket, peers)

            handleRoutingResult(result, effectivePacket, fromEndpointId)
        }
    }

    private fun handleRoutingResult(result: RoutingResult, packet: MeshPacket, from: String) {
        when (result) {
            is RoutingResult.Drop     -> { /* already logged */ }
            is RoutingResult.Processed -> {
                result.localMessage?.let { msg ->
                    scope.launch {
                        _incomingPackets.emit(
                            packet.copy(content = String(msg.ciphertext, Charsets.UTF_8))
                        )
                    }
                }
                result.forwardTargets.forEach { target -> dispatchTarget(target) }
            }
            else -> { /* Queued / UnknownDestination don't happen for incoming */ }
        }
    }

    private fun sendHeartbeat() {
        // Now handled by init block polling
    }

    /**
     * Phase 3 direct CHAT path — uses AES-256-GCM session key keyed by endpointId.
     * Called only for hopCount == 0 CHAT packets addressed to this device.
     */
    private suspend fun handleDirectChat(fromEndpointId: String, packet: MeshPacket) {
        if (!sessionKeyStore.isNewMessage(packet.messageId)) {
            Timber.w("REPLAY: dropping duplicate messageId=${packet.messageId}")
            return
        }

        val sessionKey = sessionKeyStore.getSessionKey(fromEndpointId) ?: run {
            Timber.w("No session key for $fromEndpointId — dropping")
            return
        }

        val encryptedBytes = Base64.decode(packet.content, Base64.NO_WRAP)
        val plaintext      = encryptionService.decrypt(encryptedBytes, sessionKey) ?: run {
            Timber.w("AES-GCM decrypt failed from $fromEndpointId")
            return
        }

        val plaintextStr = String(plaintext, Charsets.UTF_8)
        messageRepository.insertMessage(
            com.meshlink.app.domain.model.Message(
                id         = packet.messageId,
                senderId   = packet.originId,
                receiverId = localDeviceId,
                ciphertext = plaintext,
                timestamp  = packet.timestamp,
                delivered  = true,
                senderName = packet.senderName,
                routeHistory = packet.routeHistory
            )
        )

        // Update peer's display name from the message if provided
        if (packet.senderName.isNotEmpty()) {
            val existingDevice = deviceRepository.getDeviceById(packet.originId)
            if (existingDevice != null && existingDevice.displayName != packet.senderName) {
                deviceRepository.updateDisplayName(packet.originId, packet.senderName)
            }
        }

        _incomingPackets.emit(packet.copy(content = plaintextStr))
    }


    override fun startAdvertisingAndDiscovery() {
        startAdvertisingInternal()
        startDiscoveryInternal()
    }

    override fun stopAdvertisingAndDiscovery() {
        connectionsClient.stopAdvertising()
        connectionsClient.stopDiscovery()
        isAdvertising = false
        isDiscovering = false
        _discoveredDevices.value = emptyList()
        meshtasticTransport.stop()
        sosBeaconAdvertiser.stopScanning()
    }

    fun disconnectAll() {
        connectionsClient.stopAllEndpoints()
        lastSeenTimestamps.clear()
        disconnectedTimestamps.clear()
        _connectionStates.value = emptyMap()
        routingTable.clear()
        meshtasticTransport.stop()
        sosBeaconAdvertiser.cleanup()
    }

    override fun restartAdvertisingOnly() {
        connectionsClient.stopAdvertising()
        isAdvertising = false
        startAdvertisingInternal()
    }

    override fun requestConnection(endpointId: String) {
        _connectionStates.update { it + (endpointId to ConnectionState.CONNECTING) }
        connectionsClient.requestConnection(userProfileManager.getDisplayName(), endpointId, connectionLifecycleCallback)
            .addOnSuccessListener { Timber.d("Connection requested to $endpointId") }
            .addOnFailureListener { e ->
                Timber.e(e, "requestConnection to $endpointId failed")
                _connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
            }
    }

    /**
     * Phase 3 direct send — still used internally by [MeshRouter] results for CHAT packets.
     * External callers (ChatViewModel) should use [routeToDevice] instead.
     */
    override fun sendPacket(endpointId: String, packet: MeshPacket) {
        val state = _connectionStates.value[endpointId]
        if (state != ConnectionState.CONNECTED && state != ConnectionState.AUTHENTICATED) {
            Timber.w("sendPacket: dropping — state=$state for $endpointId (need CONNECTED/AUTHENTICATED)")
            return
        }
        val peerDeviceId = endpointIdToDeviceId[endpointId] ?: run {
            Timber.e("sendPacket: no peerDeviceId for $endpointId despite CONNECTED state")
            return
        }
        scope.launch(Dispatchers.IO) {
            val sessionKey = sessionKeyStore.getSessionKey(endpointId) ?: return@launch
            val plaintextBytes   = packet.content.toByteArray(Charsets.UTF_8)
            val encryptedBytes   = encryptionService.encrypt(plaintextBytes, sessionKey)
            val encryptedContent = Base64.encodeToString(encryptedBytes, Base64.NO_WRAP)
            val localDisplayName = userProfileManager.getDisplayName()
            val securePacket     = packet.copy(
                content     = encryptedContent,
                originId    = localDeviceId,
                finalDestId = peerDeviceId,
                senderName  = localDisplayName
            )
            messageRepository.insertMessage(
                com.meshlink.app.domain.model.Message(
                    id         = securePacket.messageId,
                    senderId   = localDeviceId,
                    receiverId = peerDeviceId,
                    ciphertext = plaintextBytes,
                    timestamp  = securePacket.timestamp,
                    delivered  = false,
                    senderName = localDisplayName
                )
            )
            val msgId = securePacket.messageId
            val payload = Payload.fromBytes(securePacket.toBytes())
            connectionsClient.sendPayload(endpointId, payload)
                .addOnFailureListener { e ->
                    Timber.e(e, "sendPayload to $endpointId failed — disconnecting stale link")
                    disconnect(endpointId)
                    isAdvertising = false; isDiscovering = false
                    scheduleRestart()
                }
        }
    }

    /**
     * Phase 4 entry point — handles direct CHAT and multi-hop ROUTED_CHAT automatically.
     * ChatViewModel calls this instead of [sendPacket].
     */
    override fun routeToDevice(finalDestDeviceId: String, packet: MeshPacket) {
        scope.launch(Dispatchers.IO) {
            val peers  = getConnectedPeers()
            val result = meshRouter.buildAndRoute(
                finalDestDeviceId = finalDestDeviceId,
                plaintext         = packet.content,
                connectedPeers    = peers,
                timestamp         = packet.timestamp
            )
            when (result) {
                is RoutingResult.Processed -> result.forwardTargets.forEach { dispatchTarget(it) }
                is RoutingResult.Queued    -> Timber.i("Message queued for $finalDestDeviceId")
                is RoutingResult.UnknownDestination -> {
                    // Persist locally so the message appears in chat UI with a "queued" icon.
                    // It will be delivered once the peer connects and flushPendingQueue runs.
                    val localDisplayName = userProfileManager.getDisplayName()
                    messageRepository.insertMessage(
                        com.meshlink.app.domain.model.Message(
                            id         = packet.messageId,
                            senderId   = localDeviceId,
                            receiverId = finalDestDeviceId,
                            ciphertext = packet.content.toByteArray(Charsets.UTF_8),
                            timestamp  = packet.timestamp,
                            delivered  = false,
                            senderName = localDisplayName
                        )
                    )
                    Timber.w("Cannot route to $finalDestDeviceId — public key unknown, saved locally")
                }
                is RoutingResult.Drop      -> { /* no-op */ }
            }
        }
    }

    override fun sendBroadcast(content: String) {
        scope.launch(Dispatchers.IO) {
            val peers  = getConnectedPeers()
            val result = meshRouter.buildBroadcast(content, peers)
            if (result is RoutingResult.Processed) {
                result.forwardTargets.forEach { dispatchTarget(it) }
            }
        }
    }

    override fun sendSos(content: String) {
        scope.launch(Dispatchers.IO) {
            val nowMs = System.currentTimeMillis()
            val midnightMs = nowMs - (nowMs % 86_400_000L)
            val delta = ((nowMs - midnightMs) / 1000).toInt().coerceIn(0, 65535)
            val nonce = sosNonceGenerator.nextNonce()
            val deviceHash = com.meshlink.app.mesh.transport.SosBeaconCodec.crc32(localDeviceId.toByteArray())
            val generatedBeaconKey = "sos-$deviceHash-$delta-$nonce"

            var finalContent = content
            var beaconLat: Double? = null
            var beaconLon: Double? = null
            var emergencyType = com.meshlink.app.mesh.transport.SosBeaconCodec.EmergencyType.MEDICAL
            var severity = 5

            val trimmed = content.trim()
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                try {
                    val json = org.json.JSONObject(trimmed)
                    if (!json.has("beaconKey")) {
                        json.put("beaconKey", generatedBeaconKey)
                        finalContent = json.toString()
                    }
                    if (json.has("lat") || json.has("latitude")) {
                        val parsedLat = if (json.has("lat")) json.optDouble("lat", Double.NaN) else json.optDouble("latitude", Double.NaN)
                        if (!parsedLat.isNaN() && !parsedLat.isInfinite() && parsedLat in -90.0..90.0) {
                            beaconLat = parsedLat
                        }
                    }
                    if (json.has("lon") || json.has("longitude")) {
                        val parsedLon = if (json.has("lon")) json.optDouble("lon", Double.NaN) else json.optDouble("longitude", Double.NaN)
                        if (!parsedLon.isNaN() && !parsedLon.isInfinite() && parsedLon in -180.0..180.0) {
                            beaconLon = parsedLon
                        }
                    }
                    // Legacy (0.0, 0.0) policy: treated as unavailable location
                    if (beaconLat == 0.0 && beaconLon == 0.0) {
                        beaconLat = null
                        beaconLon = null
                    }
                    if (beaconLat == null || beaconLon == null) {
                        beaconLat = null
                        beaconLon = null
                    }
                    if (json.has("emergencyType")) {
                        val typeStr = json.optString("emergencyType", "")
                        emergencyType = when (typeStr.uppercase()) {
                            "LOST" -> com.meshlink.app.mesh.transport.SosBeaconCodec.EmergencyType.LOST
                            "SECURITY" -> com.meshlink.app.mesh.transport.SosBeaconCodec.EmergencyType.SECURITY
                            "OTHER", "GEAR", "NONE" -> com.meshlink.app.mesh.transport.SosBeaconCodec.EmergencyType.OTHER
                            else -> com.meshlink.app.mesh.transport.SosBeaconCodec.EmergencyType.MEDICAL
                        }
                    }
                    if (json.has("severity")) {
                        val parsedSev = json.optInt("severity", 10)
                        if (parsedSev in 1..10) severity = parsedSev
                    }
                } catch (e: Exception) {
                    Timber.w(e, "NearbyRepositoryImpl: failed to parse JSON for SOS beacon advertising")
                }
            }

            adaptiveScanController.setSosActive(true)
            val peers  = getConnectedPeers()
            val result = meshRouter.buildSos(finalContent, peers)
            if (result is RoutingResult.Processed) {
                result.forwardTargets.forEach { dispatchTarget(it) }
            }

            // Phase 8: Start BLE beacon advertising using authoritative parameters from payload
            val encoded = com.meshlink.app.mesh.transport.SosBeaconCodec.encode(
                deviceId = localDeviceId,
                latitude = beaconLat,
                longitude = beaconLon,
                emergencyType = emergencyType,
                severity = severity.coerceIn(1, 5),
                nowMs = nowMs,
                nonce = nonce
            )
            sosBeaconAdvertiser.startAdvertising(encoded)
        }
    }

    override fun cancelSos() {
        adaptiveScanController.setSosActive(false)
        sosBeaconAdvertiser.stopAdvertising()
    }

    override fun cancelSosWithPacket(cancelJson: String) {
        cancelSos()
        scope.launch(Dispatchers.IO) {
            val peers = getConnectedPeers()
            val result = meshRouter.buildSos(cancelJson, peers)
            if (result is RoutingResult.Processed) {
                result.forwardTargets.forEach { dispatchTarget(it) }
            }
        }
    }


    override fun disconnect(endpointId: String) {
        connectionsClient.disconnectFromEndpoint(endpointId)
        handshakeManager.clearSession(endpointId)
        val deviceId = endpointIdToDeviceId.remove(endpointId)
        if (deviceId != null) {
            routingTable.removeRoutesFor(deviceId)
        }
        nameToEndpointId.entries.removeIf { it.value == endpointId }
        lastSeenTimestamps.remove(endpointId)
        disconnectedTimestamps[endpointId] = System.currentTimeMillis()
        _connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
    }

    /**
     * Identifies peers currently in CONNECTED or AUTHENTICATED state that have had no
     * packet, handshake, or heartbeat activity for longer than [timeoutMs] (default 90s).
     * Disconnects them cleanly, invalidating stale routing table entries.
     */
    override fun checkStalePeers(now: Long, timeoutMs: Long): List<String> {
        val staleEndpoints = _connectionStates.value
            .filter { (ep, state) ->
                (state == ConnectionState.CONNECTED || state == ConnectionState.AUTHENTICATED) &&
                    (now - (lastSeenTimestamps[ep] ?: 0L)) > timeoutMs
            }
            .keys
            .toList()

        staleEndpoints.forEach { ep ->
            Timber.w("Peer $ep is stale (no activity for > ${timeoutMs}ms) — tearing down")
            disconnect(ep)
        }
        return staleEndpoints
    }

    /**
     * Prunes old DISCONNECTED entries from _connectionStates to prevent unbounded memory growth.
     */
    override fun pruneDisconnectedEntries(now: Long, maxAgeMs: Long) {
        _connectionStates.update { states ->
            states.filter { (ep, state) ->
                if (state != ConnectionState.DISCONNECTED) {
                    true
                } else {
                    val discTime = disconnectedTimestamps[ep] ?: 0L
                    (now - discTime) <= maxAgeMs
                }
            }
        }
    }

    override fun currentEndpointForName(deviceName: String): String? =
        nameToEndpointId[deviceName]

    override fun peerDeviceIdForEndpoint(endpointId: String): String? =
        endpointIdToDeviceId[endpointId]

    override fun getConnectedPeers(): Map<String, String> {
        val connectedStates = _connectionStates.value
            .filter { it.value == ConnectionState.CONNECTED || it.value == ConnectionState.AUTHENTICATED }
            .keys
        return connectedStates
            .mapNotNull { ep -> endpointIdToDeviceId[ep]?.let { deviceId -> ep to deviceId } }
            .toMap()
    }


    private fun dispatchTarget(target: ForwardTarget) {
        if (target.transportType == com.meshlink.app.mesh.transport.TransportType.MESHTASTIC || target.endpointId == "meshtastic") {
            scope.launch(Dispatchers.IO) {
                meshtasticTransport.send(target.packet)
            }
        } else {
            dispatchToNearby(target)
        }
    }

    /**
     * Sends a [ForwardTarget]'s packet over Nearby Connections.
     * No encryption is applied here — the packet's content is already in its final wire form
     * (AES-GCM or ECIES) as set by [MeshRouter].
     */
    private fun dispatchToNearby(target: ForwardTarget) {
        val (endpointId, packet) = target
        val state = _connectionStates.value[endpointId]
        if (state != ConnectionState.CONNECTED && state != ConnectionState.AUTHENTICATED) {
            Timber.w("dispatchToNearby: skipping $endpointId — state=$state")
            return
        }
        val payload = Payload.fromBytes(packet.toBytes())
        connectionsClient.sendPayload(endpointId, payload)
            .addOnSuccessListener {
                Timber.d("Forwarded ${packet.type} msgId=${packet.messageId} hop=${packet.hopCount} → $endpointId")
            }
            .addOnFailureListener { e ->
                Timber.e(e, "dispatchToNearby failed for $endpointId — tearing down stale connection")
                disconnect(endpointId)
            }
    }

    override fun dispatchRawPacket(endpointId: String, packet: MeshPacket) {
        dispatchTarget(ForwardTarget(endpointId, packet))
    }


    /**
     * Find the best endpoint to route an ACK back to [originDeviceId].
     * Prefers a direct connection; falls back to the endpoint we received the message from.
     */
    private fun findAckRoute(
        originDeviceId: String,
        connectedPeers: Map<String, String>,
        fromEndpointId: String
    ): String? {
        // Direct connection to the originator is best
        val direct = connectedPeers.entries.firstOrNull { it.value == originDeviceId }?.key
        if (direct != null) return direct
        // Fall back to the hop we received from (reverse path)
        return fromEndpointId
    }

    override fun pauseScanning() {
        adaptiveScanController.setManualPause(true)
        if (scanningPaused) return
        scanningPaused = true
        connectionsClient.stopAdvertising()
        connectionsClient.stopDiscovery()
        isAdvertising = false
        isDiscovering = false
        Timber.i("AdaptiveScan: scanning PAUSED (manual or battery)")
    }

    override fun resumeScanning() {
        adaptiveScanController.setManualPause(false)
        if (!scanningPaused) return
        scanningPaused = false
        adaptiveScanController.onUserActive()
        startAdvertisingInternal()
        startDiscoveryInternal()
        Timber.i("AdaptiveScan: scanning RESUMED")
    }

    override fun setBatteryOptimizationEnabled(enabled: Boolean) {
        adaptiveScanController.setOptimizationEnabled(enabled)
    }

    override fun onUserActive() {
        adaptiveScanController.onUserActive()
        if (adaptiveScanController.scanStrategy.value != com.meshlink.app.domain.model.ScanStrategy.PAUSED) {
            startAdvertisingInternal()
            startDiscoveryInternal()
        }
    }

    private fun scheduleRestart() {
        scope.launch {
            adaptiveScanController.onRestartComplete()  // update backoff
            val delay = adaptiveScanController.nextRestartDelayMs
            Timber.d("scheduleRestart: waiting ${delay}ms before next scan cycle")
            
            connectionsClient.stopAdvertising()
            connectionsClient.stopDiscovery()
            isAdvertising = false
            isDiscovering = false
            
            delay(delay)
            if (!scanningPaused) {
                startAdvertisingInternal()
                startDiscoveryInternal()
            }
        }
    }

    private fun startAdvertisingInternal() {
        if (isAdvertising) return
        connectionsClient.stopAdvertising() // Clear any stuck state
        // Read fresh display name each time so profile changes take effect
        val currentName = userProfileManager.getDisplayName()
        connectionsClient.startAdvertising(
            currentName, SERVICE_ID, connectionLifecycleCallback,
            AdvertisingOptions.Builder().setStrategy(STRATEGY).build()
        ).addOnSuccessListener {
            Timber.d("Advertising started as '$currentName'")
            isAdvertising = true
        }.addOnFailureListener { e ->
            Timber.e(e, "startAdvertising failed")
            isAdvertising = false
        }
    }

    private fun startDiscoveryInternal() {
        if (isDiscovering) return
        connectionsClient.stopDiscovery() // Clear any stuck state
        connectionsClient.startDiscovery(
            SERVICE_ID, endpointDiscoveryCallback,
            DiscoveryOptions.Builder().setStrategy(STRATEGY).build()
        ).addOnSuccessListener {
            Timber.d("Discovery started")
            isDiscovering = true
        }.addOnFailureListener { e ->
            Timber.e(e, "startDiscovery failed")
            isDiscovering = false
        }
    }

    override fun cleanup() {
        disconnectAll()
        scope.cancel()
    }
}
