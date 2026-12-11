package com.meshlink.app.ui.chat

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.meshlink.app.crypto.session.HandshakeManager
import com.meshlink.app.domain.message.ChatListItem
import com.meshlink.app.domain.message.ChatTimelineBuilder
import com.meshlink.app.domain.message.MessageContentMapper
import com.meshlink.app.domain.message.MessageUiModel
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.Message
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.MessageRepository
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.mesh.battery.BatteryMonitor
import com.meshlink.app.ui.navigation.Screen
import dagger.hilt.android.lifecycle.HiltViewModel
import java.net.URLDecoder
import javax.inject.Inject
import javax.inject.Named
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import timber.log.Timber

// Safe-signal text constant — must match what ChatScreen renders
private const val SAFE_SIGNAL_TEXT = "\uD83D\uDFE2 I AM SAFE"

@HiltViewModel
class ChatViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val messageRepository: MessageRepository,
    private val nearbyRepository: NearbyRepository,
    private val deviceRepository: DeviceRepository,
    private val handshakeManager: HandshakeManager,
    private val batteryMonitor: BatteryMonitor,
    @Named("localDeviceId") val localDeviceId: String
) : ViewModel() {

    companion object {
        private val CONTROL_CHARS = Regex("[\\p{Cntrl}\\u200E\\u200F\\u202A-\\u202E]")

        internal fun sanitizeDeepLinkArg(raw: String?, fallback: String = "", maxLen: Int = 128): String {
            if (raw.isNullOrBlank()) return fallback
            val cleaned = CONTROL_CHARS.replace(raw, "").trim()
            return if (cleaned.isEmpty()) fallback else cleaned.take(maxLen)
        }
    }

    private val chatRoute: Screen.Chat? = runCatching {
        savedStateHandle.toRoute<Screen.Chat>()
    }.getOrNull()

    /**
     * Volatile Nearby endpointId from nav args / sanitized external deep links.
     * Only used for Nearby API calls (requestConnection etc.).
     * Never used as a Room key — use [peerDeviceId] for that.
     */
    val deviceId: String = sanitizeDeepLinkArg(
        chatRoute?.deviceId ?: savedStateHandle.get<String>("deviceId"),
        fallback = "unknown-peer",
        maxLen = 128
    )

    val deviceName: String = sanitizeDeepLinkArg(
        chatRoute?.deviceName ?: savedStateHandle.get<String>("deviceName")?.let {
            try {
                URLDecoder.decode(it, "UTF-8")
            } catch (_: Exception) {
                it
            }
        },
        fallback = deviceId,
        maxLen = 128
    )

    /**
     * Always returns the freshest Nearby endpointId for this peer.
     * Falls back to the original nav-arg endpointId if not yet re-discovered.
     */
    private val liveEndpointId: String
        get() = nearbyRepository.currentEndpointForName(deviceName) ?: deviceId

    /**
     * Stable SHA-256 peer deviceId — the Room conversation key.
     * Null until ECDH handshake completes; then updated reactively by watching [connectionStates].
     * [messages] is keyed off this via flatMapLatest so the Room query is always correct.
     */
    private val peerDeviceId: StateFlow<String> = nearbyRepository.connectionStates
        .map { _ ->
            nearbyRepository.peerDeviceIdForEndpoint(liveEndpointId) ?: deviceId
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), deviceId)

    /**
     * All messages for this conversation, always keyed by the STABLE peerDeviceId.
     * Automatically switches Room query key when the handshake completes and peerDeviceId
     * changes from the initial endpointId fallback to the real SHA-256 deviceId.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val messages: StateFlow<List<Message>> = peerDeviceId
        .flatMapLatest { peerId ->
            Timber.d("ChatViewModel: querying messages for peerId=$peerId")
            messageRepository.getMessagesByConversation(peerId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val lastReadTimestampMs = MutableStateFlow<Long?>(null)

    /**
     * Typed, deduplicated, deterministically ordered chat timeline with Date headers and Unread divider.
     * Mapping runs off the main thread on [Dispatchers.Default].
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val timelineItems: StateFlow<List<ChatListItem>> = combine(messages, lastReadTimestampMs) { raw, lastRead ->
        ChatTimelineBuilder.build(
            messages = raw,
            localDeviceId = localDeviceId,
            lastReadTimestampMs = lastRead
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun markConversationRead() {
        val newest = messages.value.maxOfOrNull { it.timestamp } ?: System.currentTimeMillis()
        lastReadTimestampMs.value = newest
    }

    fun retryMessage(messageId: String) {
        val original = messages.value.firstOrNull { it.id == messageId } ?: return
        val uiModel = MessageContentMapper.map(original, localDeviceId)
        val contentToSend = when (uiModel) {
            is MessageUiModel.Chat -> uiModel.text
            else -> runCatching { String(original.ciphertext, Charsets.UTF_8) }.getOrDefault("")
        }.trim()
        if (contentToSend.isBlank()) return

        val finalDestDeviceId = peerDeviceId.value
        val now = System.currentTimeMillis()
        val packet = MeshPacket(
            senderId = localDeviceId,
            receiverId = finalDestDeviceId,
            content = contentToSend,
            timestamp = now,
            originId = localDeviceId,
            finalDestId = finalDestDeviceId
        )
        viewModelScope.launch {
            nearbyRepository.routeToDevice(finalDestDeviceId, packet)
        }
    }

    /**
     * Short Authentication String (SAS) for the pairing ceremony.
     * Computed from the peer's stored public key.
     */
    val sasCode: StateFlow<String?> = peerDeviceId
        .flatMapLatest { peerId ->
            deviceRepository.getAllDevices().map { devices ->
                devices.find { it.deviceId == peerId }?.let { handshakeManager.computeSAS(it.publicKey) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val peerKeyFingerprint: StateFlow<String?> = peerDeviceId
        .flatMapLatest { peerId ->
            deviceRepository.getAllDevices().map { devices ->
                devices.find { it.deviceId == peerId }?.let { HandshakeManager.computeKeyFingerprint(it.publicKey) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val activePeerId: StateFlow<String> = peerDeviceId

    val isPeerVerified: StateFlow<Boolean> = peerDeviceId
        .flatMapLatest { peerId ->
            // Use distinctUntilChanged inside flatMapLatest for reactivity if device updates
            // Wait, DeviceRepository doesn't expose a flow of single device, we have to map from getAllDevices()
            // or just fetch once and rely on UI refresh. A better way:
            deviceRepository.getAllDevices().map { devices ->
                devices.find { it.deviceId == peerId }?.isVerified ?: false
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun onVerifyContactConfirmed() {
        val peerId = peerDeviceId.value
        viewModelScope.launch {
            deviceRepository.markDeviceAsVerified(peerId)
        }
    }

    val connectionState: StateFlow<ConnectionState> = nearbyRepository.connectionStates
        .map { states ->
            states[liveEndpointId]
                ?: states[deviceId]
                ?: ConnectionState.IDLE
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ConnectionState.IDLE)

    /** Number of currently CONNECTED peers across the whole mesh (for top bar chip). */
    val peerCount: StateFlow<Int> = nearbyRepository.connectionStates
        .map { states -> states.count { it.value == ConnectionState.CONNECTED || it.value == ConnectionState.AUTHENTICATED } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val _inputText = MutableStateFlow("")
    val inputText: StateFlow<String> = _inputText

    fun onInputChanged(text: String) {
        _inputText.value = text
    }

    fun onSendClick() {
        val text = _inputText.value.trim()
        if (text.isBlank()) return
        _inputText.value = ""

        val finalDestDeviceId = peerDeviceId.value
        val now = System.currentTimeMillis()

        Timber.d("Sending to peerDeviceId=$finalDestDeviceId (liveEndpoint=$liveEndpointId)")

        // Build the plaintext packet — routeToDevice handles encryption and routing internally:
        //   • Direct connection   → CHAT (AES-256-GCM, Phase 3)
        //   • Known but offline   → ROUTED_CHAT (ECIES, Phase 4) — queued for auto-delivery
        //   • Unknown             → store in PendingMessageRepository (Phase 4)
        val packet = MeshPacket(
            senderId = localDeviceId,
            receiverId = finalDestDeviceId,
            // plaintext; routeToDevice encrypts
            content = text,
            timestamp = now,
            originId = localDeviceId,
            finalDestId = finalDestDeviceId
        )

        viewModelScope.launch {
            nearbyRepository.routeToDevice(finalDestDeviceId, packet)
        }
    }

    /** Send "🟢 I AM SAFE" as a direct message to this peer. */
    fun onSendSafeSignal() {
        val finalDestDeviceId = peerDeviceId.value
        val now = System.currentTimeMillis()
        val packet = MeshPacket(
            senderId = localDeviceId,
            receiverId = finalDestDeviceId,
            content = SAFE_SIGNAL_TEXT,
            timestamp = now,
            originId = localDeviceId,
            finalDestId = finalDestDeviceId
        )
        viewModelScope.launch {
            nearbyRepository.routeToDevice(finalDestDeviceId, packet)
        }
    }

    /** Send an emergency broadcast to all reachable nodes. */
    fun onSendBroadcast(content: String) {
        nearbyRepository.sendBroadcast(content)
    }

    val battery = MutableStateFlow(batteryMonitor.getBatteryLevel().toString())
}
