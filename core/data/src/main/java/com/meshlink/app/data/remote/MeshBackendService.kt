package com.meshlink.app.data.remote

import com.google.gson.annotations.SerializedName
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

    @GET("api/v1/app/version")
    suspend fun getAppVersion(): AppVersionDto

    @POST("api/v1/sync/sos")
    suspend fun syncSos(
        @Body packets: List<SosSyncPacketDto>,
        @Header("X-Device-Id") deviceId: String? = null,
        @Header("X-Organization-Id") organizationId: String? = null,
        @Header("X-Ack-Assignment-Ids") ackAssignmentIds: String? = null,
        @Header("X-Gateway-Key") gatewayKey: String? = null
    ): SosSyncResponseDto

    @POST("api/v1/sync/nodes")
    suspend fun syncNodes(@Body nodes: List<NodeSyncStatusDto>, @Header("X-Gateway-Key") gatewayKey: String? = null): NodeSyncResponseDto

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
    suspend fun createAdminUser(@Body req: AdminUserCreateRequestDto, @Header("Authorization") authHeader: String): AdminUserDto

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
    suspend fun getMapsHealth(@Header("X-Gateway-Key") gatewayKey: String? = null): MapsHealthDto
}

data class HealthResponseDto(
    val status: String = "unknown",
    val version: String? = null,
    val environment: String? = null,
    @SerializedName("database_connected")
    val databaseConnected: Boolean = false,
    @SerializedName("migration_head")
    val migrationHead: String? = null,
    val timestamp: Long? = null,
    val service: String? = null
)

data class HealthReadyResponseDto(
    val status: String = "unknown",
    val database: String? = null,
    @SerializedName("outbox_lag")
    val outboxLag: Int? = null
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
    @SerializedName("incident_status")
    val incidentStatus: String? = null,
    @SerializedName("responder_ack_at")
    val responderAckAt: Long? = null
)

data class SosAckUpdateDto(
    val uuid: String,
    @SerializedName("incident_status")
    val incidentStatus: String = "DISPATCHED",
    @SerializedName("responder_status")
    val responderStatus: String? = null,
    @SerializedName("responder_ack_at")
    val responderAckAt: Long? = null
)

data class SosDownlinkAssignmentDto(
    val id: String? = null,
    @SerializedName("assignment_id")
    val assignmentId: String? = null,
    @SerializedName("incident_id")
    val incidentId: String? = null,
    @SerializedName("responder_id")
    val responderId: String? = null,
    val status: String? = null,
    val role: String? = null,
    val notes: String? = null,
    val description: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val severity: Int = 5,
    val priority: Int = 3,
    @SerializedName("offered_at")
    val offeredAt: Long = 0L
)

data class SosSyncResponseDto(
    val status: String = "success",
    @SerializedName("synced_count")
    val syncedCount: Int = 0,
    val receipts: List<SosSyncReceiptDto> = emptyList(),
    val downlinks: List<SosDownlinkAssignmentDto> = emptyList(),
    @SerializedName("sos_acks")
    val sosAcks: List<SosAckUpdateDto> = emptyList()
)

data class SyncResponse(
    val success: Boolean,
    val uploadedCount: Int
)

data class AssignmentStatusUpdateRequest(
    val status: String,
    @SerializedName("device_id")
    val deviceId: String? = null
)

data class AssignmentStatusUpdateResponse(
    val status: String,
    @SerializedName("assignment_id")
    val assignmentId: String,
    @SerializedName("assignment_status")
    val assignmentStatus: String,
    @SerializedName("responder_availability")
    val responderAvailability: String? = null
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
    @SerializedName("device_id")
    val deviceId: String,
    val role: String = "field_node",
    val status: String = "ACTIVE",
    @SerializedName("last_seen_at")
    val lastSeenAt: Long? = null,
    @SerializedName("battery_level")
    val batteryLevel: Int? = null
)

data class AdminLastErrorDto(
    val source: String = "",
    val message: String = "",
    val timestamp: Long = 0L
)

data class AdminHealthDto(
    @SerializedName("backend_status")
    val backendStatus: String = "unknown",
    @SerializedName("database_status")
    val databaseStatus: String = "unknown",
    @SerializedName("websocket_subscribers")
    val websocketSubscribers: Int = 0,
    @SerializedName("outbox_queue_size")
    val outboxQueueSize: Int = 0,
    val devices: List<AdminDeviceHealthDto> = emptyList(),
    @SerializedName("last_error")
    val lastError: AdminLastErrorDto? = null,
    @SerializedName("server_time")
    val serverTime: Long = 0L
)

data class ResponderDto(
    val id: String,
    val callsign: String,
    @SerializedName("responder_type")
    val responderType: String = "SAR",
    val availability: String = "AVAILABLE"
)

data class StatusChainStepDto(
    val key: String,
    val label: String,
    val completed: Boolean = false,
    val timestamp: Long? = null
)

data class IncidentProvenanceDto(
    @SerializedName("origin_channel")
    val originChannel: String = "DIRECT_CLOUD",
    @SerializedName("hop_count")
    val hopCount: Int = 0,
    @SerializedName("gateway_device_id")
    val gatewayDeviceId: String? = null,
    @SerializedName("relay_device_id")
    val relayDeviceId: String? = null
)

data class IncidentStatusChainDto(
    @SerializedName("incident_id")
    val incidentId: String,
    val status: String = "REPORTED",
    val priority: Int = 3,
    val provenance: IncidentProvenanceDto = IncidentProvenanceDto(),
    val steps: List<StatusChainStepDto> = emptyList()
)

data class DispatchAssignmentRequest(
    @SerializedName("responder_id")
    val responderId: String,
    @SerializedName("team_id")
    val teamId: String? = null
)

data class DispatchAssignmentResponse(
    val id: String,
    @SerializedName("incident_id")
    val incidentId: String,
    @SerializedName("responder_id")
    val responderId: String,
    val status: String
)

data class EscalateRequest(
    val reason: String? = null
)

data class ReassignRequest(
    @SerializedName("responder_id")
    val responderId: String,
    @SerializedName("team_id")
    val teamId: String? = null,
    val reason: String? = null
)

data class CloseIncidentRequest(
    val notes: String,
    @SerializedName("target_status")
    val targetStatus: String = "CLOSED"
)

data class AdminActionResponse(
    val id: String,
    val status: String,
    val priority: Int? = null
)

data class MapRegionRequestDto(
    val cell: String,
    @SerializedName("radius_km")
    val radiusKm: Int
)

data class MapRegionResponseDto(
    @SerializedName("region_id")
    val regionId: String,
    val cell: String,
    @SerializedName("radius_km")
    val radiusKm: Int,
    val status: String,
    val bbox: List<Double> = emptyList(),
    @SerializedName("size_bytes")
    val sizeBytes: Long = 0L,
    val sha256: String? = null,
    @SerializedName("data_version")
    val dataVersion: String = "india-v1",
    @SerializedName("updated_at")
    val updatedAt: Long = 0L,
    @SerializedName("expires_at")
    val expiresAt: Long? = null,
    @SerializedName("error_message")
    val errorMessage: String? = null
)

data class MapsHealthDto(
    val country: String = "india",
    @SerializedName("data_version")
    val dataVersion: String = "india-v1",
    val queued: Int = 0,
    val building: Int = 0,
    val ready: Int = 0,
    val failed: Int = 0,
    @SerializedName("cache_used_bytes")
    val cacheUsedBytes: Long = 0L,
    @SerializedName("cache_max_bytes")
    val cacheMaxBytes: Long = 0L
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
    @SerializedName("synced_count")
    val syncedCount: Int = 0
)

data class DeviceSummaryDto(
    val id: String = "",
    @SerializedName("device_id")
    val deviceId: String,
    val role: String = "field_node",
    val status: String = "ACTIVE",
    @SerializedName("organization_id")
    val organizationId: String = "org-default",
    @SerializedName("last_seen_at")
    val lastSeenAt: Long? = null,
    @SerializedName("created_at")
    val createdAt: Long = 0L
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
    @SerializedName("organization_id")
    val organizationId: String = "org-default",
    @SerializedName("is_active")
    val isActive: Boolean = true,
    @SerializedName("last_login")
    val lastLogin: Long? = null,
    @SerializedName("created_at")
    val createdAt: Long = 0L
)

data class AdminUserCreateRequestDto(
    val username: String,
    val email: String? = null,
    val password: String,
    val role: String
)

data class AdminUserUpdateRequestDto(
    val role: String? = null,
    @SerializedName("is_active")
    val isActive: Boolean? = null
)

data class AuditLogDto(
    val id: Int,
    @SerializedName("event_type")
    val eventType: String,
    @SerializedName("actor_id")
    val actorId: String? = null,
    @SerializedName("organization_id")
    val organizationId: String = "org-default",
    @SerializedName("target_type")
    val targetType: String? = null,
    @SerializedName("target_id")
    val targetId: String? = null,
    val details: Map<String, Any?> = emptyMap(),
    @SerializedName("created_at")
    val createdAt: Long = 0L
)

data class AppVersionDto(
    @SerializedName("latest_version_code")
    val latestVersionCode: Int,
    @SerializedName("latest_version_name")
    val latestVersionName: String,
    @SerializedName("min_supported_version_code")
    val minSupportedVersionCode: Int,
    @SerializedName("update_url")
    val updateUrl: String? = null,
    @SerializedName("release_notes")
    val releaseNotes: String = ""
)
