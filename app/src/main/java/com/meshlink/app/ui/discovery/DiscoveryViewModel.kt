package com.meshlink.app.ui.discovery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.DiscoveredDevice
import com.meshlink.app.domain.model.MeshErrorEvent
import com.meshlink.app.domain.model.PendingConnectionRequest
import com.meshlink.app.domain.repository.NearbyRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DiscoveryViewModel @Inject constructor(
    private val nearbyRepository: NearbyRepository
) : ViewModel() {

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

    /** Emits Pair(endpointId, deviceName) when the UI should navigate to the Chat screen. */
    private val _navigateToChat = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 1)
    val navigateToChat: SharedFlow<Pair<String, String>> = _navigateToChat.asSharedFlow()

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
                viewModelScope.launch {
                    connectionStates.collect { states ->
                        val current = states[device.endpointId]
                        if (current == ConnectionState.CONNECTED || current == ConnectionState.AUTHENTICATED) {
                            _navigateToChat.emit(device.endpointId to device.name)
                            return@collect
                        }
                        if (current == ConnectionState.DISCONNECTED) {
                            return@collect
                        }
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
