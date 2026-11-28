package com.meshlink.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.MessageRepository
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.PendingMessageRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Named

data class Conversation(
    val deviceId:      String,
    val deviceName:    String,
    val lastMessage:   String,
    val timestamp:     Long,
    val formattedTime: String,
    val isSos:         Boolean,
    val isOnline:      Boolean = false
)

enum class MeshNetworkState {
    SECURE_ACTIVE,
    CONNECTED,
    CONNECTING,
    SCANNING,
    PAUSED
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val messageRepository: MessageRepository,
    private val deviceRepository:  DeviceRepository,
    private val nearbyRepository:  NearbyRepository,
    private val pendingMessageRepository: PendingMessageRepository,
    @Named("localDeviceId") private val localDeviceId: String
) : ViewModel() {

    val conversations: StateFlow<List<Conversation>> = combine(
        messageRepository.getLatestMessagePerConversation(),
        deviceRepository.getAllDevices(),
        nearbyRepository.connectionStates
    ) { messages, devices, connectionStates ->
            val deviceNameMap = devices.associate { it.deviceId to it.displayName }
            messages.map { msg ->
                val peerId   = if (msg.senderId == localDeviceId) msg.receiverId else msg.senderId
                // Prefer senderName from the message (set by the remote peer),
                // then fall back to KnownDevice displayName, then truncated deviceId
                val peerName = msg.senderName.takeIf { it.isNotEmpty() && msg.senderId != localDeviceId }
                    ?: deviceNameMap[peerId]
                    ?: peerId.take(8)
                val isOnline = connectionStates[peerId] == ConnectionState.CONNECTED || connectionStates[peerId] == ConnectionState.AUTHENTICATED
                val displayContent = com.meshlink.app.domain.message.MessageContentMapper
                    .map(msg, localDeviceId)
                    .previewText()
                Conversation(
                    deviceId      = peerId,
                    deviceName    = peerName,
                    lastMessage   = displayContent,
                    timestamp     = msg.timestamp,
                    formattedTime = formatConversationTime(msg.timestamp),
                    isSos         = msg.isSos,
                    isOnline      = isOnline
                )
            }.sortedByDescending { it.timestamp }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private fun calculatePeerCount(states: Map<String, ConnectionState>): Int {
        return states.count { it.value == ConnectionState.CONNECTED || it.value == ConnectionState.AUTHENTICATED }
    }

    /** Number of currently CONNECTED (post-handshake) peers. */
    val peerCount: StateFlow<Int> = nearbyRepository.connectionStates
        .map { calculatePeerCount(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), calculatePeerCount(nearbyRepository.connectionStates.value))

    private fun calculateNetworkState(
        states: Map<String, ConnectionState>,
        strategy: com.meshlink.app.domain.model.ScanStrategy
    ): MeshNetworkState {
        return when {
            states.values.any { it == ConnectionState.AUTHENTICATED } -> MeshNetworkState.SECURE_ACTIVE
            states.values.any { it == ConnectionState.CONNECTED } -> MeshNetworkState.CONNECTED
            states.values.any { it == ConnectionState.CONNECTING || it == ConnectionState.HANDSHAKING } -> MeshNetworkState.CONNECTING
            strategy != com.meshlink.app.domain.model.ScanStrategy.PAUSED -> MeshNetworkState.SCANNING
            else -> MeshNetworkState.PAUSED
        }
    }

    val networkState: StateFlow<MeshNetworkState> = combine(
        nearbyRepository.connectionStates,
        nearbyRepository.scanStrategy
    ) { states, strategy ->
        calculateNetworkState(states, strategy)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 
        calculateNetworkState(nearbyRepository.connectionStates.value, nearbyRepository.scanStrategy.value)
    )

    val pendingMessageCount: StateFlow<Int> = pendingMessageRepository.getPendingCountFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val scanStrategy: StateFlow<com.meshlink.app.domain.model.ScanStrategy> = nearbyRepository.scanStrategy
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), com.meshlink.app.domain.model.ScanStrategy.CONTINUOUS)

    fun forceResumeScanning() {
        nearbyRepository.resumeScanning()
    }

    fun toggleScanning() {
        if (scanStrategy.value == com.meshlink.app.domain.model.ScanStrategy.PAUSED) {
            nearbyRepository.resumeScanning()
        } else {
            nearbyRepository.pauseScanning()
        }
    }

    fun renameDevice(deviceId: String, newName: String) {
        viewModelScope.launch {
            deviceRepository.updateDisplayName(deviceId, newName.trim())
        }
    }

    private fun formatSosPreview(rawContent: String): String {
        val parsed = SosPacketData.fromJson(rawContent) ?: return rawContent
        val locLabel = if (parsed.hasValidLocation) {
            String.format(Locale.US, "%.4f, %.4f", parsed.latitude, parsed.longitude)
        } else {
            "No location"
        }
        val msgBody = parsed.message.ifBlank { "Emergency SOS" }
        return "[${parsed.emergencyType.name} • Sev ${parsed.severity}/5 • $locLabel] $msgBody"
    }

    private fun formatConversationTime(epochMillis: Long): String {
        val msgCal = Calendar.getInstance().also { it.timeInMillis = epochMillis }
        val now    = Calendar.getInstance()
        return when {
            isSameDay(msgCal, now)    ->
                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMillis))
            isYesterday(msgCal, now)  -> "Yesterday"
            else                      ->
                SimpleDateFormat("dd/MM/yy", Locale.getDefault()).format(Date(epochMillis))
        }
    }

    private fun isSameDay(a: Calendar, b: Calendar) =
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
        a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)

    private fun isYesterday(a: Calendar, b: Calendar): Boolean {
        val yesterday = Calendar.getInstance().also {
            it.timeInMillis = b.timeInMillis
            it.add(Calendar.DAY_OF_YEAR, -1)
        }
        return isSameDay(a, yesterday)
    }
}
