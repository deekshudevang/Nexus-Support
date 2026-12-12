package com.meshlink.app.mesh.repository

import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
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
import com.meshlink.app.domain.model.MeshDiagnosticsSnapshot
import com.meshlink.app.domain.model.MeshErrorCode
import com.meshlink.app.domain.model.MeshErrorEvent
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.PendingConnectionRequest
import com.meshlink.app.domain.model.QuarantinedSosBeacon
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.MessageRepository
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.SosRepository
import com.meshlink.app.domain.repository.UserProfileManager
import com.meshlink.app.mesh.battery.AdaptiveScanController
import com.meshlink.app.mesh.battery.BatteryMonitor
import com.meshlink.app.mesh.routing.ForwardTarget
import com.meshlink.app.mesh.routing.MeshRouter
import com.meshlink.app.mesh.routing.RoutingResult
import com.meshlink.app.mesh.routing.RoutingTable
import com.meshlink.app.mesh.transport.GoogleNearbyClient
import com.meshlink.app.mesh.transport.NearbyClient
import com.meshlink.app.mesh.util.DecodedWirePacket
import com.meshlink.app.mesh.util.NexusMeshLogger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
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

@Singleton
class NearbyRepositoryImpl @Inject constructor(
    private val nearbyClient: NearbyClient,
    @Named("localDeviceId") private val localDeviceId: String,
    private val messageRepository: MessageRepository,
    private val deviceRepository: DeviceRepository,
    private val handshakeManager: HandshakeManager,
    private val encryptionService: EncryptionService,
    private val sessionKeyStore: SessionKeyStore,
    private val meshRouter: MeshRouter,
    private val routingTable: RoutingTable,
    private val adaptiveScanController: AdaptiveScanController,
    private val batteryMonitor: BatteryMonitor,
    private val userProfileManager: UserProfileManager,
    private val meshtasticTransport: com.meshlink.app.mesh.transport.MeshtasticTransport,
    private val locationSyncManager: com.meshlink.app.domain.repository.LocationSyncManager,
    private val sosBeaconAdvertiser: com.meshlink.app.mesh.transport.SosBeaconAdvertiser,
    private val sosNonceGenerator: com.meshlink.app.mesh.transport.SosNonceGenerator = com.meshlink.app.mesh.transport.SosNonceGenerator(),
    private val settingsRepository: com.meshlink.app.domain.repository.SettingsRepository? = null,
    private val sosRepository: SosRepository? = null,
    @Named("autoConnectOnDiscovery") private val autoConnectOnDiscovery: Boolean = false,
    @Named("autoAcceptConnections") private val autoAcceptConnections: Boolean = false,
    private val sosBeaconKeyStore: com.meshlink.app.mesh.transport.SosBeaconKeyStore = com.meshlink.app.mesh.transport.SosBeaconKeyStore(),
    private val sosBeaconAuthenticator: com.meshlink.app.mesh.transport.SosBeaconAuthenticator =
        com.meshlink.app.mesh.transport.SosBeaconAuthenticator(
            sosBeaconKeyStore
        )
) : NearbyRepository {

    /**
     * Convenience constructor preserved for existing JVM unit tests that inject [ConnectionsClient] directly.
     */
    @androidx.annotation.VisibleForTesting
    constructor(
        connectionsClient: ConnectionsClient,
        localDeviceId: String,
        messageRepository: MessageRepository,
        deviceRepository: DeviceRepository,
        handshakeManager: HandshakeManager,
        encryptionService: EncryptionService,
        sessionKeyStore: SessionKeyStore,
        meshRouter: MeshRouter,
        routingTable: RoutingTable,
        adaptiveScanController: AdaptiveScanController,
        batteryMonitor: BatteryMonitor,
        userProfileManager: UserProfileManager,
        meshtasticTransport: com.meshlink.app.mesh.transport.MeshtasticTransport,
        locationSyncManager: com.meshlink.app.domain.repository.LocationSyncManager,
        sosBeaconAdvertiser: com.meshlink.app.mesh.transport.SosBeaconAdvertiser,
        sosNonceGenerator: com.meshlink.app.mesh.transport.SosNonceGenerator = com.meshlink.app.mesh.transport.SosNonceGenerator(),
        settingsRepository: com.meshlink.app.domain.repository.SettingsRepository? = null
    ) : this(
        nearbyClient = GoogleNearbyClient(connectionsClient),
        localDeviceId = localDeviceId,
        messageRepository = messageRepository,
        deviceRepository = deviceRepository,
        handshakeManager = handshakeManager,
        encryptionService = encryptionService,
        sessionKeyStore = sessionKeyStore,
        meshRouter = meshRouter,
        routingTable = routingTable,
        adaptiveScanController = adaptiveScanController,
        batteryMonitor = batteryMonitor,
        userProfileManager = userProfileManager,
        meshtasticTransport = meshtasticTransport,
        locationSyncManager = locationSyncManager,
        sosBeaconAdvertiser = sosBeaconAdvertiser,
        sosNonceGenerator = sosNonceGenerator,
        settingsRepository = settingsRepository,
        sosRepository = null,
        autoConnectOnDiscovery = true,
        autoAcceptConnections = false
    )

    companion object {
        // Keep over-the-air Nearby Connections service ID stable for wire compatibility.
        private const val SERVICE_ID = "com.meshlink.app"
        private val STRATEGY = Strategy.P2P_CLUSTER
        private const val CONNECTION_TIMEOUT_MS = 20_000L
        private const val HANDSHAKE_TIMEOUT_MS = 15_000L
        const val MAINTENANCE_INTERVAL_MS = 20_000L
        const val LIVE_STALE_PEER_TIMEOUT_MS = 300_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val meshLogger = NexusMeshLogger()

    private val _discoveredDevices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    override val discoveredDevices: StateFlow<List<DiscoveredDevice>> = _discoveredDevices.asStateFlow()

    private val _connectionStates = MutableStateFlow<Map<String, ConnectionState>>(emptyMap())
    override val connectionStates: StateFlow<Map<String, ConnectionState>> = _connectionStates.asStateFlow()

    private val _incomingPackets = MutableSharedFlow<MeshPacket>(extraBufferCapacity = 64)
    override val incomingPackets: SharedFlow<MeshPacket> = _incomingPackets.asSharedFlow()

    private val _isAdvertisingFlow = MutableStateFlow(false)
    override val isAdvertisingFlow: StateFlow<Boolean> = _isAdvertisingFlow.asStateFlow()

    private val _isDiscoveringFlow = MutableStateFlow(false)
    override val isDiscoveringFlow: StateFlow<Boolean> = _isDiscoveringFlow.asStateFlow()

    private val _requestingEndpoints = MutableStateFlow<Set<String>>(emptySet())
    override val requestingEndpoints: StateFlow<Set<String>> = _requestingEndpoints.asStateFlow()

    private val _pendingConnections = MutableStateFlow<List<PendingConnectionRequest>>(emptyList())
    override val pendingConnections: StateFlow<List<PendingConnectionRequest>> = _pendingConnections.asStateFlow()

    private val _endpointFailures = MutableStateFlow<Map<String, MeshErrorEvent>>(emptyMap())
    override val endpointFailures: StateFlow<Map<String, MeshErrorEvent>> = _endpointFailures.asStateFlow()

    private val _lastError = MutableStateFlow<MeshErrorEvent?>(null)
    override val lastError: StateFlow<MeshErrorEvent?> = _lastError.asStateFlow()

    private val _sasTokens = MutableStateFlow<Map<String, String>>(emptyMap())
    override val sasTokens: StateFlow<Map<String, String>> = _sasTokens.asStateFlow()

    override val quarantinedBeacons: StateFlow<List<QuarantinedSosBeacon>>
        get() = sosBeaconAuthenticator.quarantinedBeacons

    override fun clearQuarantinedBeacons() {
        sosBeaconAuthenticator.clearQuarantined()
    }

    private val messagesSentCount = AtomicInteger(0)
    private val messagesReceivedCount = AtomicInteger(0)

    private val _diagnosticsSnapshot = MutableStateFlow(
        MeshDiagnosticsSnapshot(
            localDeviceId = localDeviceId,
            localDisplayName = userProfileManager.getDisplayName()
        )
    )
    override val diagnosticsSnapshot: StateFlow<MeshDiagnosticsSnapshot> = _diagnosticsSnapshot.asStateFlow()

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

    /** deviceName -> current live endpointId (names are stable, endpointIds change per reconnect) */
    private val nameToEndpointId = ConcurrentHashMap<String, String>()

    /** Volatile Nearby endpointId -> stable peer crypto deviceId. Written under preSessionLock on auth. */
    private val endpointIdToDeviceId = ConcurrentHashMap<String, String>()

    /** endpointId -> epoch ms of last received packet/handshake/result */
    private val lastSeenTimestamps = ConcurrentHashMap<String, Long>()

    /** endpointId -> epoch ms of transition to DISCONNECTED (for bounded cache pruning) */
    private val disconnectedTimestamps = ConcurrentHashMap<String, Long>()

    // NOTE(refactor): Expose test hooks explicitly and remove reflection-coupled private field names
    //  (_connectionStates, nameToEndpointId, endpointIdToDeviceId, lastSeenTimestamps,
    //  disconnectedTimestamps, endpointDiscoveryCallback, connectionLifecycleCallback,
    //  payloadCallback, packetDispatcher) required by legacy unit tests.
    /** Guards HANDSHAKING pre-session buffering vs endpointIdToDeviceId + AUTHENTICATED transition. */
    private val preSessionLock = Any()
    private val preSessionBuffers = HashMap<String, ArrayDeque<DecodedWirePacket>>()
    private val replayingPreSessionEndpoints = HashSet<String>()
    private val maxPreSessionBufferSize = 32

    private val endpointDiscoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) =
            connectionController.onEndpointFound(endpointId, info)

        override fun onEndpointLost(endpointId: String) = connectionController.onEndpointLost(endpointId)
    }

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) =
            connectionController.onConnectionInitiated(endpointId, info)

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) =
            connectionController.onConnectionResult(endpointId, result)

        override fun onDisconnected(endpointId: String) = connectionController.onDisconnected(endpointId)
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) = payloadHandler.handleIncomingPayload(endpointId, payload)

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) =
            payloadHandler.handleTransferUpdate(endpointId, update)
    }

    private val packetDispatcher: NearbyPacketDispatcher = NearbyPacketDispatcher(
        nearbyClient = nearbyClient,
        localDeviceId = localDeviceId,
        encryptionService = encryptionService,
        sessionKeyStore = sessionKeyStore,
        messageRepository = messageRepository,
        userProfileManager = userProfileManager,
        meshtasticTransport = meshtasticTransport,
        meshLogger = meshLogger,
        scope = scope,
        connectionStateFor = { _connectionStates.value[it] },
        peerDeviceIdFor = { endpointIdToDeviceId[it] },
        recordError = { code, msg, ep, detail, err -> recordError(code, msg, ep, detail, err) },
        onPacketSent = {
            messagesSentCount.incrementAndGet()
            refreshDiagnostics()
        },
        disconnectEndpoint = { disconnect(it) },
        wireVersionFor = { handshakeCoordinator.negotiatedWireVersion(it) },
        confirmPendingDispatched = { pendingId, messageId ->
            meshRouter.confirmPendingDispatched(pendingId, messageId)
        }
    )

    private val handshakeCoordinator: NearbyHandshakeCoordinator = NearbyHandshakeCoordinator(
        nearbyClient = nearbyClient,
        localDeviceId = localDeviceId,
        handshakeManager = handshakeManager,
        encryptionService = encryptionService,
        sessionKeyStore = sessionKeyStore,
        meshRouter = meshRouter,
        routingTable = routingTable,
        deviceRepository = deviceRepository,
        locationSyncManager = locationSyncManager,
        userProfileManager = userProfileManager,
        sosBeaconKeyStore = sosBeaconKeyStore,
        meshLogger = meshLogger,
        scope = scope,
        host = NearbyHandshakeHost(
            cancelTimeout = { connectionController.cancelTimeout(it) },
            markEndpointAuthenticated = { endpointId, peerId, sas ->
                val sessionKey = sessionKeyStore.getSessionKey(endpointId)
                var totalReplayed = 0
                synchronized(preSessionLock) {
                    lastSeenTimestamps[endpointId] = System.currentTimeMillis()
                    endpointIdToDeviceId[endpointId] = peerId
                    _connectionStates.update { it + (endpointId to ConnectionState.AUTHENTICATED) }
                    _sasTokens.update { it + (endpointId to sas) }
                    connectionController.cancelTimeout(endpointId)
                    if (sessionKey != null && preSessionBuffers[endpointId]?.isNotEmpty() == true) {
                        replayingPreSessionEndpoints.add(endpointId)
                    }
                }
                if (sessionKey != null) {
                    while (true) {
                        val batch = synchronized(preSessionLock) {
                            val next = preSessionBuffers.remove(endpointId)?.toList().orEmpty()
                            if (next.isEmpty()) {
                                replayingPreSessionEndpoints.remove(endpointId)
                            }
                            next
                        }
                        if (batch.isEmpty()) break
                        totalReplayed += batch.size
                        batch.forEach { queuedWire ->
                            payloadHandler.processAuthenticatedPacket(endpointId, queuedWire, sessionKey)
                        }
                    }
                    if (totalReplayed > 0) {
                        meshLogger.logEvent("HANDSHAKE_REPLAY", "ep=$endpointId count=$totalReplayed")
                    }
                } else {
                    synchronized(preSessionLock) {
                        replayingPreSessionEndpoints.remove(endpointId)
                        preSessionBuffers.remove(endpointId)
                    }
                }
            },
            displayNameForEndpoint = { endpointId ->
                nameToEndpointId.entries.firstOrNull { it.value == endpointId }?.key
            },
            getConnectedPeers = { getConnectedPeers() },
            dispatchToNearby = { packetDispatcher.dispatchToNearby(it) },
            recordError = { code, msg, ep, detail, err -> recordError(code, msg, ep, detail, err) },
            refreshDiagnostics = { refreshDiagnostics() },
            disconnectEndpoint = { disconnect(it) }
        )
    )

    private val payloadHandler: NearbyPayloadHandler = NearbyPayloadHandler(
        NearbyPayloadDeps(
            localDeviceId = localDeviceId,
            encryptionService = encryptionService,
            sessionKeyStore = sessionKeyStore,
            meshRouter = meshRouter,
            messageRepository = messageRepository,
            deviceRepository = deviceRepository,
            locationSyncManager = locationSyncManager,
            sosBeaconKeyStore = sosBeaconKeyStore,
            packetDispatcher = packetDispatcher,
            handshakeCoordinator = handshakeCoordinator,
            meshLogger = meshLogger,
            scope = scope,
            preSessionLock = preSessionLock,
            preSessionBuffers = preSessionBuffers,
            replayingPreSessionEndpoints = replayingPreSessionEndpoints,
            maxPreSessionBufferSize = maxPreSessionBufferSize,
            lastSeenTimestamps = lastSeenTimestamps,
            connectionStateFor = { _connectionStates.value[it] },
            peerDeviceIdFor = { endpointIdToDeviceId[it] },
            getConnectedPeers = { getConnectedPeers() },
            recordError = { code, msg, ep, detail, err -> recordError(code, msg, ep, detail, err) },
            refreshDiagnostics = { refreshDiagnostics() },
            onMessageReceivedIncrement = { messagesReceivedCount.incrementAndGet() },
            emitIncomingPacket = { _incomingPackets.emit(it) }
        )
    )

    private val connectionController: NearbyConnectionController = NearbyConnectionController(
        NearbyConnectionDeps(
            nearbyClient = nearbyClient,
            handshakeManager = handshakeManager,
            routingTable = routingTable,
            adaptiveScanController = adaptiveScanController,
            userProfileManager = userProfileManager,
            meshtasticTransport = meshtasticTransport,
            sosBeaconAdvertiser = sosBeaconAdvertiser,
            meshLogger = meshLogger,
            scope = scope,
            preSessionLock = preSessionLock,
            autoConnectOnDiscovery = autoConnectOnDiscovery,
            autoAcceptConnections = autoAcceptConnections,
            serviceId = SERVICE_ID,
            strategy = STRATEGY,
            connectionTimeoutMs = CONNECTION_TIMEOUT_MS,
            handshakeTimeoutMs = HANDSHAKE_TIMEOUT_MS,
            state = NearbyConnectionStateBags(
                discoveredDevices = _discoveredDevices,
                connectionStates = _connectionStates,
                isAdvertisingFlow = _isAdvertisingFlow,
                isDiscoveringFlow = _isDiscoveringFlow,
                requestingEndpoints = _requestingEndpoints,
                pendingConnections = _pendingConnections,
                endpointFailures = _endpointFailures,
                sasTokens = _sasTokens,
                nameToEndpointId = nameToEndpointId,
                endpointIdToDeviceId = endpointIdToDeviceId,
                lastSeenTimestamps = lastSeenTimestamps,
                disconnectedTimestamps = disconnectedTimestamps
            ),
            handshakeCoordinatorProvider = { handshakeCoordinator },
            discoveryCallbackProvider = { endpointDiscoveryCallback },
            lifecycleCallbackProvider = { connectionLifecycleCallback },
            payloadCallbackProvider = { payloadCallback },
            clearEndpointHandshakeState = { clearEndpointHandshakeState(it) },
            recordError = { code, msg, ep, detail, err -> recordError(code, msg, ep, detail, err) },
            refreshDiagnostics = { refreshDiagnostics() }
        )
    )

    private val sosCoordinator = NearbySosCoordinator(
        localDeviceId = localDeviceId,
        meshRouter = meshRouter,
        meshtasticTransport = meshtasticTransport,
        sosBeaconAdvertiser = sosBeaconAdvertiser,
        sosNonceGenerator = sosNonceGenerator,
        sosBeaconKeyStore = sosBeaconKeyStore,
        sosBeaconAuthenticator = sosBeaconAuthenticator,
        meshLogger = meshLogger,
        scope = scope,
        getConnectedPeers = { getConnectedPeers() },
        dispatchTarget = { packetDispatcher.dispatchTarget(it) },
        handleRoutingResult = { result, packet, from -> payloadHandler.handleRoutingResult(result, packet, from) },
        recordError = { code, msg, ep, detail, err -> recordError(code, msg, ep, detail, err) }
    )

    init {
        scope.launch {
            while (true) {
                delay(MAINTENANCE_INTERVAL_MS)
                val connected = getConnectedPeers()
                if (connected.isNotEmpty()) {
                    adaptiveScanController.onDeviceFound()
                    val battery = batteryMonitor.getBatteryLevel()
                    val result = meshRouter.buildHeartbeat(battery, connected)
                    if (result is RoutingResult.Processed) {
                        result.forwardTargets.forEach { packetDispatcher.dispatchToNearby(it) }
                    }
                }
                checkStalePeers(timeoutMs = LIVE_STALE_PEER_TIMEOUT_MS)
                pruneDisconnectedEntries()
            }
        }

        scope.launch {
            adaptiveScanController.scanStrategy.collect { strategy ->
                connectionController.handleScanStrategy(strategy)
            }
        }

        meshtasticTransport.startScanning()
        sosBeaconAdvertiser.startScanning()

        scope.launch {
            sosBeaconAdvertiser.detectedBeacons.collect { beacon ->
                sosCoordinator.processDetectedBeacon(beacon)
            }
        }

        scope.launch {
            meshtasticTransport.incomingPackets.collect { domainPacket ->
                val result = meshRouter.route("meshtastic", domainPacket, getConnectedPeers())
                payloadHandler.handleRoutingResult(result, domainPacket, "meshtastic")
            }
        }

        settingsRepository?.let { settings ->
            scope.launch {
                settings.useMeshtastic.collect { enabled ->
                    if (enabled) {
                        meshtasticTransport.start()
                    } else {
                        meshtasticTransport.stop()
                    }
                }
            }
        }
    }

    private fun refreshDiagnostics() {
        _diagnosticsSnapshot.value = MeshDiagnosticsSnapshot(
            localDeviceId = localDeviceId,
            localDisplayName = userProfileManager.getDisplayName(),
            isAdvertising = connectionController.isAdvertising,
            isDiscovering = connectionController.isDiscovering,
            messagesSentCount = messagesSentCount.get(),
            messagesReceivedCount = messagesReceivedCount.get(),
            lastReceivedSosSummary = payloadHandler.lastReceivedSosSummary,
            recentErrors = meshLogger.recentErrorsSnapshot(),
            recentLogs = meshLogger.recentLogsSnapshot()
        )
    }

    private fun recordError(
        code: MeshErrorCode,
        userMessage: String,
        endpointId: String? = null,
        detail: String = "",
        throwable: Throwable? = null
    ) {
        val event = meshLogger.logError(code, userMessage, endpointId, detail, throwable)
        _lastError.value = event
        if (endpointId != null) {
            _endpointFailures.update { it + (endpointId to event) }
        }
        refreshDiagnostics()
    }

    private fun clearEndpointHandshakeState(endpointId: String) {
        synchronized(preSessionLock) {
            preSessionBuffers.remove(endpointId)
            replayingPreSessionEndpoints.remove(endpointId)
        }
        payloadHandler.clearSource(endpointId)
        handshakeCoordinator.clearPeerConfirmation(endpointId)
    }

    override fun startAdvertisingAndDiscovery() = connectionController.startAdvertisingAndDiscovery()

    override fun stopAdvertisingAndDiscovery() = connectionController.stopAdvertisingAndDiscovery()

    override fun startAdvertisingOnly() = connectionController.startAdvertisingOnly()

    override fun stopAdvertisingOnly() = connectionController.stopAdvertisingOnly()

    override fun startDiscoveryOnly() = connectionController.startDiscoveryOnly()

    override fun stopDiscoveryOnly() = connectionController.stopDiscoveryOnly()

    fun disconnectAll() = connectionController.disconnectAll()

    override fun restartAdvertisingOnly() = connectionController.restartAdvertisingOnly()

    override fun requestConnection(endpointId: String) = connectionController.requestConnection(endpointId)

    override fun acceptConnection(endpointId: String) = connectionController.acceptConnection(endpointId)

    override fun rejectConnection(endpointId: String) = connectionController.rejectConnection(endpointId)

    override fun clearError() {
        _lastError.value = null
    }

    override fun sendPacket(endpointId: String, packet: MeshPacket) {
        packetDispatcher.sendDirectEncryptedPacket(endpointId, packet) {
            connectionController.clearTransportFlags()
            connectionController.scheduleRestart()
        }
    }

    override fun routeToDevice(finalDestDeviceId: String, packet: MeshPacket) {
        scope.launch(Dispatchers.IO) {
            val peers = getConnectedPeers()
            val result = meshRouter.buildAndRoute(
                finalDestDeviceId = finalDestDeviceId,
                plaintext = packet.content,
                connectedPeers = peers,
                timestamp = packet.timestamp
            )
            when (result) {
                is RoutingResult.Processed -> result.forwardTargets.forEach { packetDispatcher.dispatchTarget(it) }
                is RoutingResult.Queued -> Timber.i("Message queued for $finalDestDeviceId")
                is RoutingResult.UnknownDestination -> {
                    val localDisplayName = userProfileManager.getDisplayName()
                    messageRepository.insertMessage(
                        com.meshlink.app.domain.model.Message(
                            id = packet.messageId,
                            senderId = localDeviceId,
                            receiverId = finalDestDeviceId,
                            ciphertext = packet.content.toByteArray(Charsets.UTF_8),
                            timestamp = packet.timestamp,
                            delivered = false,
                            senderName = localDisplayName
                        )
                    )
                    Timber.w("Cannot route to $finalDestDeviceId — public key unknown, saved locally")
                }
                is RoutingResult.Drop -> Unit
            }
        }
    }

    override fun sendBroadcast(content: String) {
        scope.launch(Dispatchers.IO) {
            val peers = getConnectedPeers()
            val result = meshRouter.buildBroadcast(content, peers)
            if (result is RoutingResult.Processed) {
                result.forwardTargets.forEach { packetDispatcher.dispatchTarget(it) }
            }
        }
    }

    override fun sendSos(content: String) {
        sosCoordinator.sendSos(content)
    }

    override fun sendSosViaLoRa(content: String) {
        sosCoordinator.sendSosViaLoRa(content)
    }

    override fun cancelSos() {
        sosBeaconAdvertiser.stopAdvertising()
    }

    override fun disconnect(endpointId: String) = connectionController.disconnect(endpointId)

    override fun checkStalePeers(now: Long, timeoutMs: Long): List<String> = connectionController.checkStalePeers(now, timeoutMs)

    override fun pruneDisconnectedEntries(now: Long, maxAgeMs: Long) = connectionController.pruneDisconnectedEntries(now, maxAgeMs)

    override fun currentEndpointForName(deviceName: String): String? = nameToEndpointId[deviceName]

    override fun peerDeviceIdForEndpoint(endpointId: String): String? = endpointIdToDeviceId[endpointId]

    override fun getConnectedPeers(): Map<String, String> {
        return _connectionStates.value.entries
            .filter { it.value == ConnectionState.CONNECTED || it.value == ConnectionState.AUTHENTICATED }
            .map { it.key }
            .mapNotNull { ep -> endpointIdToDeviceId[ep]?.let { deviceId -> ep to deviceId } }
            .toMap()
    }

    override fun dispatchRawPacket(endpointId: String, packet: MeshPacket) {
        packetDispatcher.dispatchTarget(ForwardTarget(endpointId, packet))
    }

    override fun pauseScanning() = connectionController.pauseScanning()

    override fun resumeScanning() = connectionController.resumeScanning()

    override fun setBatteryOptimizationEnabled(enabled: Boolean) {
        adaptiveScanController.setOptimizationEnabled(enabled)
    }

    override fun onUserActive() = connectionController.onUserActive()

    override fun cleanup() {
        disconnectAll()
        synchronized(preSessionLock) {
            preSessionBuffers.clear()
            replayingPreSessionEndpoints.clear()
        }
        handshakeCoordinator.clearAllConfirmations()
        scope.cancel()
    }
}
