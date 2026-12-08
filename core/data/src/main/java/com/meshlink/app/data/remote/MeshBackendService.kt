package com.meshlink.app.data.remote

import com.meshlink.app.data.local.entity.LocationEventEntity
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

interface MeshBackendService {

    @GET("health")
    suspend fun checkHealth(): HealthResponseDto

    @GET("health/ready")
    suspend fun checkReadiness(): Response<HealthReadyResponseDto>

    @POST("api/v1/sync/sos")
    suspend fun syncSos(
        @Body packets: List<SosSyncPacketDto>,
        @Header("X-Device-Id") deviceId: String? = null,
        @Header("X-Organization-Id") organizationId: String? = null,
        @Header("X-Ack-Assignment-Ids") ackAssignmentIds: String? = null,
        @Header("X-Gateway-Key") gatewayKey: String? = null
    ): SosSyncResponseDto

    @POST("api/v1/sync/nodes")
    suspend fun syncNodes(
        @Body nodes: List<NodeSyncStatusDto>,
        @Header("X-Gateway-Key") gatewayKey: String? = null
    ): NodeSyncResponseDto

    @POST("api/v1/sync/location")
    suspend fun uploadLocationEvents(
        @Body events: List<LocationEventEntity>,
        @Header("X-Gateway-Key") gatewayKey: String? = null
    ): SyncResponse

    @GET("api/v1/sync/location")
    suspend fun fetchNewLocationEvents(
        @Query("sinceTimestamp") timestamp: Long,
        @Header("X-Gateway-Key") gatewayKey: String? = null
    ): List<LocationEventEntity>

    @POST("api/v1/sync/assignments/{assignment_id}/status")
    suspend fun updateAssignmentStatus(
        @Path("assignment_id") assignmentId: String,
        @Body req: AssignmentStatusUpdateRequest,
        @Header("X-Device-Id") deviceId: String? = null,
        @Header("X-Organization-Id") organizationId: String? = null,
        @Header("X-Gateway-Key") gatewayKey: String? = null
    ): AssignmentStatusUpdateResponse

    @POST("api/v1/auth/login")
    suspend fun loginOperator(@Body req: AdminLoginRequest): AdminLoginResponse

    @GET("api/v1/admin/health")
    suspend fun getAdminHealth(@Header("Authorization") authHeader: String): AdminHealthDto

    @GET("api/v1/devices")
    suspend fun listDevices(@Header("Authorization") authHeader: String): List<DeviceSummaryDto>

    @PATCH("api/v1/devices/{device_id}/status")
    suspend fun updateDeviceStatus(
        @Path("device_id") deviceId: String,
        @Body req: DeviceStatusUpdateRequestDto,
        @Header("Authorization") authHeader: String
    ): DeviceSummaryDto

    @GET("api/v1/admin/users")
    suspend fun listAdminUsers(@Header("Authorization") authHeader: String): List<AdminUserDto>

    @POST("api/v1/admin/users")
    suspend fun createAdminUser(
        @Body req: AdminUserCreateRequestDto,
        @Header("Authorization") authHeader: String
    ): AdminUserDto

    @PATCH("api/v1/admin/users/{user_id}")
    suspend fun updateAdminUser(
        @Path("user_id") userId: Int,
        @Body req: AdminUserUpdateRequestDto,
        @Header("Authorization") authHeader: String
    ): AdminUserDto

    @GET("api/v1/admin/audit-logs")
    suspend fun listAuditLogs(
        @Header("Authorization") authHeader: String,
        @Query("event_type") eventType: String? = null,
        @Query("actor_id") actorId: String? = null,
        @Query("limit") limit: Int = 50
    ): List<AuditLogDto>

    @GET("api/sos")
    suspend fun getSosIncidents(@Header("Authorization") authHeader: String): List<SosSyncPacketDto>

    @GET("api/v1/responders")
    suspend fun getResponders(@Header("Authorization") authHeader: String): List<ResponderDto>

    @GET("api/v1/admin/incidents/{incident_id}/status-chain")
    suspend fun getIncidentStatusChain(
        @Path("incident_id") incidentId: String,
        @Header("Authorization") authHeader: String
    ): IncidentStatusChainDto

    @POST("api/v1/incidents/{incident_id}/assignments")
    suspend fun assignResponder(
        @Path("incident_id") incidentId: String,
        @Body req: DispatchAssignmentRequest,
        @Header("Authorization") authHeader: String
    ): DispatchAssignmentResponse

    @POST("api/v1/incidents/{incident_id}/escalate")
    suspend fun escalateIncident(
        @Path("incident_id") incidentId: String,
        @Body req: EscalateRequest,
        @Header("Authorization") authHeader: String
    ): AdminActionResponse

    @POST("api/v1/incidents/{incident_id}/reassign")
    suspend fun reassignIncident(
        @Path("incident_id") incidentId: String,
        @Body req: ReassignRequest,
        @Header("Authorization") authHeader: String
    ): DispatchAssignmentResponse

    @POST("api/v1/incidents/{incident_id}/close")
    suspend fun closeIncident(
        @Path("incident_id") incidentId: String,
        @Body req: CloseIncidentRequest,
        @Header("Authorization") authHeader: String
    ): AdminActionResponse

    @POST("api/v1/maps/regions")
    suspend fun requestMapRegion(
        @Body req: MapRegionRequestDto,
        @Header("X-Gateway-Key") gatewayKey: String? = null,
        @Header("X-Device-Id") deviceId: String? = null
    ): Response<MapRegionResponseDto>

    @GET("api/v1/maps/regions/{region_id}")
    suspend fun getMapRegionStatus(
        @Path("region_id") regionId: String,
        @Header("X-Gateway-Key") gatewayKey: String? = null,
        @Header("X-Device-Id") deviceId: String? = null
    ): MapRegionResponseDto

    @GET("api/v1/maps/health")
    suspend fun getMapsHealth(
        @Header("X-Gateway-Key") gatewayKey: String? = null
    ): MapsHealthDto
}

data class HealthResponseDto(
    val status: String = "unknown",
    val version: String? = null,
    val environment: String? = null,
    val database_connected: Boolean = false,
    val migration_head: String? = null,
    val timestamp: Long? = null,
    val service: String? = null
)

data class HealthReadyResponseDto(
    val status: String = "unknown",
    val database: String? = null,
    val outbox_lag: Int? = null
)

data class SosSyncPacketDto(
    val uuid: String,
    val senderId: String,
    val senderName: String,
    val emergencyType: String,
    val severity: Int,
    val latitude: Double?,
    val longitude: Double?,
    val gpsFixAvailable: Boolean,
    val message: String,
    val timestamp: Long,
    val status: String,
    val hopCount: Int,
    val originChannel: String? = null,
    val gatewayDeviceId: String? = null,
    val relayDeviceId: String? = null,
    val meshAckAt: Long? = null
)

data class SosSyncReceiptDto(
    val uuid: String,
    val status: String = "ACKNOWLEDGED",
    val synced: Boolean = true,
    val incident_status: String? = null,
    val responder_ack_at: Long? = null
)

data class SosAckUpdateDto(
    val uuid: String,
    val incident_status: String = "DISPATCHED",
    val responder_status: String? = null,
    val responder_ack_at: Long? = null
)

data class SosDownlinkAssignmentDto(
    val id: String? = null,
    val assignment_id: String? = null,
    val incident_id: String? = null,
    val responder_id: String? = null,
    val status: String? = null,
    val role: String? = null,
    val notes: String? = null,
    val description: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val severity: Int = 5,
    val priority: Int = 3,
    val offered_at: Long = 0L
)

data class SosSyncResponseDto(
    val status: String = "success",
    val synced_count: Int = 0,
    val receipts: List<SosSyncReceiptDto> = emptyList(),
    val downlinks: List<SosDownlinkAssignmentDto> = emptyList(),
    val sos_acks: List<SosAckUpdateDto> = emptyList()
)

data class SyncResponse(
    val success: Boolean,
    val uploadedCount: Int
)

data class AssignmentStatusUpdateRequest(
    val status: String,
    val device_id: String? = null
)

data class AssignmentStatusUpdateResponse(
    val status: String,
    val assignment_id: String,
    val assignment_status: String,
    val responder_availability: String? = null
)

data class AdminLoginRequest(
    val username: String,
    val password: String
)

data class AdminLoginResponse(
    val token: String,
    val role: String,
    val username: String
)

data class AdminDeviceHealthDto(
    val device_id: String,
    val role: String = "field_node",
    val status: String = "ACTIVE",
    val last_seen_at: Long? = null,
    val battery_level: Int? = null
)

data class AdminLastErrorDto(
    val source: String = "",
    val message: String = "",
    val timestamp: Long = 0L
)

data class AdminHealthDto(
    val backend_status: String = "unknown",
    val database_status: String = "unknown",
    val websocket_subscribers: Int = 0,
    val outbox_queue_size: Int = 0,
    val devices: List<AdminDeviceHealthDto> = emptyList(),
    val last_error: AdminLastErrorDto? = null,
    val server_time: Long = 0L
)

data class ResponderDto(
    val id: String,
    val callsign: String,
    val responder_type: String = "SAR",
    val availability: String = "AVAILABLE"
)

data class StatusChainStepDto(
    val key: String,
    val label: String,
    val completed: Boolean = false,
    val timestamp: Long? = null
)

data class IncidentProvenanceDto(
    val origin_channel: String = "DIRECT_CLOUD",
    val hop_count: Int = 0,
    val gateway_device_id: String? = null,
    val relay_device_id: String? = null
)

data class IncidentStatusChainDto(
    val incident_id: String,
    val status: String = "REPORTED",
    val priority: Int = 3,
    val provenance: IncidentProvenanceDto = IncidentProvenanceDto(),
    val steps: List<StatusChainStepDto> = emptyList()
)

data class DispatchAssignmentRequest(
    val responder_id: String,
    val team_id: String? = null
)

data class DispatchAssignmentResponse(
    val id: String,
    val incident_id: String,
    val responder_id: String,
    val status: String
)

data class EscalateRequest(
    val reason: String? = null
)

data class ReassignRequest(
    val responder_id: String,
    val team_id: String? = null,
    val reason: String? = null
)

data class CloseIncidentRequest(
    val notes: String,
    val target_status: String = "CLOSED"
)

data class AdminActionResponse(
    val id: String,
    val status: String,
    val priority: Int? = null
)

data class MapRegionRequestDto(
    val cell: String,
    val radius_km: Int
)

data class MapRegionResponseDto(
    val region_id: String,
    val cell: String,
    val radius_km: Int,
    val status: String,
    val bbox: List<Double> = emptyList(),
    val size_bytes: Long = 0L,
    val sha256: String? = null,
    val data_version: String = "india-v1",
    val updated_at: Long = 0L,
    val expires_at: Long? = null,
    val error_message: String? = null
)

data class MapsHealthDto(
    val country: String = "india",
    val data_version: String = "india-v1",
    val queued: Int = 0,
    val building: Int = 0,
    val ready: Int = 0,
    val failed: Int = 0,
    val cache_used_bytes: Long = 0L,
    val cache_max_bytes: Long = 0L
)

data class NodeSyncStatusDto(
    val deviceId: String,
    val displayName: String,
    val role: String,
    val batteryLevel: Int,
    val needsHelp: Boolean,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val timestamp: Long
)

data class NodeSyncResponseDto(
    val status: String = "success",
    val synced_count: Int = 0
)

data class DeviceSummaryDto(
    val id: String = "",
    val device_id: String,
    val role: String = "field_node",
    val status: String = "ACTIVE",
    val organization_id: String = "org-default",
    val last_seen_at: Long? = null,
    val created_at: Long = 0L
)

data class DeviceStatusUpdateRequestDto(
    val status: String
)

data class AdminUserDto(
    val id: Int,
    val username: String,
    val email: String? = null,
    val role: String,
    val status: String = "active",
    val organization_id: String = "org-default",
    val is_active: Boolean = true,
    val last_login: Long? = null,
    val created_at: Long = 0L
)

data class AdminUserCreateRequestDto(
    val username: String,
    val email: String? = null,
    val password: String,
    val role: String
)

data class AdminUserUpdateRequestDto(
    val role: String? = null,
    val is_active: Boolean? = null
)

data class AuditLogDto(
    val id: Int,
    val event_type: String,
    val actor_id: String? = null,
    val organization_id: String = "org-default",
    val target_type: String? = null,
    val target_id: String? = null,
    val details: Map<String, Any?> = emptyMap(),
    val created_at: Long = 0L
)
