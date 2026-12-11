package com.meshlink.app.ui.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.meshlink.app.data.local.dao.SosPacketDao
import com.meshlink.app.data.remote.AdminHealthDto
import com.meshlink.app.data.remote.AdminLoginRequest
import com.meshlink.app.data.remote.AdminUserCreateRequestDto
import com.meshlink.app.data.remote.AdminUserDto
import com.meshlink.app.data.remote.AdminUserUpdateRequestDto
import com.meshlink.app.data.remote.AuditLogDto
import com.meshlink.app.data.remote.CloseIncidentRequest
import com.meshlink.app.data.remote.DeviceStatusUpdateRequestDto
import com.meshlink.app.data.remote.DeviceSummaryDto
import com.meshlink.app.data.remote.DispatchAssignmentRequest
import com.meshlink.app.data.remote.EscalateRequest
import com.meshlink.app.data.remote.IncidentStatusChainDto
import com.meshlink.app.data.remote.MeshBackendService
import com.meshlink.app.data.remote.ReassignRequest
import com.meshlink.app.data.remote.ResponderDto
import com.meshlink.app.data.remote.SosSyncPacketDto
import com.meshlink.app.data.remote.StatusChainStepDto
import com.meshlink.app.data.security.AdminSessionStore
import com.meshlink.app.domain.message.MessageContentMapper
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import retrofit2.HttpException

data class AdminIncidentItem(
    val uuid: String,
    val emergencyType: String,
    val severity: Int,
    val senderName: String,
    val message: String,
    val status: String,
    val timestamp: Long,
    val hopCount: Int,
    val originChannel: String,
    val gatewayDeviceId: String?,
    val relayDeviceId: String?,
    val cloudSynced: Boolean,
    val latitude: Double? = null,
    val longitude: Double? = null
)

enum class AdminDashboardTab(val label: String) {
    QUEUE("Queue"),
    DEVICES("Devices"),
    USERS("Users"),
    AUDIT("Audit")
}

data class AdminDashboardUiState(
    val isAuthenticated: Boolean = false,
    val operatorRole: String? = null,
    val hasSavedSession: Boolean = false,
    val savedSessionUsername: String? = null,
    val activeTab: AdminDashboardTab = AdminDashboardTab.QUEUE,
    val isLoading: Boolean = false,
    val health: AdminHealthDto? = null,
    val responders: List<ResponderDto> = emptyList(),
    val devices: List<DeviceSummaryDto> = emptyList(),
    val users: List<AdminUserDto> = emptyList(),
    val auditLogs: List<AuditLogDto> = emptyList(),
    val auditEventTypeFilter: String = "",
    val statusChains: Map<String, IncidentStatusChainDto> = emptyMap(),
    val selectedChainIncidentId: String? = null,
    val errorMessage: String? = null,
    val actionBanner: String? = null
)

@HiltViewModel
class AdminDashboardViewModel private constructor(
    private val sosPacketDao: SosPacketDao,
    private val backendService: MeshBackendService,
    private val adminSessionStore: AdminSessionStore?,
    @Suppress("UNUSED_PARAMETER") unused: Unit
) : ViewModel() {

    @Inject
    constructor(
        sosPacketDao: SosPacketDao,
        backendService: MeshBackendService,
        adminSessionStore: AdminSessionStore
    ) : this(sosPacketDao, backendService, adminSessionStore, Unit)

    @androidx.annotation.VisibleForTesting
    constructor(
        sosPacketDao: SosPacketDao,
        backendService: MeshBackendService
    ) : this(sosPacketDao, backendService, null, Unit)

    private var authHeader: String? = null

    private val _uiState = MutableStateFlow(
        adminSessionStore?.readSession()?.let { saved ->
            AdminDashboardUiState(
                hasSavedSession = true,
                savedSessionUsername = saved.username
            )
        } ?: AdminDashboardUiState()
    )
    val uiState: StateFlow<AdminDashboardUiState> = _uiState.asStateFlow()

    private val cloudIncidentsFlow = MutableStateFlow<List<SosSyncPacketDto>>(emptyList())

    val pendingLocalSyncCount: StateFlow<Int> = sosPacketDao.getPendingCloudSyncCountFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val incidents: StateFlow<List<AdminIncidentItem>> = combine(
        sosPacketDao.getAll(),
        cloudIncidentsFlow
    ) { localEntities, cloudDtos ->
        val merged = linkedMapOf<String, AdminIncidentItem>()

        cloudDtos.forEach { dto ->
            val channel = dto.originChannel ?: if (dto.hopCount > 0) "MESH_RELAY" else "DIRECT_CLOUD"
            merged[dto.uuid] = AdminIncidentItem(
                uuid = dto.uuid,
                emergencyType = dto.emergencyType,
                severity = dto.severity,
                senderName = dto.senderName.ifBlank { dto.senderId },
                message = MessageContentMapper.mapPreview(dto.message, isSos = true, id = dto.uuid),
                status = dto.status,
                timestamp = dto.timestamp,
                hopCount = dto.hopCount,
                originChannel = channel,
                gatewayDeviceId = dto.gatewayDeviceId,
                relayDeviceId = dto.relayDeviceId,
                cloudSynced = true,
                latitude = dto.latitude,
                longitude = dto.longitude
            )
        }

        localEntities.forEach { entity ->
            if (!merged.containsKey(entity.uuid)) {
                merged[entity.uuid] = AdminIncidentItem(
                    uuid = entity.uuid,
                    emergencyType = entity.emergencyType,
                    severity = entity.severity,
                    senderName = entity.senderName.ifBlank { entity.senderId },
                    message = MessageContentMapper.mapPreview(entity.message, isSos = true, id = entity.uuid),
                    status = entity.status,
                    timestamp = entity.timestamp,
                    hopCount = entity.hopCount,
                    originChannel = if (entity.hopCount > 0) "MESH_RELAY" else "LOCAL_MESH",
                    gatewayDeviceId = null,
                    relayDeviceId = null,
                    cloudSynced = entity.cloudSynced,
                    latitude = entity.latitude.takeIf { it != 0.0 || entity.longitude != 0.0 },
                    longitude = entity.longitude.takeIf { entity.latitude != 0.0 || it != 0.0 }
                )
            }
        }

        merged.values.sortedByDescending { it.timestamp }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun signInAndLoad(username: String, passwordOrToken: String) {
        val cleanSecret = passwordOrToken.trim()
        if (cleanSecret.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Enter operator token or password") }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, actionBanner = null) }
            try {
                // Allow direct JWT/operator token paste OR username/password exchange
                val trimmedUser = username.trim()
                val bearerHeader = if (cleanSecret.count { it == '.' } == 2) {
                    "Bearer $cleanSecret"
                } else {
                    try {
                        val loginResp = backendService.loginOperator(
                            AdminLoginRequest(
                                username = trimmedUser.ifBlank { "operator" },
                                password = cleanSecret
                            )
                        )
                        _uiState.update { it.copy(operatorRole = loginResp.role) }
                        "Bearer ${loginResp.token}"
                    } catch (e: retrofit2.HttpException) {
                        val code = e.code()
                        check(trimmedUser.isBlank() || trimmedUser.equals("operator", ignoreCase = true)) {
                            "Login rejected (HTTP $code)"
                        }
                        check(code != 401 && code != 403 && code != 429) {
                            "Authentication failed (HTTP $code)"
                        }
                        "Bearer $cleanSecret"
                    } catch (e: Exception) {
                        if (trimmedUser.isNotBlank() && !trimmedUser.equals("operator", ignoreCase = true)) {
                            throw e
                        }
                        "Bearer $cleanSecret"
                    }
                }
                authHeader = bearerHeader
                val resolvedRole = _uiState.value.operatorRole ?: "operator"
                val cleanUser = username.trim().ifBlank { "operator" }
                adminSessionStore?.saveSession(bearerHeader, cleanUser, resolvedRole)
                _uiState.update {
                    it.copy(
                        isAuthenticated = true,
                        hasSavedSession = adminSessionStore != null,
                        savedSessionUsername = cleanUser
                    )
                }
                refreshCloudData()
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isAuthenticated = false,
                        errorMessage = e.message ?: "Authentication failed"
                    )
                }
            }
        }
    }

    fun selectTab(tab: AdminDashboardTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun unlockSavedSession() {
        val saved = adminSessionStore?.readSession() ?: run {
            _uiState.update {
                it.copy(hasSavedSession = false, savedSessionUsername = null, errorMessage = "No saved admin session available")
            }
            return
        }
        authHeader = saved.authHeader
        _uiState.update {
            it.copy(
                isAuthenticated = true,
                operatorRole = saved.role,
                savedSessionUsername = saved.username,
                errorMessage = null,
                actionBanner = "Unlocked encrypted session for ${saved.username}"
            )
        }
        refreshCloudData()
    }

    fun onBiometricUnlockFailed(error: String) {
        _uiState.update {
            it.copy(
                isAuthenticated = false,
                errorMessage = "Biometric verification required: $error"
            )
        }
    }

    fun refreshCloudData() {
        val header = authHeader ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val health = backendService.getAdminHealth(header)
                val sosList = backendService.getSosIncidents(header)
                val responders = runCatching { backendService.getResponders(header) }.getOrDefault(emptyList())
                val devices = runCatching { backendService.listDevices(header) }.getOrDefault(emptyList())
                val users = runCatching { backendService.listAdminUsers(header) }.getOrDefault(emptyList())
                val eventFilter = _uiState.value.auditEventTypeFilter.trim().ifBlank { null }
                val logs = runCatching {
                    backendService.listAuditLogs(
                        header,
                        eventType = eventFilter,
                        limit = 50
                    )
                }.getOrDefault(emptyList())
                cloudIncidentsFlow.value = sosList
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isAuthenticated = true,
                        health = health,
                        responders = responders,
                        devices = devices,
                        users = users,
                        auditLogs = logs,
                        errorMessage = null
                    )
                }
            } catch (e: Exception) {
                if (handleAuthFailureIfExpired(e)) return@launch
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "Cloud sync error: ${e.message ?: "unreachable"}"
                    )
                }
            }
        }
    }

    fun updateDeviceStatus(deviceId: String, targetStatus: String) {
        val header = authHeader ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, actionBanner = null) }
            try {
                val updated = backendService.updateDeviceStatus(
                    deviceId = deviceId,
                    req = DeviceStatusUpdateRequestDto(status = targetStatus),
                    authHeader = header
                )
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        devices = it.devices.map { d -> if (d.deviceId == deviceId) updated else d },
                        actionBanner = "Device $deviceId set to ${updated.status}"
                    )
                }
                refreshCloudData()
            } catch (e: Exception) {
                if (handleAuthFailureIfExpired(e)) return@launch
                _uiState.update { it.copy(isLoading = false, errorMessage = "Device update failed: ${e.message}") }
            }
        }
    }

    fun createUser(username: String, email: String?, password: String, role: String) {
        val cleanUser = username.trim()
        if (cleanUser.length < 3 || password.length < 6) {
            _uiState.update { it.copy(errorMessage = "Username >= 3 chars and password >= 6 chars required.") }
            return
        }
        val header = authHeader ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, actionBanner = null) }
            try {
                val created = backendService.createAdminUser(
                    req = AdminUserCreateRequestDto(
                        username = cleanUser,
                        email = email?.trim()?.ifBlank { null },
                        password = password,
                        role = role
                    ),
                    authHeader = header
                )
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        users = listOf(created) + it.users,
                        actionBanner = "Created ${created.role} account '${created.username}'"
                    )
                }
                refreshCloudData()
            } catch (e: Exception) {
                if (handleAuthFailureIfExpired(e)) return@launch
                _uiState.update { it.copy(isLoading = false, errorMessage = "Create user failed: ${e.message}") }
            }
        }
    }

    fun updateUser(userId: Int, role: String? = null, isActive: Boolean? = null) {
        val header = authHeader ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, actionBanner = null) }
            try {
                val updated = backendService.updateAdminUser(
                    userId = userId,
                    req = AdminUserUpdateRequestDto(role = role, isActive = isActive),
                    authHeader = header
                )
                _uiState.update {
                    val activeLabel = if (updated.isActive) "active" else "suspended"
                    it.copy(
                        isLoading = false,
                        users = it.users.map { u -> if (u.id == userId) updated else u },
                        actionBanner = "Updated '${updated.username}' (${updated.role}, $activeLabel)"
                    )
                }
                refreshCloudData()
            } catch (e: Exception) {
                if (handleAuthFailureIfExpired(e)) return@launch
                _uiState.update { it.copy(isLoading = false, errorMessage = "Update user failed: ${e.message}") }
            }
        }
    }

    fun loadAuditLogs(eventTypeFilter: String = _uiState.value.auditEventTypeFilter) {
        _uiState.update { it.copy(auditEventTypeFilter = eventTypeFilter) }
        val header = authHeader ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val cleanFilter = eventTypeFilter.trim().ifBlank { null }
                val logs = backendService.listAuditLogs(header, eventType = cleanFilter, limit = 50)
                _uiState.update { it.copy(isLoading = false, auditLogs = logs) }
            } catch (e: Exception) {
                if (handleAuthFailureIfExpired(e)) return@launch
                _uiState.update { it.copy(isLoading = false, errorMessage = "Audit query failed: ${e.message}") }
            }
        }
    }

    fun toggleStatusChain(incidentId: String) {
        val current = _uiState.value.selectedChainIncidentId
        if (current == incidentId) {
            _uiState.update { it.copy(selectedChainIncidentId = null) }
            return
        }
        _uiState.update { it.copy(selectedChainIncidentId = incidentId) }

        val header = authHeader
        if (header == null) {
            // Derive local offline chain preview from local Room packet
            val local = incidents.value.find { it.uuid == incidentId } ?: return
            val acked = local.status in setOf("ACKNOWLEDGED", "DELIVERED")
            _uiState.update {
                it.copy(
                    statusChains = it.statusChains + (
                        incidentId to IncidentStatusChainDto(
                            incidentId = incidentId,
                            status = local.status,
                            steps = listOf(
                                StatusChainStepDto("SENT", "Sent", completed = true, timestamp = local.timestamp),
                                StatusChainStepDto(
                                    key = "MESH_ACK",
                                    label = "Mesh ACK",
                                    completed = acked,
                                    timestamp = if (acked) local.timestamp else null
                                ),
                                StatusChainStepDto("CLOUD_RECEIVED", "Cloud Received", completed = local.cloudSynced),
                                StatusChainStepDto("DISPATCHED", "Dispatched", completed = false),
                                StatusChainStepDto("RESPONDER_ACKNOWLEDGED", "Responder ACK", completed = false),
                                StatusChainStepDto("RESOLVED", "Resolved", completed = false)
                            )
                        )
                        )
                )
            }
            return
        }

        viewModelScope.launch {
            try {
                val chain = backendService.getIncidentStatusChain(incidentId, header)
                _uiState.update {
                    it.copy(statusChains = it.statusChains + (incidentId to chain))
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = "Failed to load status chain: ${e.message}") }
            }
        }
    }

    fun assignResponder(incidentId: String, responderId: String) {
        val header = authHeader ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, actionBanner = null) }
            try {
                backendService.assignResponder(
                    incidentId = incidentId,
                    req = DispatchAssignmentRequest(responderId = responderId),
                    authHeader = header
                )
                _uiState.update { it.copy(actionBanner = "Responder assigned to incident ${incidentId.take(8)}") }
                refreshCloudData()
                val updatedChain = runCatching { backendService.getIncidentStatusChain(incidentId, header) }.getOrNull()
                if (updatedChain != null) {
                    _uiState.update { it.copy(statusChains = it.statusChains + (incidentId to updatedChain)) }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isLoading = false, errorMessage = "Dispatch failed: ${e.message}")
                }
            }
        }
    }

    fun escalateIncident(incidentId: String) {
        val header = authHeader ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, actionBanner = null) }
            try {
                val resp = backendService.escalateIncident(
                    incidentId = incidentId,
                    req = EscalateRequest(reason = "Escalated from Android Command Console"),
                    authHeader = header
                )
                _uiState.update {
                    it.copy(actionBanner = "Escalated to P${resp.priority ?: 1}")
                }
                refreshCloudData()
            } catch (e: Exception) {
                if (handleAuthFailureIfExpired(e)) return@launch
                _uiState.update {
                    it.copy(isLoading = false, errorMessage = "Escalation failed: ${e.message}")
                }
            }
        }
    }

    fun reassignResponder(incidentId: String, responderId: String, reason: String = "Reassigned from Android Command Console") {
        val header = authHeader ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, actionBanner = null) }
            try {
                backendService.reassignIncident(
                    incidentId = incidentId,
                    req = ReassignRequest(responderId = responderId, reason = reason),
                    authHeader = header
                )
                _uiState.update { it.copy(actionBanner = "Responder reassigned for ${incidentId.take(8)}") }
                refreshCloudData()
            } catch (e: Exception) {
                if (handleAuthFailureIfExpired(e)) return@launch
                _uiState.update {
                    it.copy(isLoading = false, errorMessage = "Reassign failed: ${e.message}")
                }
            }
        }
    }

    fun closeIncident(incidentId: String, notes: String, targetStatus: String = "CLOSED") {
        val cleanNotes = notes.trim()
        if (cleanNotes.length < 2) {
            _uiState.update { it.copy(errorMessage = "Resolution notes (at least 2 characters) are required to close an incident.") }
            return
        }
        val header = authHeader ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, actionBanner = null) }
            try {
                val resp = backendService.closeIncident(
                    incidentId = incidentId,
                    req = CloseIncidentRequest(notes = cleanNotes, targetStatus = targetStatus),
                    authHeader = header
                )
                _uiState.update { it.copy(actionBanner = "Incident ${incidentId.take(8)} marked ${resp.status}") }
                refreshCloudData()
            } catch (e: Exception) {
                if (handleAuthFailureIfExpired(e)) return@launch
                _uiState.update {
                    it.copy(isLoading = false, errorMessage = "Close failed: ${e.message}")
                }
            }
        }
    }

    private fun handleAuthFailureIfExpired(e: Exception): Boolean {
        if (e is HttpException && (e.code() == 401 || e.code() == 403)) {
            authHeader = null
            adminSessionStore?.clear()
            cloudIncidentsFlow.value = emptyList()
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isAuthenticated = false,
                    hasSavedSession = false,
                    savedSessionUsername = null,
                    operatorRole = null,
                    errorMessage = "Session expired or unauthorized (${e.code()}) — sign in again."
                )
            }
            return true
        }
        return false
    }

    fun signOut() {
        authHeader = null
        adminSessionStore?.clear()
        cloudIncidentsFlow.value = emptyList()
        _uiState.value = AdminDashboardUiState()
    }
}
