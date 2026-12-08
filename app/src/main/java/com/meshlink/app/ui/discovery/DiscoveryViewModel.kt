package com.meshlink.app.ui.discovery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.meshlink.app.crypto.session.HandshakeManager
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.DiscoveredDevice
import com.meshlink.app.domain.model.MeshErrorEvent
import com.meshlink.app.domain.model.PendingConnectionRequest
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.NearbyRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DiscoveryViewModel @Inject constructor(
    private val nearbyRepository: NearbyRepository,
    private val deviceRepository: DeviceRepository
) : ViewModel() {

    data class EndpointVerificationInfo(
        val peerId: String,
        val isVerified: Boolean,
        val keyFingerprint: String
    )

    val devices: StateFlow<List<DiscoveredDevice>> = nearbyRepository.discoveredDevices
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val connectionStates: StateFlow<Map<String, ConnectionState>> = nearbyRepository.connectionStates
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val isAdvertising: StateFlow<Boolean> = nearbyRepository.isAdvertisingFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val isDiscovering: StateFlow<Boolean> = nearbyRepository.isDiscoveringFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val requestingEndpoints: StateFlow<Set<String>> = nearbyRepository.requestingEndpoints
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val pendingConnections: StateFlow<List<PendingConnectionRequest>> = nearbyRepository.pendingConnections
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val endpointFailures: StateFlow<Map<String, MeshErrorEvent>> = nearbyRepository.endpointFailures
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val lastError: StateFlow<MeshErrorEvent?> = nearbyRepository.lastError
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val sasTokens: StateFlow<Map<String, String>> = nearbyRepository.sasTokens
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val endpointVerifications: StateFlow<Map<String, EndpointVerificationInfo>> = combine(
        nearbyRepository.connectionStates,
        deviceRepository.getAllDevices()
    ) { states, knownDevices ->
        val deviceById = knownDevices.associateBy { it.deviceId }
        states.keys.mapNotNull { endpointId ->
            val peerId = nearbyRepository.peerDeviceIdForEndpoint(endpointId) ?: return@mapNotNull null
            val known = deviceById[peerId] ?: return@mapNotNull null
            endpointId to EndpointVerificationInfo(
                peerId = peerId,
                isVerified = known.isVerified,
                keyFingerprint = HandshakeManager.computeKeyFingerprint(known.publicKey)
            )
        }.toMap()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun verifyPeer(peerDeviceId: String) {
        viewModelScope.launch {
            deviceRepository.markDeviceAsVerified(peerDeviceId)
        }
    }

    /** Emits Pair(endpointId, deviceName) when the UI should navigate to the Chat screen. */
    private val _navigateToChat = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 1)
    val navigateToChat: SharedFlow<Pair<String, String>> = _navigateToChat.asSharedFlow()

    private var pendingNavigationJob: Job? = null

    fun startAdvertisingOnly() = nearbyRepository.startAdvertisingOnly()
    fun stopAdvertisingOnly() = nearbyRepository.stopAdvertisingOnly()
    fun startDiscoveryOnly() = nearbyRepository.startDiscoveryOnly()
    fun stopDiscoveryOnly() = nearbyRepository.stopDiscoveryOnly()
    fun startBoth() = nearbyRepository.startAdvertisingAndDiscovery()
    fun stopBoth() = nearbyRepository.stopAdvertisingAndDiscovery()

    fun acceptConnection(endpointId: String) = nearbyRepository.acceptConnection(endpointId)
    fun rejectConnection(endpointId: String) = nearbyRepository.rejectConnection(endpointId)
    fun clearError() = nearbyRepository.clearError()

    /**
     * Tap on device row -> open chat if already connected, otherwise request connection first.
     */
    fun onDeviceClick(device: DiscoveredDevice) {
        val state = connectionStates.value[device.endpointId]
        when (state) {
            ConnectionState.CONNECTED, ConnectionState.AUTHENTICATED -> {
                viewModelScope.launch {
                    _navigateToChat.emit(device.endpointId to device.name)
                }
            }
            ConnectionState.CONNECTING, ConnectionState.HANDSHAKING -> {
                // Connection in progress — wait for user approval or handshake
            }
            else -> {
                nearbyRepository.requestConnection(device.endpointId)
                pendingNavigationJob?.cancel()
                pendingNavigationJob = viewModelScope.launch {
                    var seenActiveAttempt = false
                    val terminal = connectionStates
                        .map { it[device.endpointId] }
                        .filter { current ->
                            if (current == ConnectionState.CONNECTING || current == ConnectionState.HANDSHAKING) {
                                seenActiveAttempt = true
                                false
                            } else {
                                current == ConnectionState.CONNECTED ||
                                    current == ConnectionState.AUTHENTICATED ||
                                    (seenActiveAttempt && current == ConnectionState.DISCONNECTED)
                            }
                        }
                        .firstOrNull()
                    if (terminal == ConnectionState.CONNECTED || terminal == ConnectionState.AUTHENTICATED) {
                        _navigateToChat.emit(device.endpointId to device.name)
                    }
                }
            }
        }
    }

    /**
     * Explicit disconnect button pressed.
     */
    fun onDisconnectClick(endpointId: String) {
        nearbyRepository.disconnect(endpointId)
    }
}
