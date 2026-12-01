package com.meshlink.app.domain.repository

import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.DiscoveredDevice
import com.meshlink.app.domain.model.MeshDiagnosticsSnapshot
import com.meshlink.app.domain.model.MeshErrorEvent
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.PendingConnectionRequest
import com.meshlink.app.domain.model.QuarantinedSosBeacon
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

interface NearbyRepository {

    /** Live list of endpoints discovered via Nearby advertising/discovery. */
    val discoveredDevices: StateFlow<List<DiscoveredDevice>>

    /** Per-endpoint connection state keyed by endpointId. */
    val connectionStates: StateFlow<Map<String, ConnectionState>>

    /** Emits every packet received from any connected endpoint. */
    val incomingPackets: SharedFlow<MeshPacket>

    /** Current routing table state for visualization (sourceDeviceId -> (targetDeviceId -> DomainLink)). */
    val graphFlow: StateFlow<Map<String, Map<String, com.meshlink.app.domain.model.DomainLink>>>

    /** Current battery optimization scan strategy (e.g. PAUSED). */
    val scanStrategy: StateFlow<com.meshlink.app.domain.model.ScanStrategy>

    val isAdvertisingFlow: StateFlow<Boolean> get() = MutableStateFlow(false)
    val isDiscoveringFlow: StateFlow<Boolean> get() = MutableStateFlow(false)
    val requestingEndpoints: StateFlow<Set<String>> get() = MutableStateFlow(emptySet())
    val pendingConnections: StateFlow<List<PendingConnectionRequest>> get() = MutableStateFlow(emptyList())
    val endpointFailures: StateFlow<Map<String, MeshErrorEvent>> get() = MutableStateFlow(emptyMap())
    val lastError: StateFlow<MeshErrorEvent?> get() = MutableStateFlow(null)
    val sasTokens: StateFlow<Map<String, String>> get() = MutableStateFlow(emptyMap())
    val diagnosticsSnapshot: StateFlow<MeshDiagnosticsSnapshot> get() = MutableStateFlow(MeshDiagnosticsSnapshot())
    val quarantinedBeacons: StateFlow<List<QuarantinedSosBeacon>> get() = MutableStateFlow(emptyList())

    fun startAdvertisingAndDiscovery()

    fun stopAdvertisingAndDiscovery()

    fun startAdvertisingOnly() {}

    fun stopAdvertisingOnly() {}

    fun startDiscoveryOnly() {}

    fun stopDiscoveryOnly() {}

    /**
     * Restart only advertising (not discovery) so updated display name takes effect
     * without disconnecting existing peers.
     */
    fun restartAdvertisingOnly()

    /** Initiate an outbound connection to [endpointId]. */
    fun requestConnection(endpointId: String)

    /** Manually accept a pending Nearby connection initiated for [endpointId]. */
    fun acceptConnection(endpointId: String) {}

    /** Manually reject a pending Nearby connection initiated for [endpointId]. */
    fun rejectConnection(endpointId: String) {}

    fun clearError() {}

    fun sendPacket(endpointId: String, packet: MeshPacket)

    /** Dispatches a pre-encrypted/routed packet directly to Nearby Connections. */
    fun dispatchRawPacket(endpointId: String, packet: MeshPacket)

    fun disconnect(endpointId: String)

    /**
     * Returns the current live endpointId for a known device name, or null.
     * Endpoint IDs change on every reconnect; device names stay constant.
     */
    fun currentEndpointForName(deviceName: String): String?

    /**
     * Returns the stable crypto deviceId (SHA-256 of peer's public key) for a given
     * endpointId, or null if the ECDH handshake has not yet completed.
     *
     * This is the ONLY identifier that must be used as senderId/receiverId in Room.
     * Nearby's endpointId is volatile — it changes on every reconnect.
     */
    fun peerDeviceIdForEndpoint(endpointId: String): String?

    /**
     * Returns all currently CONNECTED endpoints as a map of endpointId → stable peerDeviceId.
     * Only entries whose connection state is CONNECTED (post-handshake) are included.
     * Used by [MeshRouter] to decide forwarding targets.
     */
    fun getConnectedPeers(): Map<String, String>

    /**
     * Phase 4 entry point for sending a message.
     *
     * Handles both direct and multi-hop cases:
     *  • If [finalDestDeviceId] is directly connected (session key exists) → CHAT (AES-256-GCM)
     *  • If [finalDestDeviceId] is reachable via a relay (public key known) → ROUTED_CHAT (ECIES)
     *  • If no route available → enqueue in PendingMessageRepository for later delivery
     *
     * Unlike [sendPacket] (which is a direct Nearby send), this method contains routing logic.
     *
     * @param finalDestDeviceId Stable SHA-256 deviceId of the intended recipient.
     * @param packet MeshPacket with content = plaintext. Encryption is applied internally.
     */
    fun routeToDevice(finalDestDeviceId: String, packet: MeshPacket)

    /**
     * Pause Nearby advertising + discovery (e.g. battery low, screen off in idle mode).
     * Does NOT stop the foreground service — the service stays alive so it can resume quickly.
     */
    fun pauseScanning()

    /**
     * Resume advertising + discovery after a [pauseScanning] call.
     * Always resets to fast-scan mode (adaptive backoff reset).
     */
    fun resumeScanning()
    fun onUserActive()

    /**
     * Updates whether battery optimization (e.g. pausing scan when battery is critically low) is enabled.
     */
    fun setBatteryOptimizationEnabled(enabled: Boolean) {}

    /**
     * Send an emergency broadcast to ALL currently connected peers and their reachable neighbors.
     * The message is delivered locally and flooded with [MeshPacket.PacketType.BROADCAST].
     *
     * @param content Plaintext broadcast message content.
     */
    fun sendBroadcast(content: String)

    /**
     * Send an emergency SOS packet to ALL currently connected peers and their reachable neighbors.
     * High priority.
     */
    fun sendSos(content: String)

    /**
     * Prioritize Meshtastic LoRa RF transport for SOS transmission with Nearby/BLE redundancy.
     */
    fun sendSosViaLoRa(content: String) {
        sendSos(content)
    }

    /**
     * Stop broadcasting SOS emergency beacons and send an emergency cancellation packet if needed.
     */
    fun cancelSos()

    /**
     * Checks all currently connected or authenticated peers for activity.
     * Peers inactive for longer than [timeoutMs] are disconnected and their routes invalidated.
     * Returns list of stale endpointIds that were disconnected.
     */
    fun checkStalePeers(now: Long = System.currentTimeMillis(), timeoutMs: Long = 90_000L): List<String> = emptyList()

    /**
     * Prunes old DISCONNECTED entries from [connectionStates] to prevent memory growth.
     */
    fun pruneDisconnectedEntries(now: Long = System.currentTimeMillis(), maxAgeMs: Long = 300_000L) {}

    /** Clears the quarantined unauthenticated BLE beacon display list. */
    fun clearQuarantinedBeacons() {}

    /** Clean up resources and coroutines */
    fun cleanup()
}
