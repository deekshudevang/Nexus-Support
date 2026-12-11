package com.meshlink.app.mesh.repository

import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.Strategy
import com.meshlink.app.crypto.session.HandshakeManager
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.DiscoveredDevice
import com.meshlink.app.domain.model.MeshErrorCode
import com.meshlink.app.domain.model.PendingConnectionRequest
import com.meshlink.app.domain.model.ScanStrategy
import com.meshlink.app.domain.repository.UserProfileManager
import com.meshlink.app.mesh.battery.AdaptiveScanController
import com.meshlink.app.mesh.routing.RoutingTable
import com.meshlink.app.mesh.transport.MeshtasticTransport
import com.meshlink.app.mesh.transport.NearbyClient
import com.meshlink.app.mesh.transport.SosBeaconAdvertiser
import com.meshlink.app.mesh.util.NearbyErrorMapper
import com.meshlink.app.mesh.util.NexusMeshLogger
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

internal data class NearbyConnectionStateBags(
    val discoveredDevices: MutableStateFlow<List<DiscoveredDevice>>,
    val connectionStates: MutableStateFlow<Map<String, ConnectionState>>,
    val isAdvertisingFlow: MutableStateFlow<Boolean>,
    val isDiscoveringFlow: MutableStateFlow<Boolean>,
    val requestingEndpoints: MutableStateFlow<Set<String>>,
    val pendingConnections: MutableStateFlow<List<PendingConnectionRequest>>,
    val endpointFailures: MutableStateFlow<Map<String, com.meshlink.app.domain.model.MeshErrorEvent>>,
    val sasTokens: MutableStateFlow<Map<String, String>>,
    val nameToEndpointId: ConcurrentHashMap<String, String>,
    val endpointIdToDeviceId: ConcurrentHashMap<String, String>,
    val lastSeenTimestamps: ConcurrentHashMap<String, Long>,
    val disconnectedTimestamps: ConcurrentHashMap<String, Long>
)

internal data class NearbyConnectionDeps(
    val nearbyClient: NearbyClient,
    val handshakeManager: HandshakeManager,
    val routingTable: RoutingTable,
    val adaptiveScanController: AdaptiveScanController,
    val userProfileManager: UserProfileManager,
    val meshtasticTransport: MeshtasticTransport,
    val sosBeaconAdvertiser: SosBeaconAdvertiser,
    val meshLogger: NexusMeshLogger,
    val scope: CoroutineScope,
    val preSessionLock: Any,
    val autoConnectOnDiscovery: Boolean,
    val autoAcceptConnections: Boolean,
    val serviceId: String,
    val strategy: Strategy,
    val connectionTimeoutMs: Long,
    val handshakeTimeoutMs: Long,
    val state: NearbyConnectionStateBags,
    val handshakeCoordinatorProvider: () -> NearbyHandshakeCoordinator,
    val discoveryCallbackProvider: () -> EndpointDiscoveryCallback,
    val lifecycleCallbackProvider: () -> ConnectionLifecycleCallback,
    val payloadCallbackProvider: () -> PayloadCallback,
    val clearEndpointHandshakeState: (String) -> Unit,
    val recordError: (MeshErrorCode, String, String?, String, Throwable?) -> Unit,
    val refreshDiagnostics: () -> Unit
)

/**
 * Manages Nearby advertising/discovery lifecycle, connection setup/teardown timeouts,
 * unexpected-drop auto-reconnect state, and stale/disconnected peer eviction.
 */
internal class NearbyConnectionController(
    private val deps: NearbyConnectionDeps
) {
    @Volatile
    var scanningPaused: Boolean = false
        private set

    @Volatile
    var isAdvertising: Boolean = false
        private set

    @Volatile
    var isDiscovering: Boolean = false
        private set

    @Volatile
    var desiredAdvertising: Boolean = false
        private set

    @Volatile
    var desiredDiscovery: Boolean = false
        private set

    private val endpointIdToName = ConcurrentHashMap<String, String>()
    private val autoReconnectPeerNames = ConcurrentHashMap.newKeySet<String>()
    private val manualDisconnectEndpoints = ConcurrentHashMap.newKeySet<String>()
    private val timeoutJobs = ConcurrentHashMap<String, Job>()

    fun clearTransportFlags() {
        isAdvertising = false
        isDiscovering = false
        deps.state.isAdvertisingFlow.value = false
        deps.state.isDiscoveringFlow.value = false
    }

    fun cancelTimeout(endpointId: String) {
        timeoutJobs.remove(endpointId)?.cancel()
    }

    fun startTimeout(endpointId: String, timeoutMs: Long, code: MeshErrorCode, message: String) {
        cancelTimeout(endpointId)
        timeoutJobs[endpointId] = deps.scope.launch {
            delay(timeoutMs)
            val state = deps.state.connectionStates.value[endpointId]
            if (state == ConnectionState.CONNECTING || state == ConnectionState.HANDSHAKING) {
                deps.recordError(code, message, endpointId, "timeout=${timeoutMs}ms", null)
                deps.state.requestingEndpoints.update { it - endpointId }
                deps.state.pendingConnections.update { list -> list.filterNot { it.endpointId == endpointId } }
                deps.nearbyClient.disconnectFromEndpoint(endpointId)
                deps.handshakeManager.clearSession(endpointId)
                deps.clearEndpointHandshakeState(endpointId)
                deps.state.disconnectedTimestamps[endpointId] = System.currentTimeMillis()
                deps.state.connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
                deps.refreshDiagnostics()
            }
        }
    }

    fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
        deps.meshLogger.logEvent("ENDPOINT_FOUND", "ep=$endpointId name=${info.endpointName}")
        deps.adaptiveScanController.onDeviceFound()
        deps.state.nameToEndpointId[info.endpointName] = endpointId
        endpointIdToName[endpointId] = info.endpointName
        deps.state.endpointFailures.update { it - endpointId }
        deps.state.discoveredDevices.update { current ->
            val filtered = current.filter { it.name != info.endpointName }
            filtered + DiscoveredDevice(endpointId, info.endpointName)
        }
        deps.state.connectionStates.update { it + (endpointId to ConnectionState.DISCOVERED) }
        deps.refreshDiagnostics()

        val shouldAutoConnect = deps.autoConnectOnDiscovery || (info.endpointName in autoReconnectPeerNames)
        if (shouldAutoConnect) {
            val localName = deps.userProfileManager.getDisplayName()
            if (localName >= info.endpointName) {
                Timber.d("Initiating connection to ${info.endpointName} (tie-breaker)")
                requestConnection(endpointId)
            } else {
                Timber.d("Waiting for ${info.endpointName} to initiate connection (tie-breaker lost)")
            }
        }
    }

    fun onEndpointLost(endpointId: String) {
        deps.meshLogger.logEvent("ENDPOINT_LOST", "ep=$endpointId")
        deps.state.discoveredDevices.update { it.filter { d -> d.endpointId != endpointId } }
        deps.state.nameToEndpointId.entries.removeIf { it.value == endpointId }
        deps.state.requestingEndpoints.update { it - endpointId }
        deps.state.pendingConnections.update { list -> list.filterNot { it.endpointId == endpointId } }
        deps.state.connectionStates.update { states ->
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
        deps.refreshDiagnostics()
    }

    fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
        cancelTimeout(endpointId)
        deps.state.requestingEndpoints.update { it - endpointId }

        val existingEndpoint = deps.state.nameToEndpointId[info.endpointName]
        if (existingEndpoint != null && existingEndpoint != endpointId) {
            val state = deps.state.connectionStates.value[existingEndpoint]
            if (state == ConnectionState.CONNECTED || state == ConnectionState.AUTHENTICATED) {
                deps.meshLogger.logEvent("CONNECTION_REJECTED", "ep=$endpointId duplicate=${info.endpointName}")
                deps.nearbyClient.rejectConnection(endpointId, {}, {})
                return
            }
        }

        deps.state.nameToEndpointId[info.endpointName] = endpointId
        endpointIdToName[endpointId] = info.endpointName
        deps.state.endpointFailures.update { it - endpointId }
        deps.state.connectionStates.update { it + (endpointId to ConnectionState.CONNECTING) }
        deps.meshLogger.logEvent(
            "CONNECTION_INITIATED",
            "ep=$endpointId name=${info.endpointName} token=${info.authenticationDigits} incoming=${info.isIncomingConnection}"
        )

        val shouldAutoAccept = deps.autoAcceptConnections || (info.endpointName in autoReconnectPeerNames)
        if (shouldAutoAccept) {
            deps.nearbyClient.acceptConnection(
                endpointId = endpointId,
                payloadCallback = deps.payloadCallbackProvider(),
                onSuccess = { deps.meshLogger.logEvent("CONNECTION_ACCEPTED", "ep=$endpointId (auto)") },
                onFailure = { e ->
                    val (code, msg) = NearbyErrorMapper.mapException(e)
                    deps.recordError(code, msg, endpointId, "acceptConnection", e)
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
            deps.state.pendingConnections.update { list ->
                list.filterNot { it.endpointId == endpointId } + pending
            }
            deps.refreshDiagnostics()
        }
    }

    fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
        cancelTimeout(endpointId)
        deps.state.requestingEndpoints.update { it - endpointId }
        deps.state.pendingConnections.update { list -> list.filterNot { it.endpointId == endpointId } }

        if (result.status.isSuccess) {
            deps.meshLogger.logEvent("CONNECTION_ESTABLISHED", "ep=$endpointId")
            deps.state.lastSeenTimestamps[endpointId] = System.currentTimeMillis()
            deps.state.endpointFailures.update { it - endpointId }
            synchronized(deps.preSessionLock) {
                val current = deps.state.connectionStates.value[endpointId]
                if (current != ConnectionState.CONNECTED && current != ConnectionState.AUTHENTICATED) {
                    deps.state.connectionStates.update { it + (endpointId to ConnectionState.HANDSHAKING) }
                    startTimeout(
                        endpointId = endpointId,
                        timeoutMs = deps.handshakeTimeoutMs,
                        code = MeshErrorCode.HANDSHAKE_TIMEOUT,
                        message = "Secure ECDH handshake timed out. Please reconnect."
                    )
                }
            }
            deps.handshakeCoordinatorProvider().sendHandshakePacket(endpointId)
            deps.scope.launch {
                delay(500)
                if (desiredDiscovery && !isDiscovering) startDiscoveryInternal()
            }
        } else {
            val (code, userMsg) = NearbyErrorMapper.mapStatusCode(
                result.status.statusCode,
                result.status.statusMessage
            )
            deps.recordError(code, userMsg, endpointId, "status=${result.status.statusCode}", null)
            deps.state.lastSeenTimestamps.remove(endpointId)
            deps.state.disconnectedTimestamps[endpointId] = System.currentTimeMillis()
            deps.state.connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
            scheduleRestart()
        }
        deps.refreshDiagnostics()
    }

    fun onDisconnected(endpointId: String) {
        cancelTimeout(endpointId)
        val prevState = deps.state.connectionStates.value[endpointId]
        val wasManual = manualDisconnectEndpoints.remove(endpointId)
        val peerName = endpointIdToName.remove(endpointId)
            ?: deps.state.nameToEndpointId.entries.firstOrNull { it.value == endpointId }?.key
        if (shouldAutoReconnectOnDisconnect(wasManual, prevState, peerName) && peerName != null) {
            autoReconnectPeerNames.add(peerName)
        }
        deps.state.requestingEndpoints.update { it - endpointId }
        deps.state.pendingConnections.update { list -> list.filterNot { it.endpointId == endpointId } }
        deps.state.sasTokens.update { it - endpointId }
        deps.meshLogger.logEvent("DISCONNECTED", "ep=$endpointId")
        deps.handshakeManager.clearSession(endpointId)
        deps.clearEndpointHandshakeState(endpointId)
        val deviceId = deps.state.endpointIdToDeviceId.remove(endpointId)
        if (deviceId != null) {
            deps.routingTable.removeRoutesFor(deviceId)
        }
        deps.state.nameToEndpointId.entries.removeIf { it.value == endpointId }
        deps.state.lastSeenTimestamps.remove(endpointId)
        deps.state.disconnectedTimestamps[endpointId] = System.currentTimeMillis()
        deps.state.connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }

        deps.adaptiveScanController.onUserActive()
        if (!scanningPaused) {
            if (desiredAdvertising) startAdvertisingInternal()
            if (desiredDiscovery) startDiscoveryInternal()
        }
        deps.refreshDiagnostics()
    }

    private fun shouldAutoReconnectOnDisconnect(wasManual: Boolean, prevState: ConnectionState?, peerName: String?): Boolean {
        if (wasManual || peerName.isNullOrBlank()) return false
        return prevState == ConnectionState.CONNECTED || prevState == ConnectionState.AUTHENTICATED
    }

    fun startAdvertisingAndDiscovery() {
        desiredAdvertising = true
        desiredDiscovery = true
        startAdvertisingInternal()
        startDiscoveryInternal()
    }

    fun stopAdvertisingAndDiscovery() {
        desiredAdvertising = false
        desiredDiscovery = false
        deps.nearbyClient.stopAdvertising()
        deps.nearbyClient.stopDiscovery()
        clearTransportFlags()
        deps.state.discoveredDevices.value = emptyList()
        deps.meshtasticTransport.stop()
        deps.sosBeaconAdvertiser.stopScanning()
        deps.meshLogger.logEvent("ADVERTISING_STOPPED", "")
        deps.meshLogger.logEvent("DISCOVERY_STOPPED", "")
        deps.refreshDiagnostics()
    }

    fun startAdvertisingOnly() {
        desiredAdvertising = true
        scanningPaused = false
        startAdvertisingInternal()
    }

    fun stopAdvertisingOnly() {
        desiredAdvertising = false
        deps.nearbyClient.stopAdvertising()
        isAdvertising = false
        deps.state.isAdvertisingFlow.value = false
        deps.meshLogger.logEvent("ADVERTISING_STOPPED", "")
        deps.refreshDiagnostics()
    }

    fun startDiscoveryOnly() {
        desiredDiscovery = true
        scanningPaused = false
        startDiscoveryInternal()
    }

    fun stopDiscoveryOnly() {
        desiredDiscovery = false
        deps.nearbyClient.stopDiscovery()
        isDiscovering = false
        deps.state.isDiscoveringFlow.value = false
        deps.state.discoveredDevices.value = emptyList()
        deps.meshLogger.logEvent("DISCOVERY_STOPPED", "")
        deps.refreshDiagnostics()
    }

    fun disconnectAll() {
        timeoutJobs.values.forEach { it.cancel() }
        timeoutJobs.clear()
        deps.nearbyClient.stopAllEndpoints()
        deps.state.lastSeenTimestamps.clear()
        deps.state.disconnectedTimestamps.clear()
        deps.state.requestingEndpoints.value = emptySet()
        deps.state.pendingConnections.value = emptyList()
        deps.state.sasTokens.value = emptyMap()
        deps.state.connectionStates.value = emptyMap()
        deps.routingTable.clear()
        deps.meshtasticTransport.stop()
        deps.sosBeaconAdvertiser.cleanup()
        deps.refreshDiagnostics()
    }

    fun restartAdvertisingOnly() {
        deps.nearbyClient.stopAdvertising()
        isAdvertising = false
        deps.state.isAdvertisingFlow.value = false
        desiredAdvertising = true
        startAdvertisingInternal()
    }

    fun requestConnection(endpointId: String) {
        deps.state.endpointFailures.update { it - endpointId }
        deps.state.requestingEndpoints.update { it + endpointId }
        deps.state.connectionStates.update { it + (endpointId to ConnectionState.CONNECTING) }
        deps.meshLogger.logEvent("CONNECTION_REQUESTED", "ep=$endpointId")
        startTimeout(
            endpointId = endpointId,
            timeoutMs = deps.connectionTimeoutMs,
            code = MeshErrorCode.CONNECTION_TIMEOUT,
            message = "Connection request timed out. Ensure remote device is advertising."
        )
        deps.nearbyClient.requestConnection(
            name = deps.userProfileManager.getDisplayName(),
            endpointId = endpointId,
            lifecycleCallback = deps.lifecycleCallbackProvider(),
            onSuccess = { Timber.d("Connection requested to $endpointId") },
            onFailure = { e ->
                cancelTimeout(endpointId)
                deps.state.requestingEndpoints.update { it - endpointId }
                val (code, userMsg) = NearbyErrorMapper.mapException(e)
                deps.recordError(code, userMsg, endpointId, "requestConnection", e)
                deps.state.connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
            }
        )
        deps.refreshDiagnostics()
    }

    fun acceptConnection(endpointId: String) {
        deps.state.pendingConnections.update { list -> list.filterNot { it.endpointId == endpointId } }
        deps.meshLogger.logEvent("CONNECTION_ACCEPTED", "ep=$endpointId")
        startTimeout(
            endpointId = endpointId,
            timeoutMs = deps.connectionTimeoutMs,
            code = MeshErrorCode.CONNECTION_TIMEOUT,
            message = "Waiting for peer to accept timed out."
        )
        deps.nearbyClient.acceptConnection(
            endpointId = endpointId,
            payloadCallback = deps.payloadCallbackProvider(),
            onSuccess = { Timber.d("Accepted connection $endpointId") },
            onFailure = { e ->
                cancelTimeout(endpointId)
                val (code, userMsg) = NearbyErrorMapper.mapException(e)
                deps.recordError(code, userMsg, endpointId, "acceptConnection", e)
                deps.state.connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
            }
        )
        deps.refreshDiagnostics()
    }

    fun rejectConnection(endpointId: String) {
        cancelTimeout(endpointId)
        deps.state.pendingConnections.update { list -> list.filterNot { it.endpointId == endpointId } }
        deps.meshLogger.logEvent("CONNECTION_REJECTED", "ep=$endpointId (local)")
        deps.nearbyClient.rejectConnection(
            endpointId = endpointId,
            onSuccess = {
                deps.state.connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
                deps.refreshDiagnostics()
            },
            onFailure = { e ->
                val (code, userMsg) = NearbyErrorMapper.mapException(e)
                deps.recordError(code, userMsg, endpointId, "rejectConnection", e)
            }
        )
    }

    fun disconnect(endpointId: String) {
        manualDisconnectEndpoints.add(endpointId)
        val peerName = endpointIdToName.remove(endpointId)
            ?: deps.state.nameToEndpointId.entries.firstOrNull { it.value == endpointId }?.key
        if (!peerName.isNullOrBlank()) {
            autoReconnectPeerNames.remove(peerName)
        }
        cancelTimeout(endpointId)
        deps.state.requestingEndpoints.update { it - endpointId }
        deps.state.pendingConnections.update { list -> list.filterNot { it.endpointId == endpointId } }
        deps.state.sasTokens.update { it - endpointId }
        deps.nearbyClient.disconnectFromEndpoint(endpointId)
        deps.handshakeManager.clearSession(endpointId)
        deps.clearEndpointHandshakeState(endpointId)
        val deviceId = deps.state.endpointIdToDeviceId.remove(endpointId)
        if (deviceId != null) {
            deps.routingTable.removeRoutesFor(deviceId)
        }
        deps.state.nameToEndpointId.entries.removeIf { it.value == endpointId }
        deps.state.lastSeenTimestamps.remove(endpointId)
        deps.state.disconnectedTimestamps[endpointId] = System.currentTimeMillis()
        deps.state.connectionStates.update { it + (endpointId to ConnectionState.DISCONNECTED) }
        deps.meshLogger.logEvent("DISCONNECTED", "ep=$endpointId (local)")
        deps.refreshDiagnostics()
    }

    fun checkStalePeers(now: Long, timeoutMs: Long): List<String> {
        val currentStates = deps.state.connectionStates.value
        val stale = mutableListOf<String>()
        for ((ep, state) in currentStates) {
            if (state == ConnectionState.CONNECTED || state == ConnectionState.AUTHENTICATED) {
                val lastSeen = deps.state.lastSeenTimestamps[ep]
                if (lastSeen != null && (now - lastSeen) > timeoutMs) {
                    Timber.w("Peer $ep timed out (${now - lastSeen}ms since last activity) -> disconnecting")
                    stale.add(ep)
                    disconnect(ep)
                }
            }
        }
        return stale
    }

    fun pruneDisconnectedEntries(now: Long, maxAgeMs: Long) {
        val expired = deps.state.disconnectedTimestamps.entries
            .filter { (_, ts) -> (now - ts) > maxAgeMs }
            .map { it.key }
        if (expired.isEmpty()) return
        for (ep in expired) {
            deps.state.disconnectedTimestamps.remove(ep)
        }
        deps.state.connectionStates.update { states -> states.filterKeys { it !in expired } }
        deps.state.endpointFailures.update { fails -> fails.filterKeys { it !in expired } }
    }

    fun pauseScanning() {
        deps.adaptiveScanController.setManualPause(true)
        if (scanningPaused) return
        scanningPaused = true
        deps.nearbyClient.stopAdvertising()
        deps.nearbyClient.stopDiscovery()
        deps.meshtasticTransport.stopScanning()
        deps.sosBeaconAdvertiser.stopScanning()
        clearTransportFlags()
        deps.meshLogger.logEvent("ADVERTISING_STOPPED", "paused")
        deps.meshLogger.logEvent("DISCOVERY_STOPPED", "paused")
        deps.refreshDiagnostics()
    }

    fun resumeScanning() {
        deps.adaptiveScanController.setManualPause(false)
        if (!scanningPaused) return
        scanningPaused = false
        deps.adaptiveScanController.onUserActive()
        if (desiredAdvertising) startAdvertisingInternal()
        if (desiredDiscovery) {
            startDiscoveryInternal()
            deps.meshtasticTransport.startScanning()
            deps.sosBeaconAdvertiser.startScanning()
        }
    }

    fun onUserActive() {
        deps.adaptiveScanController.onUserActive()
        if (deps.adaptiveScanController.scanStrategy.value != ScanStrategy.PAUSED) {
            if (desiredAdvertising) startAdvertisingInternal()
            if (desiredDiscovery) startDiscoveryInternal()
        }
    }

    fun handleScanStrategy(strategy: ScanStrategy) {
        when (strategy) {
            ScanStrategy.PAUSED -> {
                Timber.w("Scan strategy PAUSED due to low battery.")
                if (isDiscovering) {
                    deps.nearbyClient.stopDiscovery()
                    deps.meshtasticTransport.stopScanning()
                    deps.sosBeaconAdvertiser.stopScanning()
                    isDiscovering = false
                    deps.state.isDiscoveringFlow.value = false
                    deps.refreshDiagnostics()
                }
            }
            ScanStrategy.INTERMITTENT,
            ScanStrategy.CONTINUOUS -> {
                if (desiredAdvertising && !isAdvertising) startAdvertisingInternal()
                if (desiredDiscovery && !isDiscovering) {
                    startDiscoveryInternal()
                    deps.meshtasticTransport.startScanning()
                    deps.sosBeaconAdvertiser.startScanning()
                }
            }
        }
    }

    fun scheduleRestart() {
        deps.scope.launch {
            deps.adaptiveScanController.onRestartComplete()
            val delayMs = deps.adaptiveScanController.nextRestartDelayMs
            Timber.d("scheduleRestart: waiting ${delayMs}ms before next scan cycle")

            deps.nearbyClient.stopAdvertising()
            deps.nearbyClient.stopDiscovery()
            clearTransportFlags()

            delay(delayMs)
            if (!scanningPaused) {
                if (desiredAdvertising) startAdvertisingInternal()
                if (desiredDiscovery) startDiscoveryInternal()
            }
        }
    }

    fun startAdvertisingInternal() {
        if (isAdvertising) return
        deps.nearbyClient.stopAdvertising()
        val currentName = deps.userProfileManager.getDisplayName()
        deps.nearbyClient.startAdvertising(
            name = currentName,
            serviceId = deps.serviceId,
            lifecycleCallback = deps.lifecycleCallbackProvider(),
            options = AdvertisingOptions.Builder().setStrategy(deps.strategy).build(),
            onSuccess = {
                isAdvertising = true
                deps.state.isAdvertisingFlow.value = true
                deps.meshLogger.logEvent("ADVERTISING_STARTED", "name=$currentName strategy=${deps.strategy}")
                deps.refreshDiagnostics()
            },
            onFailure = { e ->
                if ((e as? ApiException)?.statusCode == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING) {
                    isAdvertising = true
                    deps.state.isAdvertisingFlow.value = true
                    deps.meshLogger.logEvent("ADVERTISING_STARTED", "already_active")
                    deps.refreshDiagnostics()
                    return@startAdvertising
                }
                isAdvertising = false
                deps.state.isAdvertisingFlow.value = false
                val (code, userMsg) = NearbyErrorMapper.mapException(e)
                deps.recordError(
                    if (code == MeshErrorCode.UNKNOWN) MeshErrorCode.ADVERTISING_FAILED else code,
                    userMsg,
                    null,
                    "startAdvertising",
                    e
                )
            }
        )
    }

    fun startDiscoveryInternal() {
        if (isDiscovering) return
        deps.nearbyClient.stopDiscovery()
        deps.nearbyClient.startDiscovery(
            serviceId = deps.serviceId,
            discoveryCallback = deps.discoveryCallbackProvider(),
            options = DiscoveryOptions.Builder().setStrategy(deps.strategy).build(),
            onSuccess = {
                isDiscovering = true
                deps.state.isDiscoveringFlow.value = true
                deps.meshLogger.logEvent("DISCOVERY_STARTED", "strategy=${deps.strategy}")
                deps.refreshDiagnostics()
            },
            onFailure = { e ->
                if ((e as? ApiException)?.statusCode == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING) {
                    isDiscovering = true
                    deps.state.isDiscoveringFlow.value = true
                    deps.meshLogger.logEvent("DISCOVERY_STARTED", "already_active")
                    deps.refreshDiagnostics()
                    return@startDiscovery
                }
                isDiscovering = false
                deps.state.isDiscoveringFlow.value = false
                val (code, userMsg) = NearbyErrorMapper.mapException(e)
                deps.recordError(
                    if (code == MeshErrorCode.UNKNOWN) MeshErrorCode.DISCOVERY_FAILED else code,
                    userMsg,
                    null,
                    "startDiscovery",
                    e
                )
            }
        )
    }
}
