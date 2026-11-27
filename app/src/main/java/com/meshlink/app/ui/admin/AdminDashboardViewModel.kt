package com.meshlink.app.ui.admin

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.meshlink.app.crypto.cipher.EncryptionService
import com.meshlink.app.crypto.identity.AdminAuthManager
import com.meshlink.app.crypto.identity.AdminAuthResult
import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.data.local.dao.AdminAuditDao
import com.meshlink.app.data.local.dao.AssignmentDao
import com.meshlink.app.data.local.dao.DeviceDao
import com.meshlink.app.data.local.dao.SosPacketDao
import com.meshlink.app.data.local.entity.AdminAuditEntity
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.mesh.routing.RoutingTable
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.inject.Inject
import javax.inject.Named

enum class NodeSource {
    LOCAL_DIAGNOSTIC,
    NEARBY_PEER,
    ROUTED_RELAY,
    CLOUD_FLEET
}

data class AdminNodeUi(
    val deviceId: String,
    val displayName: String,
    val connectionState: String,
    val batteryLevel: Int?, // null if not reported by node protocol (renders as "Unknown")
    val lastSeenTimestamp: Long, // 0L if unknown
    val role: String,
    val isVerified: Boolean,
    val source: NodeSource = NodeSource.NEARBY_PEER,
    val rssi: Int? = null
)

data class AdminAssignmentUi(
    val id: String,
    val incidentId: String,
    val responderId: String,
    val role: String,
    val status: String,
    val priority: Int,
    val description: String,
    val offeredAt: Long
)

data class AdminSosAlertUi(
    val uuid: String,
    val senderId: String,
    val senderName: String,
    val emergencyType: String,
    val severity: Int,
    val hopCount: Int,
    val timestamp: Long,
    val latitude: Double?,
    val longitude: Double?,
    val status: String,
    val message: String
)

data class AdminOverviewStats(
    val totalNodes: Int = 0,
    val connectedNodes: Int = 0,
    val activeSosCount: Int = 0,
    val totalAssignments: Int = 0,
    val pendingAssignments: Int = 0,
    val systemUptime: String = "--:--",
    val meshSyncState: String = "IDLE"
)

data class AdminConfigUi(
    val useNearby: Boolean = true,
    val useMeshtastic: Boolean = false,
    val batteryOptimization: Boolean = true
)

data class AdminAuditEntry(
    val id: String,
    val timestamp: Long,
    val action: String,
    val detail: String,
    val actor: String,
    val prevHash: String = "",
    val entryHash: String = "",
    val signature: String = ""
)

@HiltViewModel
class AdminDashboardViewModel @Inject constructor(
    private val routingTable: RoutingTable,
    private val nearbyRepository: NearbyRepository,
    private val assignmentDao: AssignmentDao,
    private val deviceDao: DeviceDao,
    private val sosPacketDao: SosPacketDao,
    private val settingsRepository: SettingsRepository,
    private val adminAuthManager: AdminAuthManager,
    private val adminAuditDao: AdminAuditDao,
    private val keyProvider: KeyProvider,
    private val encryptionService: EncryptionService,
    @Named("localDeviceId") private val localDeviceId: String
) : ViewModel() {

    // Strict Tactical Admin Gate: Fail-closed until authorized via Keystore-backed AdminAuthManager
    private val _isAuthorized = MutableStateFlow(false)
    val isAuthorized: StateFlow<Boolean> = _isAuthorized.asStateFlow()

    private val _isProvisioned = MutableStateFlow(adminAuthManager.isProvisioned)
    val isProvisioned: StateFlow<Boolean> = _isProvisioned.asStateFlow()

    private val _lockoutRemainingSeconds = MutableStateFlow(adminAuthManager.getLockoutRemainingSeconds())
    val lockoutRemainingSeconds: StateFlow<Long> = _lockoutRemainingSeconds.asStateFlow()

    private val _sessionRemainingSeconds = MutableStateFlow(adminAuthManager.getSessionRemainingSeconds())
    val sessionRemainingSeconds: StateFlow<Long> = _sessionRemainingSeconds.asStateFlow()

    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()

    private val _selectedAuditAction = MutableStateFlow<String?>(null)
    val selectedAuditAction: StateFlow<String?> = _selectedAuditAction.asStateFlow()

    // Persistent Append-Only Hash-Chained Room Audit trail with immediate in-memory cache
    private val _auditLog = MutableStateFlow<List<AdminAuditEntry>>(emptyList())
    val auditLog: StateFlow<List<AdminAuditEntry>> = _auditLog.asStateFlow()

    val filteredAuditLog: StateFlow<List<AdminAuditEntry>> = combine(
        _auditLog,
        _selectedAuditAction
    ) { entries, selectedAction ->
        if (selectedAction == null) entries else entries.filter { it.action == selectedAction }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // Truthful device uptime derived from system hardware clock
    private val _systemUptime = MutableStateFlow(formatDeviceUptime())
    val systemUptime: StateFlow<String> = _systemUptime.asStateFlow()

    fun unlockAdmin(pin: String): Boolean {
        return when (val result = adminAuthManager.authenticate(pin)) {
            is AdminAuthResult.Success -> {
                _isAuthorized.value = true
                _authError.value = null
                _lockoutRemainingSeconds.value = 0L
                _sessionRemainingSeconds.value = adminAuthManager.getSessionRemainingSeconds()
                recordAuditAction("ADMIN_UNLOCKED", "Administrative access granted on device $localDeviceId")
                true
            }
            is AdminAuthResult.LockedOut -> {
                _isAuthorized.value = false
                _lockoutRemainingSeconds.value = result.remainingSeconds
                _authError.value = "Terminal locked due to excessive failed attempts. Try again in ${result.remainingSeconds}s."
                recordAuditAction("ADMIN_LOCKOUT", "Administrative terminal locked out for ${result.remainingSeconds}s on device $localDeviceId")
                false
            }
            is AdminAuthResult.InvalidPin -> {
                _isAuthorized.value = false
                _authError.value = "Incorrect administrative PIN. ${result.remainingAttempts} attempts remaining before lockout."
                recordAuditAction("ADMIN_AUTH_FAILED", "Failed administrative login attempt on device $localDeviceId (remaining=${result.remainingAttempts})")
                false
            }
            is AdminAuthResult.NotProvisioned -> {
                _isAuthorized.value = false
                _isProvisioned.value = false
                _authError.value = "Admin credentials not provisioned on hardware Keystore. Set master PIN first."
                recordAuditAction("ADMIN_NOT_PROVISIONED", "Authentication attempted on unprovisioned device $localDeviceId")
                false
            }
        }
    }

    fun unlockWithBiometric(): Boolean {
        return when (val result = adminAuthManager.authenticateBiometric()) {
            is AdminAuthResult.Success -> {
                _isAuthorized.value = true
                _authError.value = null
                _lockoutRemainingSeconds.value = 0L
                _sessionRemainingSeconds.value = adminAuthManager.getSessionRemainingSeconds()
                recordAuditAction("ADMIN_BIOMETRIC_UNLOCKED", "Administrative access granted via biometric verification on device $localDeviceId")
                true
            }
            is AdminAuthResult.LockedOut -> {
                _isAuthorized.value = false
                _lockoutRemainingSeconds.value = result.remainingSeconds
                _authError.value = "Terminal locked due to excessive failed attempts. Try again in ${result.remainingSeconds}s."
                recordAuditAction("ADMIN_LOCKOUT", "Biometric unlock rejected: terminal locked out for ${result.remainingSeconds}s on device $localDeviceId")
                false
            }
            is AdminAuthResult.NotProvisioned -> {
                _isAuthorized.value = false
                _isProvisioned.value = false
                _authError.value = "Admin credentials not provisioned. Set master PIN first."
                recordAuditAction("ADMIN_NOT_PROVISIONED", "Biometric unlock attempted on unprovisioned device $localDeviceId")
                false
            }
            is AdminAuthResult.InvalidPin -> false
        }
    }

    fun extendSession() {
        if (checkAuthorized("extend session")) {
            adminAuthManager.extendSession(300_000L)
            _sessionRemainingSeconds.value = adminAuthManager.getSessionRemainingSeconds()
            recordAuditAction("SESSION_EXTENDED", "Administrative session extended by 5 minutes on device $localDeviceId")
        }
    }

    fun setAuditFilter(action: String?) {
        _selectedAuditAction.value = action
    }

    fun provisionMasterPin(pin: String): Boolean {
        val success = adminAuthManager.provisionMasterPin(pin)
        if (success) {
            _isProvisioned.value = true
            _authError.value = null
            recordAuditAction("ADMIN_CREDENTIAL_PROVISIONED", "Master administrative credential provisioned in Keystore on device $localDeviceId")
        } else {
            _authError.value = "Invalid PIN. Must be 4 to 8 numeric digits."
        }
        return success
    }

    fun lockAdmin(reason: String = "USER_LOCK") {
        adminAuthManager.lockSession()
        _isAuthorized.value = false
        _sessionRemainingSeconds.value = 0L
        recordAuditAction("ADMIN_LOCKED", "Administrative session locked ($reason) on device $localDeviceId")
    }

    private fun checkAuthorized(operationName: String): Boolean {
        if (!adminAuthManager.isSessionValid()) {
            _isAuthorized.value = false
            _sessionRemainingSeconds.value = 0L
            _authError.value = "Session expired or unauthorized. Please re-authenticate."
            recordAuditAction("UNAUTHORIZED_ACCESS_BLOCKED", "Blocked unauthorized attempt to $operationName on device $localDeviceId")
            return false
        }
        return true
    }

    fun refreshSessionState() {
        _systemUptime.value = formatDeviceUptime()
        _lockoutRemainingSeconds.value = adminAuthManager.getLockoutRemainingSeconds()
        if (_isAuthorized.value) {
            val remaining = adminAuthManager.getSessionRemainingSeconds()
            _sessionRemainingSeconds.value = remaining
            if (remaining <= 0L && !adminAuthManager.isSessionValid()) {
                _isAuthorized.value = false
                _sessionRemainingSeconds.value = 0L
                _authError.value = "Administrative session expired due to inactivity."
                recordAuditAction("ADMIN_SESSION_EXPIRED", "Session automatically expired after 5m of inactivity on device $localDeviceId")
            }
        }
    }

    init {
        recordAuditAction("SESSION_INIT", "Admin dashboard initialized on device $localDeviceId")
        viewModelScope.launch {
            adminAuditDao.getRecent(100).collect { entities ->
                if (entities.isNotEmpty()) {
                    _auditLog.value = entities.map { entity ->
                        AdminAuditEntry(
                            id = entity.id,
                            timestamp = entity.timestamp,
                            action = entity.action,
                            detail = entity.detail,
                            actor = entity.actor,
                            prevHash = entity.prevHash,
                            entryHash = entity.entryHash,
                            signature = entity.signature
                        )
                    }
                }
            }
        }
    }

    // Consolidated node state from Room Known Devices, Nearby Connections, and Routing Graph
    val nodes: StateFlow<List<AdminNodeUi>> = combine(
        deviceDao.getAll(),
        nearbyRepository.discoveredDevices,
        nearbyRepository.connectionStates,
        routingTable.graphFlow
    ) { knownDevices, discovered, states, graph ->
        val nodeMap = mutableMapOf<String, AdminNodeUi>()

        for (device in knownDevices) {
            val state = states[device.deviceId]?.name ?: "KNOWN"
            val linkBattery = graph[localDeviceId]?.get(device.deviceId)?.battery
            nodeMap[device.deviceId] = AdminNodeUi(
                deviceId = device.deviceId,
                displayName = device.displayName.ifBlank { "Node ${device.deviceId.take(6)}" },
                connectionState = state,
                batteryLevel = if (linkBattery != null && linkBattery in 1..100) linkBattery else null,
                lastSeenTimestamp = device.lastSeen,
                role = "PEER",
                isVerified = device.isVerified,
                source = NodeSource.NEARBY_PEER
            )
        }

        for (disc in discovered) {
            val peerId = nearbyRepository.peerDeviceIdForEndpoint(disc.endpointId) ?: disc.endpointId
            val state = states[disc.endpointId]?.name ?: "DISCOVERED"
            val linkBattery = graph[localDeviceId]?.get(peerId)?.battery
            val existing = nodeMap[peerId]

            nodeMap[peerId] = AdminNodeUi(
                deviceId = peerId,
                displayName = existing?.displayName ?: disc.name.ifBlank { "Endpoint ${disc.endpointId}" },
                connectionState = state,
                batteryLevel = if (linkBattery != null && linkBattery in 1..100) linkBattery else existing?.batteryLevel,
                lastSeenTimestamp = System.currentTimeMillis(),
                role = existing?.role ?: "DISCOVERED",
                isVerified = existing?.isVerified ?: false,
                source = NodeSource.NEARBY_PEER
            )
        }

        val localLinks = graph[localDeviceId] ?: emptyMap()
        for ((targetId, link) in localLinks) {
            if (!nodeMap.containsKey(targetId)) {
                nodeMap[targetId] = AdminNodeUi(
                    deviceId = targetId,
                    displayName = "Mesh Peer ${targetId.take(6)}",
                    connectionState = "MESH_ROUTE",
                    batteryLevel = if (link.battery in 1..100) link.battery else null,
                    lastSeenTimestamp = link.timestamp,
                    role = "RELAY",
                    isVerified = false,
                    source = NodeSource.ROUTED_RELAY
                )
            }
        }

        nodeMap.values.sortedByDescending { it.lastSeenTimestamp }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val assignments: StateFlow<List<AdminAssignmentUi>> = assignmentDao.getAll()
        .combine(MutableStateFlow(Unit)) { entities, _ ->
            entities.map { entity ->
                AdminAssignmentUi(
                    id = entity.id,
                    incidentId = entity.incidentId,
                    responderId = entity.responderId,
                    role = entity.role,
                    status = entity.status,
                    priority = entity.priority,
                    description = entity.description.ifBlank { entity.notes },
                    offeredAt = entity.offeredAt
                )
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val activeSosAlerts: StateFlow<List<AdminSosAlertUi>> = sosPacketDao.getActiveSosAlerts()
        .combine(MutableStateFlow(Unit)) { list, _ ->
            list.map { e ->
                val hasCoords = (e.latitude != 0.0 || e.longitude != 0.0)
                AdminSosAlertUi(
                    uuid = e.uuid,
                    senderId = e.senderId,
                    senderName = e.senderName.ifBlank { "Node ${e.senderId.take(6)}" },
                    emergencyType = e.emergencyType,
                    severity = e.severity,
                    hopCount = e.hopCount,
                    timestamp = e.timestamp,
                    latitude = if (hasCoords) e.latitude else null,
                    longitude = if (hasCoords) e.longitude else null,
                    status = e.status,
                    message = e.message
                )
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val overviewStats: StateFlow<AdminOverviewStats> = combine(
        nodes,
        sosPacketDao.getAll(),
        assignments,
        systemUptime
    ) { currentNodes, sosList, currentAssignments, uptime ->
        val connected = currentNodes.count { it.connectionState == "CONNECTED" }
        val activeSos = sosList.count {
            it.status in setOf("PENDING", "QUEUED_OFFLINE", "SENT", "RELAYED", "ACTIVE", "RECEIVED_BY_COMMAND")
        }
        val pendingAssignments = currentAssignments.count { it.status == "OFFERED" || it.status == "DISPATCHED" }

        AdminOverviewStats(
            totalNodes = currentNodes.size,
            connectedNodes = connected,
            activeSosCount = activeSos,
            totalAssignments = currentAssignments.size,
            pendingAssignments = pendingAssignments,
            systemUptime = uptime,
            meshSyncState = if (connected > 0) "ACTIVE_MESH" else "LOCAL_ONLY"
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AdminOverviewStats())

    fun acknowledgeSosAlert(uuid: String) {
        if (!checkAuthorized("acknowledge SOS $uuid")) return
        viewModelScope.launch {
            sosPacketDao.updateStatus(uuid, "ACKNOWLEDGED")
            recordAuditAction("SOS_ACKNOWLEDGED", "Admin locally acknowledged SOS $uuid")
        }
    }

    val config: StateFlow<AdminConfigUi> = combine(
        settingsRepository.useNearby,
        settingsRepository.useMeshtastic,
        settingsRepository.batteryOptimization
    ) { nearby, meshtastic, batteryOpt ->
        AdminConfigUi(
            useNearby = nearby,
            useMeshtastic = meshtastic,
            batteryOptimization = batteryOpt
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AdminConfigUi())

    fun updateAssignmentStatus(assignmentId: String, newStatus: String) {
        if (!checkAuthorized("update assignment $assignmentId to $newStatus")) return
        viewModelScope.launch {
            assignmentDao.updateStatus(assignmentId, newStatus, System.currentTimeMillis(), synced = false)
            recordAuditAction("ASSIGNMENT_UPDATE", "Updated assignment $assignmentId status to $newStatus")
        }
    }

    fun setUseNearby(enabled: Boolean) {
        if (!checkAuthorized("set Nearby transport to $enabled")) return
        viewModelScope.launch {
            settingsRepository.setUseNearby(enabled)
            recordAuditAction("CONFIG_CHANGE", "Nearby transport set to $enabled")
        }
    }

    fun setUseMeshtastic(enabled: Boolean) {
        if (!checkAuthorized("set Meshtastic transport to $enabled")) return
        viewModelScope.launch {
            settingsRepository.setUseMeshtastic(enabled)
            recordAuditAction("CONFIG_CHANGE", "Meshtastic transport set to $enabled")
        }
    }

    fun setBatteryOptimization(enabled: Boolean) {
        if (!checkAuthorized("set Battery optimization to $enabled")) return
        viewModelScope.launch {
            settingsRepository.setBatteryOptimization(enabled)
            recordAuditAction("CONFIG_CHANGE", "Battery optimization set to $enabled")
        }
    }

    fun recordAuditAction(action: String, detail: String) {
        val id = "audit-${System.currentTimeMillis()}-${(1000..9999).random()}"
        val ts = System.currentTimeMillis()
        val prevHash = _auditLog.value.firstOrNull()?.entryHash?.ifBlank { "GENESIS" } ?: "GENESIS"
        val canonical = "$id|$ts|$action|$detail|$localDeviceId|$prevHash"
        val entryHash = sha256Hex(canonical)
        val signature = runCatching { keyProvider.sign(entryHash.toByteArray(Charsets.UTF_8)) }.getOrDefault("")

        val entry = AdminAuditEntry(
            id = id,
            timestamp = ts,
            action = action,
            detail = detail,
            actor = localDeviceId,
            prevHash = prevHash,
            entryHash = entryHash,
            signature = signature
        )
        _auditLog.value = (listOf(entry) + _auditLog.value).take(100)
        viewModelScope.launch {
            adminAuditDao.insert(
                AdminAuditEntity(
                    id = entry.id,
                    timestamp = entry.timestamp,
                    action = entry.action,
                    detail = entry.detail,
                    actor = entry.actor,
                    prevHash = entry.prevHash,
                    entryHash = entry.entryHash,
                    signature = entry.signature
                )
            )
        }
    }

    suspend fun getExportableAuditLogJson(): String {
        val entries = adminAuditDao.getAllEntries()
        val sb = StringBuilder()
        sb.append("[\n")
        entries.forEachIndexed { index, entry ->
            sb.append("  {\n")
            sb.append("    \"id\": \"${escapeJson(entry.id)}\",\n")
            sb.append("    \"timestamp\": ${entry.timestamp},\n")
            sb.append("    \"action\": \"${escapeJson(entry.action)}\",\n")
            sb.append("    \"detail\": \"${escapeJson(entry.detail)}\",\n")
            sb.append("    \"actor\": \"${escapeJson(entry.actor)}\",\n")
            sb.append("    \"prevHash\": \"${escapeJson(entry.prevHash)}\",\n")
            sb.append("    \"entryHash\": \"${escapeJson(entry.entryHash)}\",\n")
            sb.append("    \"signature\": \"${escapeJson(entry.signature)}\"\n")
            sb.append("  }")
            if (index < entries.size - 1) sb.append(",")
            sb.append("\n")
        }
        sb.append("]\n")
        return sb.toString()
    }

    /**
     * Generates a cryptographically signed and AES-256-GCM encrypted JSON debrief envelope
     * ready for secure administrative sharing.
     */
    suspend fun getExportableSignedEncryptedAuditLogJson(): String {
        if (!checkAuthorized("export signed encrypted audit log")) return ""
        val plainJson = getExportableAuditLogJson()
        val plainBytes = plainJson.toByteArray(Charsets.UTF_8)

        val keyGen = KeyGenerator.getInstance("AES").apply { init(256) }
        val aesKey = keyGen.generateKey()
        val cipherBytes = encryptionService.encrypt(plainBytes, aesKey)
        val ciphertextB64 = java.util.Base64.getEncoder().encodeToString(cipherBytes)
        val wrappedKeyB64 = java.util.Base64.getEncoder().encodeToString(aesKey.encoded)
        val payloadHash = sha256Hex(ciphertextB64)
        val signature = runCatching { keyProvider.sign(payloadHash.toByteArray(Charsets.UTF_8)) }.getOrDefault("")
        val pubKeyB64 = runCatching { java.util.Base64.getEncoder().encodeToString(keyProvider.publicKeyBytes) }.getOrDefault("")

        return """
            {
              "format": "NEXUS_SIGNED_ENCRYPTED_AUDIT_V1",
              "cipher": "AES-256-GCM",
              "signerDeviceId": "${escapeJson(localDeviceId)}",
              "publicKeyBase64": "$pubKeyB64",
              "ciphertextHashSha256": "$payloadHash",
              "ecdsaSignature": "$signature",
              "sessionKeyBase64": "$wrappedKeyB64",
              "ciphertextBase64": "$ciphertextB64"
            }
        """.trimIndent()
    }

    private fun escapeJson(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun formatDeviceUptime(): String {
        val millis = SystemClock.elapsedRealtime()
        val hours = TimeUnit.MILLISECONDS.toHours(millis)
        val minutes = TimeUnit.MILLISECONDS.toMinutes(millis) % 60
        val seconds = TimeUnit.MILLISECONDS.toSeconds(millis) % 60
        return if (hours > 0) "${hours}h ${minutes}m" else "${minutes}m ${seconds}s"
    }
}
