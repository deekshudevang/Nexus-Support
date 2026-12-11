package com.meshlink.app.ui.sos

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import com.meshlink.app.crypto.session.HandshakeManager
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.MeshErrorEvent
import com.meshlink.app.domain.model.MeshPacket
import com.meshlink.app.domain.model.PowerOperationMode
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.domain.repository.SosRepository
import com.meshlink.app.location.LocationTracker
import com.meshlink.app.mesh.battery.BatteryMonitor
import com.meshlink.app.mesh.routing.MeshRouter
import com.meshlink.app.mesh.transport.SosBeaconAdvertiser
import com.meshlink.app.sync.GatewaySyncWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Random
import javax.inject.Inject
import javax.inject.Named
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import timber.log.Timber

@HiltViewModel
class SosViewModel private constructor(
    @ApplicationContext private val context: Context,
    @Named("localDeviceId") private val myDeviceId: String,
    private val locationTracker: LocationTracker,
    private val meshRouter: MeshRouter,
    private val nearbyRepository: NearbyRepository,
    private val sosRepository: SosRepository,
    private val deviceRepository: DeviceRepository,
    private val handshakeManager: HandshakeManager,
    private val sosBeaconAdvertiser: SosBeaconAdvertiser,
    private val sosNonceGenerator: com.meshlink.app.mesh.transport.SosNonceGenerator,
    private val aiCoordinator: com.meshlink.app.ai.domain.OfflineAiCoordinator,
    private val settingsRepository: SettingsRepository?,
    private val batteryMonitor: BatteryMonitor?,
    @Suppress("UNUSED_PARAMETER") marker: Unit
) : ViewModel() {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        @Named("localDeviceId") myDeviceId: String,
        locationTracker: LocationTracker,
        meshRouter: MeshRouter,
        nearbyRepository: NearbyRepository,
        sosRepository: SosRepository,
        deviceRepository: DeviceRepository,
        handshakeManager: HandshakeManager,
        sosBeaconAdvertiser: SosBeaconAdvertiser,
        sosNonceGenerator: com.meshlink.app.mesh.transport.SosNonceGenerator,
        aiCoordinator: com.meshlink.app.ai.domain.OfflineAiCoordinator,
        settingsRepository: SettingsRepository,
        batteryMonitor: BatteryMonitor
    ) : this(
        context, myDeviceId, locationTracker, meshRouter, nearbyRepository, sosRepository,
        deviceRepository, handshakeManager, sosBeaconAdvertiser, sosNonceGenerator, aiCoordinator,
        settingsRepository, batteryMonitor, Unit
    )

    @androidx.annotation.VisibleForTesting
    constructor(
        context: Context,
        myDeviceId: String,
        locationTracker: LocationTracker,
        meshRouter: MeshRouter,
        nearbyRepository: NearbyRepository,
        sosRepository: SosRepository,
        deviceRepository: DeviceRepository,
        handshakeManager: HandshakeManager,
        sosBeaconAdvertiser: SosBeaconAdvertiser,
        sosNonceGenerator: com.meshlink.app.mesh.transport.SosNonceGenerator,
        aiCoordinator: com.meshlink.app.ai.domain.OfflineAiCoordinator
    ) : this(
        context, myDeviceId, locationTracker, meshRouter, nearbyRepository, sosRepository,
        deviceRepository, handshakeManager, sosBeaconAdvertiser, sosNonceGenerator, aiCoordinator,
        null, null, Unit
    )

    private val _isBroadcasting = MutableStateFlow(false)
    val isBroadcasting: StateFlow<Boolean> = _isBroadcasting

    // Truthful GPS fix detection
    private val _gpsFixAvailable = MutableStateFlow(false)
    val gpsFixAvailable: StateFlow<Boolean> = _gpsFixAvailable

    enum class UplinkType { NEARBY_BLE, LORA_RF }
    private val _activeUplink = MutableStateFlow(UplinkType.NEARBY_BLE)
    val activeUplink: StateFlow<UplinkType> = _activeUplink

    enum class IncidentType { MED_EVAC, LOST, GEAR, SECURITY, NONE }
    private val _incidentType = MutableStateFlow(IncidentType.NONE)
    val incidentType: StateFlow<IncidentType> = _incidentType

    private val _includeGps = MutableStateFlow(true)
    val includeGps: StateFlow<Boolean> = _includeGps

    private val _includeMedical = MutableStateFlow(false)
    val includeMedical: StateFlow<Boolean> = _includeMedical

    private val _description = MutableStateFlow("")
    val description: StateFlow<String> = _description

    private val _severity = MutableStateFlow(5)
    val severity: StateFlow<Int> = _severity

    private val _sentCount = MutableStateFlow(0)
    val sentCount: StateFlow<Int> = _sentCount

    val connectedPeerCount: StateFlow<Int> = nearbyRepository.connectionStates
        .map { states -> states.count { it.value == ConnectionState.CONNECTED || it.value == ConnectionState.AUTHENTICATED } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val lastMeshError: StateFlow<MeshErrorEvent?> = nearbyRepository.lastError
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    data class PeerVerificationMeta(
        val peerId: String,
        val isVerified: Boolean,
        val sasCode: String?,
        val keyFingerprint: String?
    )

    val peerVerificationMap: StateFlow<Map<String, PeerVerificationMeta>> = deviceRepository.getAllDevices()
        .map { devices ->
            devices.associate { dev ->
                val sas = if (dev.publicKey.isNotEmpty()) handshakeManager.computeSAS(dev.publicKey) else null
                val fp = if (dev.publicKey.isNotEmpty()) HandshakeManager.computeKeyFingerprint(dev.publicKey) else null
                dev.deviceId to PeerVerificationMeta(
                    peerId = dev.deviceId,
                    isVerified = dev.isVerified,
                    sasCode = sas,
                    keyFingerprint = fp
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun verifyPeer(peerId: String) {
        viewModelScope.launch {
            deviceRepository.markDeviceAsVerified(peerId)
        }
    }

    val receivedSosAlerts: StateFlow<List<SosPacketData>> = sosRepository.getAllSosPackets()
        .map { list -> list.filter { it.senderId != myDeviceId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val quarantinedBeacons: StateFlow<List<com.meshlink.app.domain.model.QuarantinedSosBeacon>> =
        nearbyRepository.quarantinedBeacons

    fun clearQuarantinedBeacons() {
        nearbyRepository.clearQuarantinedBeacons()
    }

    enum class SosDeliveryState {
        IDLE,
        PENDING,
        TRANSMITTING,
        DELIVERED,
        PEER_ACKNOWLEDGED,
        GATEWAY_ACKNOWLEDGED,
        RESPONDER_ACKNOWLEDGED,
        FAILED,
        EXPIRED
    }

    private val _deliveryStatus = MutableStateFlow(SosDeliveryState.IDLE)
    val deliveryStatus: StateFlow<SosDeliveryState> = _deliveryStatus

    private val _activeSosRecord = MutableStateFlow<SosPacketData?>(null)
    val activeSosRecord: StateFlow<SosPacketData?> = _activeSosRecord

    private val _quickTriggerCountdownSec = MutableStateFlow<Int?>(null)
    val quickTriggerCountdownSec: StateFlow<Int?> = _quickTriggerCountdownSec

    val powerStatus: StateFlow<BatteryMonitor.BatteryStatus> =
        (settingsRepository?.powerOperationMode ?: MutableStateFlow(PowerOperationMode.BALANCED))
            .map { pref -> batteryMonitor?.readBatteryStatus(pref) ?: BatteryMonitor.BatteryStatus(effectiveMode = pref) }
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000),
                BatteryMonitor.BatteryStatus()
            )

    val ackStage: StateFlow<SosPacketData.AckStage> = combine(_deliveryStatus, _activeSosRecord) { state, record ->
        when {
            state == SosDeliveryState.RESPONDER_ACKNOWLEDGED || record?.ackStage == SosPacketData.AckStage.RESPONDER_ACKED ->
                SosPacketData.AckStage.RESPONDER_ACKED
            state == SosDeliveryState.GATEWAY_ACKNOWLEDGED || state == SosDeliveryState.DELIVERED ||
                record?.ackStage == SosPacketData.AckStage.GATEWAY_ACKED ->
                SosPacketData.AckStage.GATEWAY_ACKED
            state == SosDeliveryState.PEER_ACKNOWLEDGED || record?.ackStage == SosPacketData.AckStage.HOP_ACKED ->
                SosPacketData.AckStage.HOP_ACKED
            else -> SosPacketData.AckStage.QUEUED
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SosPacketData.AckStage.QUEUED)

    @Volatile private var activeSosMessageId: String? = null
    private var broadcastJob: Job? = null
    private var retryJob: Job? = null
    private var countdownJob: Job? = null
    private var gpsEnrichmentJob: Job? = null

    @Volatile private var lastToggleTimestampMs: Long = 0L

    private val random = Random()

    init {
        // Collect incoming packets for SOS notification and peer ACKs
        viewModelScope.launch {
            nearbyRepository.incomingPackets.collect { packet ->
                if (packet.type == MeshPacket.PacketType.SOS && packet.senderName != "Unverified Nearby SOS") {
                    try {
                        aiCoordinator.onSosActivated()
                    } catch (t: Throwable) {
                        Timber.w(t, "Failed to notify aiCoordinator of incoming SOS; continuing SOS processing")
                    }
                } else if (packet.type == MeshPacket.PacketType.ACK) {
                    val activeId = activeSosMessageId
                    if (activeId != null && packet.content == activeId) {
                        val current = _deliveryStatus.value
                        if (current == SosDeliveryState.PEER_ACKNOWLEDGED ||
                            current == SosDeliveryState.GATEWAY_ACKNOWLEDGED ||
                            current == SosDeliveryState.RESPONDER_ACKNOWLEDGED
                        ) {
                            Timber.d("SosViewModel: Duplicate or late peer ACK received for $activeId (state=$current)")
                            return@collect
                        }
                        Timber.i("SosViewModel: Received peer Hop-ACK for active SOS beacon $activeId")
                        _deliveryStatus.value = SosDeliveryState.PEER_ACKNOWLEDGED
                        retryJob?.cancel()
                        retryJob = null
                        sosRepository.acknowledgeSos(activeId)
                    }
                }
            }
        }

        // Observe durable SOS storage so background Hop-ACK (MeshRouter), Gateway-ACK, and
        // Responder-ACK (GatewaySyncWorker) updates are reflected truthfully in real time.
        viewModelScope.launch {
            sosRepository.getAllSosPackets().collect { packets ->
                val targetId = activeSosMessageId
                val matched = if (targetId != null) {
                    packets.firstOrNull { it.uuid == targetId }
                } else {
                    packets.firstOrNull {
                        it.senderId == myDeviceId &&
                            it.status != SosPacketData.SosStatus.CANCELLED &&
                            it.status != SosPacketData.SosStatus.EXPIRED
                    }
                }
                _activeSosRecord.value = matched
                if (matched != null) {
                    if (activeSosMessageId == null) {
                        activeSosMessageId = matched.uuid
                    }
                    when (matched.ackStage) {
                        SosPacketData.AckStage.RESPONDER_ACKED -> {
                            if (_deliveryStatus.value != SosDeliveryState.RESPONDER_ACKNOWLEDGED) {
                                _deliveryStatus.value = SosDeliveryState.RESPONDER_ACKNOWLEDGED
                                retryJob?.cancel()
                                retryJob = null
                            }
                        }
                        SosPacketData.AckStage.GATEWAY_ACKED -> {
                            if (_deliveryStatus.value != SosDeliveryState.RESPONDER_ACKNOWLEDGED &&
                                _deliveryStatus.value != SosDeliveryState.GATEWAY_ACKNOWLEDGED
                            ) {
                                _deliveryStatus.value = SosDeliveryState.GATEWAY_ACKNOWLEDGED
                                retryJob?.cancel()
                                retryJob = null
                            }
                        }
                        SosPacketData.AckStage.HOP_ACKED -> {
                            if (_deliveryStatus.value == SosDeliveryState.IDLE ||
                                _deliveryStatus.value == SosDeliveryState.PENDING ||
                                _deliveryStatus.value == SosDeliveryState.TRANSMITTING ||
                                _deliveryStatus.value == SosDeliveryState.FAILED
                            ) {
                                _deliveryStatus.value = SosDeliveryState.PEER_ACKNOWLEDGED
                                retryJob?.cancel()
                                retryJob = null
                            }
                        }
                        SosPacketData.AckStage.QUEUED -> Unit
                    }
                }
            }
        }

        // Process recreation / app restart recovery: check durable storage for unacknowledged active SOS
        viewModelScope.launch {
            try {
                val active = sosRepository.getActiveLocalSos()
                if (active != null && (
                        active.status == SosPacketData.SosStatus.PENDING ||
                            active.status == SosPacketData.SosStatus.SENT ||
                            active.status == SosPacketData.SosStatus.FAILED
                        )
                ) {
                    Timber.i("SosViewModel: Recovered active unacknowledged SOS from durable storage: uuid=${active.uuid}")
                    activeSosMessageId = active.uuid
                    _isBroadcasting.value = true
                    _deliveryStatus.value = if (active.status == SosPacketData.SosStatus.PENDING) {
                        SosDeliveryState.PENDING
                    } else {
                        SosDeliveryState.TRANSMITTING
                    }
                    startRetryLoop(active)
                }
            } catch (t: Throwable) {
                Timber.w(t, "SosViewModel: failed to query durable storage for process recovery")
            }
        }

        refreshGpsStatus()
    }

    fun refreshGpsStatus() {
        viewModelScope.launch {
            val location = locationTracker.getCurrentLocation(timeoutMs = 1500)
            _gpsFixAvailable.value = (
                location != null &&
                    !location.latitude.isNaN() && !location.longitude.isNaN() &&
                    (location.latitude != 0.0 || location.longitude != 0.0)
                )
        }
    }

    fun setUplink(type: UplinkType) {
        _activeUplink.value = type
    }
    fun setIncidentType(type: IncidentType) {
        _incidentType.value = type
    }
    fun setDescription(text: String) {
        _description.value = text
    }
    fun setSeverity(level: Int) {
        _severity.value = level.coerceIn(1, 5)
    }
    fun toggleGps() {
        _includeGps.value = !_includeGps.value
    }
    fun toggleMedical() {
        _includeMedical.value = !_includeMedical.value
    }

    fun toggleSos() {
        val now = System.currentTimeMillis()
        // Rate-limiting safeguard: debounce rapid clicks within 1000ms
        if (now - lastToggleTimestampMs < 1000L) {
            Timber.w("SosViewModel: Rapid toggle debounced; ignoring duplicate request")
            return
        }
        lastToggleTimestampMs = now

        if (_quickTriggerCountdownSec.value != null) {
            cancelQuickSosCountdown()
            return
        }

        if (_isBroadcasting.value) {
            cancelSos()
        } else {
            activateSos()
        }
    }

    /**
     * Starts an accidental-trigger protection countdown ([windowSec] coerced to 3..15s) before
     * activating an SOS broadcast. Calling [cancelQuickSosCountdown] aborts before transmission.
     */
    fun triggerQuickSosWithCountdown(windowSec: Int = 5) {
        if (_isBroadcasting.value || countdownJob?.isActive == true) {
            return
        }
        val clamped = windowSec.coerceIn(3, 15)
        countdownJob = viewModelScope.launch {
            try {
                for (remaining in clamped downTo 1) {
                    _quickTriggerCountdownSec.value = remaining
                    delay(1_000L)
                }
                _quickTriggerCountdownSec.value = null
                if (!_isBroadcasting.value) {
                    activateSos()
                }
            } finally {
                _quickTriggerCountdownSec.value = null
            }
        }
    }

    fun cancelQuickSosCountdown() {
        countdownJob?.cancel()
        countdownJob = null
        _quickTriggerCountdownSec.value = null
        Timber.i("SosViewModel: Quick SOS trigger cancelled during safety countdown window")
    }

    private fun cancelSos() {
        val currentId = activeSosMessageId
        cancelQuickSosCountdown()
        gpsEnrichmentJob?.cancel()
        gpsEnrichmentJob = null
        _isBroadcasting.value = false
        _deliveryStatus.value = SosDeliveryState.IDLE
        _activeSosRecord.value = null
        activeSosMessageId = null
        broadcastJob?.cancel()
        broadcastJob = null
        retryJob?.cancel()
        retryJob = null

        nearbyRepository.cancelSos()
        sosBeaconAdvertiser.stopAdvertising()
        if (currentId != null) {
            viewModelScope.launch {
                sosRepository.cancelSos(currentId)
            }
        }

        try {
            aiCoordinator.onSosDeactivated()
        } catch (t: Throwable) {
            Timber.w(t, "Failed to notify aiCoordinator of SOS deactivation")
        }
    }

    private fun activateSos() {
        _isBroadcasting.value = true
        _deliveryStatus.value = SosDeliveryState.PENDING
        try {
            aiCoordinator.onSosActivated()
        } catch (t: Throwable) {
            Timber.w(t, "Failed to notify aiCoordinator of SOS activation; continuing SOS broadcast")
        }
        broadcastSos()
    }

    private fun broadcastSos() {
        broadcastJob?.cancel()
        broadcastJob = viewModelScope.launch {
            val incidentStr = if (_incidentType.value != IncidentType.NONE) "[${_incidentType.value.name}] " else ""
            val customDesc = _description.value.trim()
            var message = if (customDesc.isNotEmpty()) {
                "SOS! ${incidentStr}$customDesc"
            } else {
                "SOS! ${incidentStr}I need help!"
            }

            var lat: Double? = null
            var lon: Double? = null

            if (_includeGps.value) {
                val location = locationTracker.getCurrentLocation(timeoutMs = 3000)
                if (location != null && _isBroadcasting.value) {
                    val candidateLat = location.latitude
                    val candidateLon = location.longitude
                    if (!candidateLat.isNaN() && !candidateLon.isNaN() &&
                        candidateLat in -90.0..90.0 && candidateLon in -180.0..180.0 &&
                        (candidateLat != 0.0 || candidateLon != 0.0)
                    ) {
                        lat = candidateLat
                        lon = candidateLon
                        val mapsUrl = locationTracker.formatLocationUrl(location)
                        message += "\nLocation: $mapsUrl"
                    } else {
                        message += "\nLocation: unavailable (no GPS fix)"
                    }
                } else if (_isBroadcasting.value) {
                    Timber.w("Failed to get location for SOS")
                    message += "\nLocation: unavailable (no GPS fix)"
                }
            } else {
                message += "\nLocation: omitted by user"
            }

            if (_includeMedical.value && _isBroadcasting.value) {
                val profile = com.meshlink.app.ui.medical.MedicalProfileStore.load(context)
                val bg = profile.bloodGroup
                val allergies = profile.allergies
                val meds = profile.medications

                val builder = java.lang.StringBuilder("\nMedical Info:\n")
                if (bg.isNotBlank()) builder.append("Blood: $bg\n")
                if (allergies.isNotBlank()) builder.append("Allergies: $allergies\n")
                if (meds.isNotBlank()) builder.append("Meds: $meds\n")

                if (builder.toString() != "\nMedical Info:\n") {
                    message += builder.toString()
                }
            }

            val eType = when (_incidentType.value) {
                IncidentType.MED_EVAC -> SosPacketData.EmergencyType.MEDICAL
                IncidentType.LOST -> SosPacketData.EmergencyType.LOST
                IncidentType.GEAR -> SosPacketData.EmergencyType.OTHER
                IncidentType.SECURITY -> SosPacketData.EmergencyType.SECURITY
                IncidentType.NONE -> SosPacketData.EmergencyType.OTHER
            }

            if (!_isBroadcasting.value) {
                Timber.w("SosViewModel: SOS broadcasting was cancelled while preparing packet; aborting enqueue")
                return@launch
            }

            val packetData = SosPacketData(
                senderId = myDeviceId,
                emergencyType = eType,
                severity = _severity.value.coerceIn(1, 5),
                latitude = lat,
                longitude = lon,
                message = message.trim(),
                status = SosPacketData.SosStatus.PENDING
            )

            activeSosMessageId = packetData.uuid

            // Persist to durable queue with duplicate suppression
            val enqueued = sosRepository.enqueueSos(packetData)
            if (!enqueued) {
                Timber.w("SosViewModel: SOS with uuid ${packetData.uuid} already enqueued; skipping duplicate")
                return@launch
            }

            // Schedule immediate gateway upload when internet/LAN link is available
            enqueueGatewaySync()

            if (lat == null && _includeGps.value && _isBroadcasting.value) {
                launchLateGpsEnrichment(packetData, message.trim())
            }

            if (!_isBroadcasting.value) {
                Timber.w("SosViewModel: SOS broadcasting was cancelled while enqueuing; aborting retry loop")
                return@launch
            }

            startRetryLoop(packetData)
        }
    }

    /**
     * F7: When the initial 3s GPS fix times out, transmit immediately without blocking and follow up
     * once if a valid GPS fix locks shortly afterward so coordinates still reach peers & gateway.
     */
    private fun launchLateGpsEnrichment(packetData: SosPacketData, baseMessage: String) {
        gpsEnrichmentJob?.cancel()
        gpsEnrichmentJob = viewModelScope.launch {
            delay(LATE_GPS_POLL_DELAY_MS)
            if (!_isBroadcasting.value || !_includeGps.value) return@launch
            val lateLocation = locationTracker.getCurrentLocation(timeoutMs = LATE_GPS_WINDOW_MS)
                ?: return@launch
            val lat = lateLocation.latitude
            val lon = lateLocation.longitude
            if (lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0 || (lat == 0.0 && lon == 0.0)) {
                return@launch
            }
            if (!_isBroadcasting.value) return@launch
            _gpsFixAvailable.value = true
            val mapsUrl = locationTracker.formatLocationUrl(lateLocation)
            val updatedMsg = if (baseMessage.contains("Location: unavailable (no GPS fix)")) {
                baseMessage.replace("Location: unavailable (no GPS fix)", "Location: $mapsUrl")
            } else {
                "$baseMessage\nLocation: $mapsUrl"
            }
            val updatedPacket = packetData.copy(
                latitude = lat,
                longitude = lon,
                message = updatedMsg
            )
            if (sosRepository.updateSosCoordinates(packetData.uuid, lat, lon, updatedMsg)) {
                enqueueGatewaySync()
                runCatching {
                    if (_activeUplink.value == UplinkType.LORA_RF) {
                        nearbyRepository.sendSosViaLoRa(updatedPacket.toJson())
                    } else {
                        nearbyRepository.sendSos(updatedPacket.toJson())
                    }
                }.onFailure { err ->
                    Timber.w(err, "SosViewModel: failed sending late GPS enrichment packet")
                }
            }
        }
    }

    private fun enqueueGatewaySync() {
        try {
            WorkManager.getInstance(context).enqueueUniqueWork(
                GatewaySyncWorker.WORK_NAME_IMMEDIATE,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                GatewaySyncWorker.buildWorkRequest()
            )
        } catch (t: Throwable) {
            // Ignored in Robolectric / unit test environments without WorkManager initialized
            Timber.d(t, "SosViewModel: Skipping WorkManager enqueue in non-WorkManager environment")
        }
    }

    private fun startRetryLoop(packetData: SosPacketData) {
        retryJob?.cancel()
        retryJob = viewModelScope.launch {
            var attempt = 0
            var delayMs = INITIAL_BACKOFF_MS

            while (_isBroadcasting.value && attempt < MAX_RETRY_ATTEMPTS) {
                attempt++
                try {
                    _deliveryStatus.value = SosDeliveryState.TRANSMITTING
                    sosRepository.updateSosStatus(packetData.uuid, SosPacketData.SosStatus.SENT)

                    // Send via selected uplink: LoRa RF routes over Meshtastic + Nearby redundancy
                    if (_activeUplink.value == UplinkType.LORA_RF) {
                        nearbyRepository.sendSosViaLoRa(packetData.toJson())
                    } else {
                        nearbyRepository.sendSos(packetData.toJson())
                    }
                    _sentCount.value = _sentCount.value + 1
                    Timber.d("SosViewModel: broadcast attempt $attempt succeeded for ${packetData.uuid}")
                } catch (t: Throwable) {
                    Timber.e(t, "SosViewModel: broadcast attempt $attempt failed for ${packetData.uuid}")
                }

                // If Hop-ACK, Gateway-ACK, or Responder-ACK already arrived, exit immediately
                if (_deliveryStatus.value == SosDeliveryState.PEER_ACKNOWLEDGED ||
                    _deliveryStatus.value == SosDeliveryState.GATEWAY_ACKNOWLEDGED ||
                    _deliveryStatus.value == SosDeliveryState.RESPONDER_ACKNOWLEDGED
                ) {
                    break
                }

                // Bounded exponential backoff with jitter
                val jitter = random.nextInt(500)
                val totalDelay = (delayMs + jitter).coerceAtMost(MAX_BACKOFF_MS)
                delay(totalDelay)
                delayMs = (delayMs * BACKOFF_MULTIPLIER).toLong().coerceAtMost(MAX_BACKOFF_MS)
            }

            // If retry exhausted and still transmitting without ACK
            if (_isBroadcasting.value && _deliveryStatus.value == SosDeliveryState.TRANSMITTING && attempt >= MAX_RETRY_ATTEMPTS) {
                Timber.w("SosViewModel: Max retry attempts ($MAX_RETRY_ATTEMPTS) exhausted for ${packetData.uuid}")
                _deliveryStatus.value = SosDeliveryState.FAILED
                sosRepository.updateSosStatus(packetData.uuid, SosPacketData.SosStatus.FAILED)
            }
        }
    }

    companion object {
        const val INITIAL_BACKOFF_MS = 2000L
        const val BACKOFF_MULTIPLIER = 2.0
        const val MAX_BACKOFF_MS = 30000L
        const val MAX_RETRY_ATTEMPTS = 5
        const val LATE_GPS_POLL_DELAY_MS = 2_000L
        const val LATE_GPS_WINDOW_MS = 10_000L
    }
}
