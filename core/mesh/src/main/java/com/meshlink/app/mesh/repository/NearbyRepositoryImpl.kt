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
import com.meshlink.app.domain.model.MeshDiagnosticsSnapshot
import com.meshlink.app.domain.model.MeshErrorCode
import com.meshlink.app.domain.model.MeshErrorEvent
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.PendingConnectionRequest
import com.meshlink.app.domain.model.QuarantinedSosBeacon
import com.meshlink.app.domain.model.SosPacketData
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
import com.meshlink.app.mesh.util.MAX_PACKET_BYTES
import com.meshlink.app.mesh.util.NearbyErrorMapper
import com.meshlink.app.mesh.util.NexusMeshLogger
import com.meshlink.app.mesh.util.toBytes
import com.meshlink.app.mesh.util.toMeshPacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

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
    private val sosBeaconAuthenticator: com.meshlink.app.mesh.transport.SosBeaconAuthenticator = com.meshlink.app.mesh.transport.SosBeaconAuthenticator(sosBeaconKeyStore)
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
        private const val SERVICE_ID = "com.meshlink.app"
        private val STRATEGY = Strategy.P2P_CLUSTER
        private const val CONNECTION_TIMEOUT_MS = 20_000L
        private const val HANDSHAKE_TIMEOUT_MS = 15_000L
    }

    @Volatile private var scanningPaused = false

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
    @Volatile private var lastReceivedSosSummary: String? = null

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

    @Volatile private var isAdvertising = false
    @Volatile private var isDiscovering = false
    @Volatile private var desiredAdvertising = false
    @Volatile private var desiredDiscovery = false

    /** deviceName -> current live endpointId (names are stable, endpointIds change per reconnect) */
    private val nameToEndpointId = ConcurrentHashMap<String, String>()

    /** Volatile Nearby endpointId -> stable peer crypto deviceId. Populated after ECDH handshake. */
    private val endpointIdToDeviceId = ConcurrentHashMap<String, String>()

    /** endpointId -> epoch ms of last received packet/handshake/result */
    private val lastSeenTimestamps = ConcurrentHashMap<String, Long>()

    /** endpointId -> epoch ms of transition to DISCONNECTED (for bounded cache pruning) */
    private val disconnectedTimestamps = ConcurrentHashMap<String, Long>()

    /** Per-endpoint timeout jobs for connection request & handshake stages. */
    private val timeoutJobs = ConcurrentHashMap<String, Job>()

    private fun refreshDiagnostics() {
        _diagnosticsSnapshot.value = MeshDiagnosticsSnapshot(
            localDeviceId = localDeviceId,
            localDisplayName = userProfileManager.getDisplayName(),
            isAdvertising = isAdvertising,
            isDiscovering = isDiscovering,
            messagesSentCount = messagesSentCount.get(),
            messagesReceivedCount = messagesReceivedCount.get(),
            lastReceivedSosSummary = lastReceivedSosSummary,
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

    private fun cancelTimeout(endpointId: String) {
        timeoutJobs.remove(endpointId)?.cancel()
    }

    private fun startTimeout(endpointId: String, timeoutMs: Long, code: MeshErrorCode, message: String) {
        cancelTimeout(endpointId)
        timeoutJobs[endpointId] = scope.launch {
            delay(timeoutMs)
            val state = _connectionStates.value[endpointId]
            if (state == ConnectionState.CONNECTING || state == ConnectionState.HANDSHAKING) {
                recordError(code, message, endpointId, "timeout=${timeoutMs}ms")
                _requestingEndpoints.update { it - endpointId }
                _pendingConnections.update { list -> list.filterNot { it.endpointId == endpointId } }
                nearbyClient.disconnectFromEndpoint(endpointId)
                handshakeManager.clearSession(endpointId)
                disconnectedTimestamps[endpointId] = System.currentTimeMillis()
                _connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
                refreshDiagnostics()
            }
        }
    }

    private val endpointDiscoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            meshLogger.logEvent("ENDPOINT_FOUND", "ep=$endpointId name=${info.endpointName}")
            adaptiveScanController.onDeviceFound()
            nameToEndpointId[info.endpointName] = endpointId
            _endpointFailures.update { it - endpointId }
            _discoveredDevices.update { current ->
                val filtered = current.filter { it.name != info.endpointName }
                filtered + DiscoveredDevice(endpointId, info.endpointName)
            }
            _connectionStates.update { it + (endpointId to ConnectionState.DISCOVERED) }
            refreshDiagnostics()

            if (autoConnectOnDiscovery) {
                val localName = userProfileManager.getDisplayName()
                if (localName >= info.endpointName) {
                    Timber.d("Initiating connection to ${info.endpointName} (tie-breaker)")
                    requestConnection(endpointId)
                } else {
                    Timber.d("Waiting for ${info.endpointName} to initiate connection (tie-breaker lost)")
                }
            }
        }

        override fun onEndpointLost(endpointId: String) {
            meshLogger.logEvent("ENDPOINT_LOST", "ep=$endpointId")
            _discoveredDevices.update { it.filter { d -> d.endpointId != endpointId } }
            nameToEndpointId.entries.removeIf { it.value == endpointId }
            _requestingEndpoints.update { it - endpointId }
            _pendingConnections.update { list -> list.filterNot { it.endpointId == endpointId } }
            _connectionStates.update { states ->
                val current = states[endpointId]
                if (current == ConnectionState.DISCOVERED ||
                    current == ConnectionState.CONNECTING ||
                    current == ConnectionState.HANDSHAKING
                ) {
                    cancelTimeout(endpointId)
                    states + (endpointId to ConnectionState.DISCONNECTED)
                } else {
                    states
                }
            }
            refreshDiagnostics()
        }
    }

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            cancelTimeout(endpointId)
            _requestingEndpoints.update { it - endpointId }

            val existingEndpoint = nameToEndpointId[info.endpointName]
            if (existingEndpoint != null && existingEndpoint != endpointId) {
                val state = _connectionStates.value[existingEndpoint]
                if (state == ConnectionState.CONNECTED || state == ConnectionState.AUTHENTICATED) {
                    meshLogger.logEvent("CONNECTION_REJECTED", "ep=$endpointId duplicate=${info.endpointName}")
                    nearbyClient.rejectConnection(endpointId, {}, {})
                    return
                }
            }

            nameToEndpointId[info.endpointName] = endpointId
            _endpointFailures.update { it - endpointId }
            _connectionStates.update { it + (endpointId to ConnectionState.CONNECTING) }
            meshLogger.logEvent(
                "CONNECTION_INITIATED",
                "ep=$endpointId name=${info.endpointName} token=${info.authenticationDigits} incoming=${info.isIncomingConnection}"
            )

            if (autoAcceptConnections) {
                nearbyClient.acceptConnection(
                    endpointId = endpointId,
                    payloadCallback = payloadCallback,
                    onSuccess = { meshLogger.logEvent("CONNECTION_ACCEPTED", "ep=$endpointId (auto)") },
                    onFailure = { e ->
                        val (code, msg) = NearbyErrorMapper.mapException(e)
                        recordError(code, msg, endpointId, "acceptConnection", e)
                    }
                )
            } else {
                val pending = PendingConnectionRequest(
                    endpointId = endpointId,
                    endpointName = info.endpointName,
                    authDigits = info.authenticationDigits,
                    isIncoming = info.isIncomingConnection,
                    timestampMs = System.currentTimeMillis()
                )
                _pendingConnections.update { list ->
                    list.filterNot { it.endpointId == endpointId } + pending
                }
                refreshDiagnostics()
            }
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            cancelTimeout(endpointId)
            _requestingEndpoints.update { it - endpointId }
            _pendingConnections.update { list -> list.filterNot { it.endpointId == endpointId } }

            if (result.status.isSuccess) {
                meshLogger.logEvent("CONNECTION_ESTABLISHED", "ep=$endpointId")
                lastSeenTimestamps[endpointId] = System.currentTimeMillis()
                _endpointFailures.update { it - endpointId }
                _connectionStates.update { it + (endpointId to ConnectionState.HANDSHAKING) }
                startTimeout(
                    endpointId = endpointId,
                    timeoutMs = HANDSHAKE_TIMEOUT_MS,
                    code = MeshErrorCode.HANDSHAKE_TIMEOUT,
                    message = "Secure ECDH handshake timed out. Please reconnect."
                )
                sendHandshakePacket(endpointId)
                scope.launch {
                    delay(500)
                    if (desiredDiscovery && !isDiscovering) startDiscoveryInternal()
                }
            } else {
                val (code, userMsg) = NearbyErrorMapper.mapStatusCode(
                    result.status.statusCode,
                    result.status.statusMessage
                )
                recordError(code, userMsg, endpointId, "status=${result.status.statusCode}")
                lastSeenTimestamps.remove(endpointId)
                disconnectedTimestamps[endpointId] = System.currentTimeMillis()
                _connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
                scheduleRestart()
            }
            refreshDiagnostics()
        }

        override fun onDisconnected(endpointId: String) {
            cancelTimeout(endpointId)
            _requestingEndpoints.update { it - endpointId }
            _pendingConnections.update { list -> list.filterNot { it.endpointId == endpointId } }
            _sasTokens.update { it - endpointId }
            meshLogger.logEvent("DISCONNECTED", "ep=$endpointId")
            handshakeManager.clearSession(endpointId)
            val deviceId = endpointIdToDeviceId.remove(endpointId)
            if (deviceId != null) {
                routingTable.removeRoutesFor(deviceId)
            }
            nameToEndpointId.entries.removeIf { it.value == endpointId }
            lastSeenTimestamps.remove(endpointId)
            disconnectedTimestamps[endpointId] = System.currentTimeMillis()
            _connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }

            adaptiveScanController.onUserActive()
            if (!scanningPaused) {
                if (desiredAdvertising) startAdvertisingInternal()
                if (desiredDiscovery) startDiscoveryInternal()
            }
            refreshDiagnostics()
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            lastSeenTimestamps[endpointId] = System.currentTimeMillis()
            if (payload.type != Payload.Type.BYTES) {
                recordError(
                    MeshErrorCode.INVALID_OR_OVERSIZED_PACKET,
                    "Ignored unsupported non-byte Nearby payload.",
                    endpointId,
                    "payloadType=${payload.type}"
                )
                return
            }
            val bytes = payload.asBytes()
            if (bytes == null || bytes.size > MAX_PACKET_BYTES) {
                meshLogger.logEvent("MALFORMED_DROPPED", "ep=$endpointId oversized=${bytes?.size ?: -1}")
                recordError(
                    MeshErrorCode.INVALID_OR_OVERSIZED_PACKET,
                    "Rejected oversized or empty packet from peer.",
                    endpointId,
                    "bytes=${bytes?.size ?: 0}"
                )
                return
            }

            val packet = bytes.toMeshPacket()
            if (packet == null) {
                meshLogger.logEvent("MALFORMED_DROPPED", "ep=$endpointId malformed_json")
                recordError(
                    MeshErrorCode.INVALID_OR_OVERSIZED_PACKET,
                    "Rejected malformed packet from peer.",
                    endpointId,
                    "malformed_json"
                )
                return
            }

            if (packet.type == MeshPacket.PacketType.HANDSHAKE) {
                handleHandshake(endpointId, packet)
                return
            }

            // Zero-trust gate: reject all non-HANDSHAKE traffic unless ECDH session is active
            val connState = _connectionStates.value[endpointId]
            val sessionKey = sessionKeyStore.getSessionKey(endpointId)
            if ((connState != ConnectionState.CONNECTED && connState != ConnectionState.AUTHENTICATED) || sessionKey == null) {
                recordError(
                    MeshErrorCode.UNAUTHENTICATED_PEER,
                    "Rejected packet from unauthenticated node.",
                    endpointId,
                    "type=${packet.type}"
                )
                return
            }

            // Link-layer AES-256-GCM decryption for SOS, ACK, and encrypted beacon-key exchange packets
            if (packet.type == MeshPacket.PacketType.STATUS_UPDATE && packet.content.startsWith("ENC1:")) {
                val decryptedJson = decryptLinkPayload(endpointId, packet.content.removePrefix("ENC1:"), sessionKey) ?: return
                try {
                    val obj = org.json.JSONObject(decryptedJson)
                    val secretB64 = obj.optString("beaconAuthSecret", "")
                    if (secretB64.isNotBlank()) {
                        val peerId = endpointIdToDeviceId[endpointId] ?: packet.senderId
                        val peerName = obj.optString("displayName", "").ifBlank { peerId }
                        val secretBytes = Base64.decode(secretB64, Base64.NO_WRAP)
                        sosBeaconKeyStore.registerPeerBeaconSecret(peerId, peerName, secretBytes)
                        Timber.i("Registered authenticated BLE beacon secret for peer=$peerId")
                    }
                } catch (e: Exception) {
                    Timber.w(e, "Failed to parse encrypted beacon key exchange from $endpointId")
                }
                return
            }

            val effectivePacket = if (packet.type == MeshPacket.PacketType.SOS || packet.type == MeshPacket.PacketType.ACK) {
                val decryptedStr = decryptLinkPayload(endpointId, packet.content, sessionKey) ?: return
                meshLogger.logEvent("DECRYPT_OK", "ep=$endpointId type=${packet.type} msgId=${packet.messageId}")
                packet.copy(content = decryptedStr)
            } else {
                packet
            }

            when (effectivePacket.type) {
                MeshPacket.PacketType.CHAT,
                MeshPacket.PacketType.ROUTED_CHAT,
                MeshPacket.PacketType.ACK,
                MeshPacket.PacketType.BROADCAST,
                MeshPacket.PacketType.SOS,
                MeshPacket.PacketType.STATUS_UPDATE,
                MeshPacket.PacketType.HEARTBEAT -> handleRoutedPacket(endpointId, effectivePacket)
                MeshPacket.PacketType.LOCATION_SYNC -> {
                    handleRoutedPacket(endpointId, effectivePacket)
                    scope.launch {
                        locationSyncManager.processIncomingSync(
                            effectivePacket.content,
                            endpointIdToDeviceId[endpointId]
                        )
                    }
                }
                MeshPacket.PacketType.HANDSHAKE -> Unit
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            if (update.status == PayloadTransferUpdate.Status.SUCCESS) {
                Timber.v("Payload delivered to $endpointId payloadId=${update.payloadId}")
            }
        }
    }

    private fun decryptLinkPayload(
        endpointId: String,
        base64Ciphertext: String,
        sessionKey: javax.crypto.SecretKey
    ): String? {
        val encryptedBytes = try {
            Base64.decode(base64Ciphertext, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            meshLogger.logEvent("DECRYPT_FAILED", "ep=$endpointId invalid_base64")
            recordError(
                MeshErrorCode.DECRYPTION_FAILED,
                "Failed to decode encrypted message from peer.",
                endpointId,
                "invalid_base64",
                e
            )
            return null
        }
        val plaintext = encryptionService.decrypt(encryptedBytes, sessionKey)
        if (plaintext == null) {
            meshLogger.logEvent("DECRYPT_FAILED", "ep=$endpointId bad_gcm_tag")
            recordError(
                MeshErrorCode.DECRYPTION_FAILED,
                "Security check failed: tampered or undecryptable SOS packet rejected.",
                endpointId,
                "gcm_auth_failed"
            )
            return null
        }
        return String(plaintext, Charsets.UTF_8)
    }

    init {
        scope.launch {
            while (true) {
                delay(30_000L)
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

        scope.launch {
            adaptiveScanController.scanStrategy.collect { strategy ->
                when (strategy) {
                    com.meshlink.app.domain.model.ScanStrategy.PAUSED -> {
                        Timber.w("Scan strategy PAUSED due to low battery.")
                        if (isDiscovering) {
                            nearbyClient.stopDiscovery()
                            meshtasticTransport.stopScanning()
                            isDiscovering = false
                            _isDiscoveringFlow.value = false
                            refreshDiagnostics()
                        }
                    }
                    com.meshlink.app.domain.model.ScanStrategy.INTERMITTENT,
                    com.meshlink.app.domain.model.ScanStrategy.CONTINUOUS -> {
                        if (desiredAdvertising && !isAdvertising) startAdvertisingInternal()
                        if (desiredDiscovery && !isDiscovering) startDiscoveryInternal()
                    }
                }
            }
        }

        meshtasticTransport.startScanning()
        sosBeaconAdvertiser.startScanning()

        scope.launch {
            sosBeaconAdvertiser.detectedBeacons.collect { beacon ->
                when (val outcome = sosBeaconAuthenticator.verifyAndClassify(beacon)) {
                    is com.meshlink.app.mesh.transport.SosBeaconAuthenticator.VerificationOutcome.Verified -> {
                        val beaconJson = if (beacon.hasValidLocation && beacon.latitude != null && beacon.longitude != null) {
                            """{"emergencyType": "${beacon.emergencyType.name}", "severity": ${beacon.severity}, "lat": ${beacon.latitude}, "lon": ${beacon.longitude}, "verifiedBleBeacon": true}"""
                        } else {
                            """{"emergencyType": "${beacon.emergencyType.name}", "severity": ${beacon.severity}, "verifiedBleBeacon": true}"""
                        }.trimIndent()

                        val domainPacket = MeshPacket(
                            senderId = outcome.deviceId,
                            receiverId = MeshPacket.BROADCAST_DEST,
                            content = beaconJson,
                            timestamp = System.currentTimeMillis(),
                            type = MeshPacket.PacketType.SOS,
                            messageId = if (beacon.nonce != null) {
                                "sos-${beacon.deviceIdHash}-${beacon.timestampDelta}-${beacon.nonce}"
                            } else {
                                "sos-${beacon.deviceIdHash}-${beacon.timestampDelta}"
                            },
                            originId = outcome.deviceId,
                            finalDestId = MeshPacket.BROADCAST_DEST,
                            hopCount = 0,
                            maxHops = 3,
                            priority = 100,
                            senderName = "${outcome.displayName} (Verified BLE)"
                        )

                        val result = meshRouter.route("sos-beacon-verified", domainPacket, _connectionStates.value.mapValues { it.key })
                        handleRoutingResult(result, domainPacket, "sos-beacon-verified")
                        _incomingPackets.emit(domainPacket)
                    }
                    is com.meshlink.app.mesh.transport.SosBeaconAuthenticator.VerificationOutcome.Quarantined -> {
                        meshLogger.logEvent(
                            "BLE_BEACON_QUARANTINED",
                            "hash=${beacon.deviceIdHash} reason=${outcome.reason} listed=${outcome.acceptedIntoList}"
                        )
                    }
                }
            }
        }

        scope.launch {
            meshtasticTransport.incomingPackets.collect { domainPacket ->
                val result = meshRouter.route("meshtastic", domainPacket, _connectionStates.value.mapValues { it.key })
                handleRoutingResult(result, domainPacket, "meshtastic")
                _incomingPackets.emit(domainPacket)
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

    private fun sendHandshakePacket(endpointId: String) {
        val packet = handshakeManager.createHandshakePacket(localDeviceId, endpointId)
        val payload = Payload.fromBytes(packet.toBytes())
        nearbyClient.sendPayload(
            endpointId = endpointId,
            payload = payload,
            onSuccess = { Timber.d("Handshake sent to $endpointId") },
            onFailure = { e ->
                val (code, msg) = NearbyErrorMapper.mapException(e)
                recordError(code, msg, endpointId, "sendHandshake", e)
            }
        )
    }

    private fun handleHandshake(endpointId: String, packet: MeshPacket) {
        Timber.d("HANDSHAKE received from $endpointId (peerId=${packet.senderId})")
        scope.launch(Dispatchers.IO) {
            val success = handshakeManager.processHandshake(endpointId, packet.senderId, packet.content)
            cancelTimeout(endpointId)
            if (success) {
                lastSeenTimestamps[endpointId] = System.currentTimeMillis()
                endpointIdToDeviceId[endpointId] = packet.senderId
                routingTable.addLink(localDeviceId, packet.senderId)
                _connectionStates.update { it + (endpointId to ConnectionState.AUTHENTICATED) }

                val peerPubKeyBytes = Base64.decode(packet.content, Base64.NO_WRAP)
                val sas = handshakeManager.computeSAS(peerPubKeyBytes)
                _sasTokens.update { it + (endpointId to sas) }

                val existingDevice = deviceRepository.getDeviceById(packet.senderId)
                deviceRepository.upsertDevice(
                    KnownDevice(
                        deviceId = packet.senderId,
                        displayName = nameToEndpointId.entries
                            .firstOrNull { it.value == endpointId }?.key
                            ?: existingDevice?.displayName
                            ?: packet.senderId,
                        publicKey = peerPubKeyBytes,
                        lastSeen = System.currentTimeMillis(),
                        lastLatitude = existingDevice?.lastLatitude,
                        lastLongitude = existingDevice?.lastLongitude,
                        isVerified = existingDevice?.isVerified ?: false
                    )
                )

                val peers = getConnectedPeers()
                val pending = meshRouter.flushPendingQueue(peers)
                pending.forEach { target -> dispatchToNearby(target) }

                locationSyncManager.onPeerConnected(packet.senderId)
                sessionKeyStore.getSessionKey(endpointId)?.let { sessionKey ->
                    try {
                        val beaconJson = org.json.JSONObject().apply {
                            put("beaconAuthSecret", Base64.encodeToString(sosBeaconKeyStore.getOrCreateLocalSecret(), Base64.NO_WRAP))
                            put("displayName", userProfileManager.getDisplayName())
                        }.toString()
                        val encBytes = encryptionService.encrypt(beaconJson.toByteArray(Charsets.UTF_8), sessionKey)
                        val keyPacket = MeshPacket(
                            senderId = localDeviceId,
                            receiverId = packet.senderId,
                            content = "ENC1:" + Base64.encodeToString(encBytes, Base64.NO_WRAP),
                            timestamp = System.currentTimeMillis(),
                            type = MeshPacket.PacketType.STATUS_UPDATE,
                            originId = localDeviceId,
                            finalDestId = packet.senderId
                        )
                        nearbyClient.sendPayload(
                            endpointId = endpointId,
                            payload = Payload.fromBytes(keyPacket.toBytes()),
                            onSuccess = { Timber.d("Shared encrypted BLE beacon secret with ${packet.senderId}") },
                            onFailure = { e -> Timber.w(e, "Failed to share BLE beacon secret with ${packet.senderId}") }
                        )
                    } catch (e: Exception) {
                        Timber.w(e, "Failed encrypting BLE beacon secret for ${packet.senderId}")
                    }
                }
                meshLogger.logEvent("HANDSHAKE_OK", "ep=$endpointId peer=${packet.senderId} sas=$sas flushed=${pending.size}")
                refreshDiagnostics()
            } else {
                meshLogger.logEvent("HANDSHAKE_FAILED", "ep=$endpointId peer=${packet.senderId}")
                recordError(
                    MeshErrorCode.DECRYPTION_FAILED,
                    "Security handshake failed for peer (key mismatch or invalid key).",
                    endpointId,
                    "handshake_failed"
                )
                disconnect(endpointId)
            }
        }
    }

    private fun handleRoutedPacket(fromEndpointId: String, packet: MeshPacket) {
        scope.launch(Dispatchers.IO) {
            if (packet.type == MeshPacket.PacketType.CHAT &&
                packet.hopCount == 0 && packet.finalDestId == localDeviceId
            ) {
                handleDirectChat(fromEndpointId, packet)
                return@launch
            }

            val peers = getConnectedPeers()
            val result = meshRouter.route(fromEndpointId, packet, peers)
            handleRoutingResult(result, packet, fromEndpointId)
        }
    }

    private fun handleRoutingResult(result: RoutingResult, packet: MeshPacket, from: String) {
        when (result) {
            is RoutingResult.Drop -> {
                if (packet.type == MeshPacket.PacketType.SOS ||
                    packet.type == MeshPacket.PacketType.CHAT ||
                    packet.type == MeshPacket.PacketType.ACK
                ) {
                    val reason = when {
                        packet.routeHistory.contains(localDeviceId) -> "loop"
                        packet.hopCount >= packet.maxHops -> "ttl"
                        else -> "replay"
                    }
                    if (reason == "replay") {
                        meshLogger.logEvent("REPLAY_DROPPED", "ep=$from type=${packet.type} msgId=${packet.messageId}")
                        recordError(
                            MeshErrorCode.REPLAYED_MESSAGE,
                            "Dropped duplicate or replayed ${packet.type.name} packet.",
                            from,
                            "msgId=${packet.messageId}"
                        )
                    } else {
                        meshLogger.logEvent("PACKET_DROPPED", "ep=$from reason=$reason msgId=${packet.messageId}")
                    }
                    refreshDiagnostics()
                }
            }
            is RoutingResult.Processed -> {
                if (packet.type == MeshPacket.PacketType.SOS && packet.originId != localDeviceId) {
                    messagesReceivedCount.incrementAndGet()
                    val parsed = SosPacketData.fromJson(packet.content)
                    val gpsLabel = if (parsed?.hasValidLocation == true) "GPS" else "no GPS"
                    val timeLabel = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(packet.timestamp))
                    val senderLabel = packet.senderName.ifBlank { packet.originId.take(8) }
                    lastReceivedSosSummary = "${parsed?.emergencyType?.name ?: "SOS"} sev=${parsed?.severity ?: 5} from $senderLabel ($gpsLabel) @ $timeLabel"
                    meshLogger.logEvent("SOS_RECEIVED", "ep=$from msgId=${packet.messageId} from=${packet.originId}")
                    refreshDiagnostics()
                } else if (packet.type == MeshPacket.PacketType.ACK && packet.finalDestId == localDeviceId) {
                    messagesReceivedCount.incrementAndGet()
                    meshLogger.logEvent("ACK_RECEIVED", "ep=$from ackFor=${packet.content}")
                    refreshDiagnostics()
                    scope.launch { _incomingPackets.emit(packet) }
                }

                result.localMessage?.let { msg ->
                    if (packet.type != MeshPacket.PacketType.SOS) {
                        messagesReceivedCount.incrementAndGet()
                        refreshDiagnostics()
                    }
                    scope.launch {
                        _incomingPackets.emit(
                            packet.copy(content = String(msg.ciphertext, Charsets.UTF_8))
                        )
                    }
                }
                result.forwardTargets.forEach { target -> dispatchTarget(target) }
            }
            else -> Unit
        }
    }

    private suspend fun handleDirectChat(fromEndpointId: String, packet: MeshPacket) {
        if (!sessionKeyStore.isNewMessage(packet.messageId)) {
            meshLogger.logEvent("REPLAY_DROPPED", "ep=$fromEndpointId type=CHAT msgId=${packet.messageId}")
            recordError(MeshErrorCode.REPLAYED_MESSAGE, "Dropped duplicate chat message.", fromEndpointId, packet.messageId)
            return
        }

        val sessionKey = sessionKeyStore.getSessionKey(fromEndpointId) ?: run {
            recordError(MeshErrorCode.UNAUTHENTICATED_PEER, "No session key for peer.", fromEndpointId)
            return
        }

        val encryptedBytes = Base64.decode(packet.content, Base64.NO_WRAP)
        val plaintext = encryptionService.decrypt(encryptedBytes, sessionKey) ?: run {
            meshLogger.logEvent("DECRYPT_FAILED", "ep=$fromEndpointId type=CHAT")
            recordError(MeshErrorCode.DECRYPTION_FAILED, "Failed to decrypt message from peer.", fromEndpointId)
            return
        }

        val plaintextStr = String(plaintext, Charsets.UTF_8)
        messageRepository.insertMessage(
            com.meshlink.app.domain.model.Message(
                id = packet.messageId,
                senderId = packet.originId,
                receiverId = localDeviceId,
                ciphertext = plaintext,
                timestamp = packet.timestamp,
                delivered = true,
                senderName = packet.senderName,
                routeHistory = packet.routeHistory
            )
        )

        if (packet.senderName.isNotEmpty()) {
            val existingDevice = deviceRepository.getDeviceById(packet.originId)
            if (existingDevice != null && existingDevice.displayName != packet.senderName) {
                deviceRepository.updateDisplayName(packet.originId, packet.senderName)
            }
        }

        messagesReceivedCount.incrementAndGet()
        refreshDiagnostics()
        _incomingPackets.emit(packet.copy(content = plaintextStr))
    }

    override fun startAdvertisingAndDiscovery() {
        desiredAdvertising = true
        desiredDiscovery = true
        startAdvertisingInternal()
        startDiscoveryInternal()
    }

    override fun stopAdvertisingAndDiscovery() {
        desiredAdvertising = false
        desiredDiscovery = false
        nearbyClient.stopAdvertising()
        nearbyClient.stopDiscovery()
        isAdvertising = false
        isDiscovering = false
        _isAdvertisingFlow.value = false
        _isDiscoveringFlow.value = false
        _discoveredDevices.value = emptyList()
        meshtasticTransport.stop()
        sosBeaconAdvertiser.stopScanning()
        meshLogger.logEvent("ADVERTISING_STOPPED")
        meshLogger.logEvent("DISCOVERY_STOPPED")
        refreshDiagnostics()
    }

    override fun startAdvertisingOnly() {
        desiredAdvertising = true
        scanningPaused = false
        startAdvertisingInternal()
    }

    override fun stopAdvertisingOnly() {
        desiredAdvertising = false
        nearbyClient.stopAdvertising()
        isAdvertising = false
        _isAdvertisingFlow.value = false
        meshLogger.logEvent("ADVERTISING_STOPPED")
        refreshDiagnostics()
    }

    override fun startDiscoveryOnly() {
        desiredDiscovery = true
        scanningPaused = false
        startDiscoveryInternal()
    }

    override fun stopDiscoveryOnly() {
        desiredDiscovery = false
        nearbyClient.stopDiscovery()
        isDiscovering = false
        _isDiscoveringFlow.value = false
        _discoveredDevices.value = emptyList()
        meshLogger.logEvent("DISCOVERY_STOPPED")
        refreshDiagnostics()
    }

    fun disconnectAll() {
        timeoutJobs.values.forEach { it.cancel() }
        timeoutJobs.clear()
        nearbyClient.stopAllEndpoints()
        lastSeenTimestamps.clear()
        disconnectedTimestamps.clear()
        _requestingEndpoints.value = emptySet()
        _pendingConnections.value = emptyList()
        _sasTokens.value = emptyMap()
        _connectionStates.value = emptyMap()
        routingTable.clear()
        meshtasticTransport.stop()
        sosBeaconAdvertiser.cleanup()
        refreshDiagnostics()
    }

    override fun restartAdvertisingOnly() {
        nearbyClient.stopAdvertising()
        isAdvertising = false
        _isAdvertisingFlow.value = false
        desiredAdvertising = true
        startAdvertisingInternal()
    }

    override fun requestConnection(endpointId: String) {
        _endpointFailures.update { it - endpointId }
        _requestingEndpoints.update { it + endpointId }
        _connectionStates.update { it + (endpointId to ConnectionState.CONNECTING) }
        meshLogger.logEvent("CONNECTION_REQUESTED", "ep=$endpointId")
        startTimeout(
            endpointId = endpointId,
            timeoutMs = CONNECTION_TIMEOUT_MS,
            code = MeshErrorCode.CONNECTION_TIMEOUT,
            message = "Connection request timed out. Ensure remote device is advertising."
        )
        nearbyClient.requestConnection(
            name = userProfileManager.getDisplayName(),
            endpointId = endpointId,
            lifecycleCallback = connectionLifecycleCallback,
            onSuccess = { Timber.d("Connection requested to $endpointId") },
            onFailure = { e ->
                cancelTimeout(endpointId)
                _requestingEndpoints.update { it - endpointId }
                val (code, userMsg) = NearbyErrorMapper.mapException(e)
                recordError(code, userMsg, endpointId, "requestConnection", e)
                _connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
            }
        )
        refreshDiagnostics()
    }

    override fun acceptConnection(endpointId: String) {
        _pendingConnections.update { list -> list.filterNot { it.endpointId == endpointId } }
        meshLogger.logEvent("CONNECTION_ACCEPTED", "ep=$endpointId")
        startTimeout(
            endpointId = endpointId,
            timeoutMs = CONNECTION_TIMEOUT_MS,
            code = MeshErrorCode.CONNECTION_TIMEOUT,
            message = "Waiting for peer to accept timed out."
        )
        nearbyClient.acceptConnection(
            endpointId = endpointId,
            payloadCallback = payloadCallback,
            onSuccess = { Timber.d("Accepted connection $endpointId") },
            onFailure = { e ->
                cancelTimeout(endpointId)
                val (code, userMsg) = NearbyErrorMapper.mapException(e)
                recordError(code, userMsg, endpointId, "acceptConnection", e)
                _connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
            }
        )
        refreshDiagnostics()
    }

    override fun rejectConnection(endpointId: String) {
        cancelTimeout(endpointId)
        _pendingConnections.update { list -> list.filterNot { it.endpointId == endpointId } }
        meshLogger.logEvent("CONNECTION_REJECTED", "ep=$endpointId (local)")
        nearbyClient.rejectConnection(
            endpointId = endpointId,
            onSuccess = {
                _connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
                refreshDiagnostics()
            },
            onFailure = { e ->
                val (code, userMsg) = NearbyErrorMapper.mapException(e)
                recordError(code, userMsg, endpointId, "rejectConnection", e)
            }
        )
    }

    override fun clearError() {
        _lastError.value = null
    }

    override fun sendPacket(endpointId: String, packet: MeshPacket) {
        val state = _connectionStates.value[endpointId]
        if (state != ConnectionState.CONNECTED && state != ConnectionState.AUTHENTICATED) {
            Timber.w("sendPacket: dropping — state=$state for $endpointId")
            return
        }
        val peerDeviceId = endpointIdToDeviceId[endpointId] ?: run {
            Timber.e("sendPacket: no peerDeviceId for $endpointId despite CONNECTED state")
            return
        }
        scope.launch(Dispatchers.IO) {
            val sessionKey = sessionKeyStore.getSessionKey(endpointId) ?: return@launch
            val plaintextBytes = packet.content.toByteArray(Charsets.UTF_8)
            val encryptedBytes = encryptionService.encrypt(plaintextBytes, sessionKey)
            val encryptedContent = Base64.encodeToString(encryptedBytes, Base64.NO_WRAP)
            val localDisplayName = userProfileManager.getDisplayName()
            val securePacket = packet.copy(
                content = encryptedContent,
                originId = localDeviceId,
                finalDestId = peerDeviceId,
                senderName = localDisplayName
            )
            messageRepository.insertMessage(
                com.meshlink.app.domain.model.Message(
                    id = securePacket.messageId,
                    senderId = localDeviceId,
                    receiverId = peerDeviceId,
                    ciphertext = plaintextBytes,
                    timestamp = securePacket.timestamp,
                    delivered = false,
                    senderName = localDisplayName
                )
            )
            val payload = Payload.fromBytes(securePacket.toBytes())
            nearbyClient.sendPayload(
                endpointId = endpointId,
                payload = payload,
                onSuccess = {
                    messagesSentCount.incrementAndGet()
                    refreshDiagnostics()
                },
                onFailure = { e ->
                    val (code, msg) = NearbyErrorMapper.mapException(e)
                    recordError(code, msg, endpointId, "sendPacket", e)
                    disconnect(endpointId)
                    isAdvertising = false
                    isDiscovering = false
                    _isAdvertisingFlow.value = false
                    _isDiscoveringFlow.value = false
                    scheduleRestart()
                }
            )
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
                is RoutingResult.Processed -> result.forwardTargets.forEach { dispatchTarget(it) }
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
                        val parsedSev = json.optInt("severity", 5)
                        if (parsedSev in 1..5) severity = parsedSev
                    }
                } catch (e: Exception) {
                    Timber.w(e, "NearbyRepositoryImpl: failed to parse JSON for SOS beacon advertising")
                }
            }

            val peers = getConnectedPeers()
            val result = meshRouter.buildSos(finalContent, peers)
            if (result is RoutingResult.Processed) {
                if (result.forwardTargets.isEmpty()) {
                    recordError(
                        MeshErrorCode.TRANSMISSION_FAILED,
                        "No connected peer right now — SOS queued for delivery when a peer connects.",
                        detail = "sendSos_no_peers"
                    )
                }
                result.forwardTargets.forEach { dispatchTarget(it) }
            }

            val encoded = com.meshlink.app.mesh.transport.SosBeaconCodec.encode(
                deviceId = localDeviceId,
                latitude = beaconLat,
                longitude = beaconLon,
                emergencyType = emergencyType,
                severity = severity,
                nowMs = nowMs,
                nonce = nonce,
                authSecret = sosBeaconKeyStore.getOrCreateLocalSecret()
            )
            sosBeaconAdvertiser.startAdvertising(encoded)
        }
    }

    override fun sendSosViaLoRa(content: String) {
        scope.launch(Dispatchers.IO) {
            val loraPacket = MeshPacket(
                senderId = localDeviceId,
                receiverId = MeshPacket.BROADCAST_DEST,
                content = content,
                timestamp = System.currentTimeMillis(),
                type = MeshPacket.PacketType.SOS,
                messageId = "lora-${java.util.UUID.randomUUID()}",
                originId = localDeviceId,
                finalDestId = MeshPacket.BROADCAST_DEST,
                hopCount = 0,
                maxHops = 3,
                priority = 100
            )
            runCatching { meshtasticTransport.send(loraPacket) }
                .onFailure { Timber.w(it, "NearbyRepositoryImpl: Meshtastic LoRa send unavailable, using Nearby/BLE fallback") }
        }
        sendSos(content)
    }

    override fun cancelSos() {
        sosBeaconAdvertiser.stopAdvertising()
    }

    override fun disconnect(endpointId: String) {
        cancelTimeout(endpointId)
        _requestingEndpoints.update { it - endpointId }
        _pendingConnections.update { list -> list.filterNot { it.endpointId == endpointId } }
        _sasTokens.update { it - endpointId }
        nearbyClient.disconnectFromEndpoint(endpointId)
        handshakeManager.clearSession(endpointId)
        val deviceId = endpointIdToDeviceId.remove(endpointId)
        if (deviceId != null) {
            routingTable.removeRoutesFor(deviceId)
        }
        nameToEndpointId.entries.removeIf { it.value == endpointId }
        lastSeenTimestamps.remove(endpointId)
        disconnectedTimestamps[endpointId] = System.currentTimeMillis()
        _connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
        meshLogger.logEvent("DISCONNECTED", "ep=$endpointId (local)")
        refreshDiagnostics()
    }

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

    private fun dispatchToNearby(target: ForwardTarget) {
        val (endpointId, packet) = target
        val state = _connectionStates.value[endpointId]
        if (state != ConnectionState.CONNECTED && state != ConnectionState.AUTHENTICATED) {
            Timber.w("dispatchToNearby: skipping $endpointId — state=$state")
            return
        }

        val sessionKey = sessionKeyStore.getSessionKey(endpointId)
        if (sessionKey == null) {
            recordError(
                MeshErrorCode.UNAUTHENTICATED_PEER,
                "Cannot send packet: secure session not established.",
                endpointId,
                "type=${packet.type}"
            )
            return
        }

        // Link-layer AES-256-GCM encryption for SOS & ACK packets over Nearby wire
        val wirePacket = if (packet.type == MeshPacket.PacketType.SOS || packet.type == MeshPacket.PacketType.ACK) {
            val encryptedBytes = encryptionService.encrypt(packet.content.toByteArray(Charsets.UTF_8), sessionKey)
            val encryptedBase64 = Base64.encodeToString(encryptedBytes, Base64.NO_WRAP)
            packet.copy(content = encryptedBase64)
        } else {
            packet
        }

        val wireBytes = wirePacket.toBytes()
        if (wireBytes.size > MAX_PACKET_BYTES) {
            recordError(
                MeshErrorCode.INVALID_OR_OVERSIZED_PACKET,
                "Message exceeds Nearby packet size limit (${MAX_PACKET_BYTES} bytes).",
                endpointId,
                "size=${wireBytes.size}"
            )
            return
        }

        val payload = Payload.fromBytes(wireBytes)
        nearbyClient.sendPayload(
            endpointId = endpointId,
            payload = payload,
            onSuccess = {
                messagesSentCount.incrementAndGet()
                when (packet.type) {
                    MeshPacket.PacketType.SOS -> meshLogger.logEvent("SOS_SENT", "ep=$endpointId msgId=${packet.messageId}")
                    MeshPacket.PacketType.ACK -> meshLogger.logEvent("ACK_SENT", "ep=$endpointId ackFor=${packet.content}")
                    else -> Timber.d("Forwarded ${packet.type} msgId=${packet.messageId} hop=${packet.hopCount} -> $endpointId")
                }
                refreshDiagnostics()
            },
            onFailure = { e ->
                val (code, userMsg) = NearbyErrorMapper.mapException(e)
                recordError(code, userMsg, endpointId, "sendPayload_${packet.type}", e)
                disconnect(endpointId)
            }
        )
    }

    override fun dispatchRawPacket(endpointId: String, packet: MeshPacket) {
        dispatchTarget(ForwardTarget(endpointId, packet))
    }

    override fun pauseScanning() {
        adaptiveScanController.setManualPause(true)
        if (scanningPaused) return
        scanningPaused = true
        nearbyClient.stopAdvertising()
        nearbyClient.stopDiscovery()
        isAdvertising = false
        isDiscovering = false
        _isAdvertisingFlow.value = false
        _isDiscoveringFlow.value = false
        meshLogger.logEvent("ADVERTISING_STOPPED", "paused")
        meshLogger.logEvent("DISCOVERY_STOPPED", "paused")
        refreshDiagnostics()
    }

    override fun resumeScanning() {
        adaptiveScanController.setManualPause(false)
        if (!scanningPaused) return
        scanningPaused = false
        adaptiveScanController.onUserActive()
        if (desiredAdvertising) startAdvertisingInternal()
        if (desiredDiscovery) startDiscoveryInternal()
    }

    override fun setBatteryOptimizationEnabled(enabled: Boolean) {
        adaptiveScanController.setOptimizationEnabled(enabled)
    }

    override fun onUserActive() {
        adaptiveScanController.onUserActive()
        if (adaptiveScanController.scanStrategy.value != com.meshlink.app.domain.model.ScanStrategy.PAUSED) {
            if (desiredAdvertising) startAdvertisingInternal()
            if (desiredDiscovery) startDiscoveryInternal()
        }
    }

    private fun scheduleRestart() {
        scope.launch {
            adaptiveScanController.onRestartComplete()
            val delay = adaptiveScanController.nextRestartDelayMs
            Timber.d("scheduleRestart: waiting ${delay}ms before next scan cycle")

            nearbyClient.stopAdvertising()
            nearbyClient.stopDiscovery()
            isAdvertising = false
            isDiscovering = false
            _isAdvertisingFlow.value = false
            _isDiscoveringFlow.value = false

            delay(delay)
            if (!scanningPaused) {
                if (desiredAdvertising) startAdvertisingInternal()
                if (desiredDiscovery) startDiscoveryInternal()
            }
        }
    }

    private fun startAdvertisingInternal() {
        if (isAdvertising) return
        nearbyClient.stopAdvertising()
        val currentName = userProfileManager.getDisplayName()
        nearbyClient.startAdvertising(
            name = currentName,
            serviceId = SERVICE_ID,
            lifecycleCallback = connectionLifecycleCallback,
            options = AdvertisingOptions.Builder().setStrategy(STRATEGY).build(),
            onSuccess = {
                isAdvertising = true
                _isAdvertisingFlow.value = true
                meshLogger.logEvent("ADVERTISING_STARTED", "name=$currentName strategy=$STRATEGY")
                refreshDiagnostics()
            },
            onFailure = { e ->
                isAdvertising = false
                _isAdvertisingFlow.value = false
                val (code, userMsg) = NearbyErrorMapper.mapException(e)
                recordError(
                    if (code == MeshErrorCode.UNKNOWN) MeshErrorCode.ADVERTISING_FAILED else code,
                    userMsg,
                    detail = "startAdvertising",
                    throwable = e
                )
            }
        )
    }

    private fun startDiscoveryInternal() {
        if (isDiscovering) return
        nearbyClient.stopDiscovery()
        nearbyClient.startDiscovery(
            serviceId = SERVICE_ID,
            discoveryCallback = endpointDiscoveryCallback,
            options = DiscoveryOptions.Builder().setStrategy(STRATEGY).build(),
            onSuccess = {
                isDiscovering = true
                _isDiscoveringFlow.value = true
                meshLogger.logEvent("DISCOVERY_STARTED", "strategy=$STRATEGY")
                refreshDiagnostics()
            },
            onFailure = { e ->
                isDiscovering = false
                _isDiscoveringFlow.value = false
                val (code, userMsg) = NearbyErrorMapper.mapException(e)
                recordError(
                    if (code == MeshErrorCode.UNKNOWN) MeshErrorCode.DISCOVERY_FAILED else code,
                    userMsg,
                    detail = "startDiscovery",
                    throwable = e
                )
            }
        )
    }

    override fun cleanup() {
        disconnectAll()
        scope.cancel()
    }
}
