package com.meshlink.app.ui.diagnostics

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.DiscoveredDevice
import com.meshlink.app.domain.model.MeshErrorEvent
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.PendingMessageRepository
import com.meshlink.app.util.MeshEnvironmentChecker
import com.meshlink.app.util.MeshEnvironmentStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

data class DiagnosticsUiState(
    val activeConnections: Int = 0,
    val knownNodesCount: Int = 0,
    val totalLinks: Int = 0,
    val pendingMessagesCount: Int = 0,
    val scanStrategyName: String = "UNKNOWN",
    val localDeviceId: String = "",
    val localDisplayName: String = "",
    val isAdvertising: Boolean = false,
    val isDiscovering: Boolean = false,
    val discoveredEndpoints: List<DiscoveredDevice> = emptyList(),
    val endpointStates: Map<String, ConnectionState> = emptyMap(),
    val sasTokens: Map<String, String> = emptyMap(),
    val messagesSentCount: Int = 0,
    val messagesReceivedCount: Int = 0,
    val lastReceivedSosSummary: String? = null,
    val recentErrors: List<MeshErrorEvent> = emptyList(),
    val recentLogs: List<String> = emptyList(),
    val environmentStatus: MeshEnvironmentStatus = MeshEnvironmentStatus()
)

@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    private val nearbyRepository: NearbyRepository,
    private val pendingMessageRepository: PendingMessageRepository,
    @ApplicationContext private val context: Context? = null
) : ViewModel() {

    private val environmentRefreshTick = MutableStateFlow(0)

    fun refreshEnvironment() {
        environmentRefreshTick.value += 1
    }

    val uiState: StateFlow<DiagnosticsUiState> = combine(
        nearbyRepository.connectionStates,
        nearbyRepository.graphFlow,
        nearbyRepository.scanStrategy,
        pendingMessageRepository.getPendingCountFlow(),
        nearbyRepository.discoveredDevices.onStart { emit(emptyList()) },
        nearbyRepository.diagnosticsSnapshot.onStart { emit(com.meshlink.app.domain.model.MeshDiagnosticsSnapshot()) },
        nearbyRepository.sasTokens.onStart { emit(emptyMap()) },
        environmentRefreshTick
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val connStates = values[0] as Map<String, ConnectionState>

        @Suppress("UNCHECKED_CAST")
        val graph = values[1] as Map<String, Map<String, com.meshlink.app.domain.model.DomainLink>>
        val scanStrategy = values[2] as com.meshlink.app.domain.model.ScanStrategy
        val pendingCount = values[3] as Int

        @Suppress("UNCHECKED_CAST")
        val discovered = values[4] as List<DiscoveredDevice>
        val snapshot = values[5] as com.meshlink.app.domain.model.MeshDiagnosticsSnapshot

        @Suppress("UNCHECKED_CAST")
        val sasMap = values[6] as Map<String, String>

        val activeConns = connStates.count {
            it.value == ConnectionState.CONNECTED || it.value == ConnectionState.AUTHENTICATED
        }
        val nodes = (graph.keys + graph.values.flatMap { it.keys }).distinct().size
        val links = graph.values.sumOf { it.size }
        val env = context?.let { MeshEnvironmentChecker.inspect(it) } ?: MeshEnvironmentStatus()

        DiagnosticsUiState(
            activeConnections = activeConns,
            knownNodesCount = nodes,
            totalLinks = links,
            pendingMessagesCount = pendingCount,
            scanStrategyName = scanStrategy.name,
            localDeviceId = snapshot.localDeviceId,
            localDisplayName = snapshot.localDisplayName,
            isAdvertising = snapshot.isAdvertising,
            isDiscovering = snapshot.isDiscovering,
            discoveredEndpoints = discovered,
            endpointStates = connStates,
            sasTokens = sasMap,
            messagesSentCount = snapshot.messagesSentCount,
            messagesReceivedCount = snapshot.messagesReceivedCount,
            lastReceivedSosSummary = snapshot.lastReceivedSosSummary,
            recentErrors = snapshot.recentErrors,
            recentLogs = snapshot.recentLogs,
            environmentStatus = env
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DiagnosticsUiState()
    )
}
