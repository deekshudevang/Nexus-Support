package com.meshlink.app.sync

import android.content.Context
import android.provider.Settings
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import com.meshlink.app.crypto.identity.KeyProvider
import com.meshlink.app.data.local.dao.AssignmentDao
import com.meshlink.app.data.local.dao.DeviceDao
import com.meshlink.app.data.local.dao.SosPacketDao
import com.meshlink.app.data.local.entity.AssignmentEntity
import com.meshlink.app.data.remote.AssignmentStatusUpdateRequest
import com.meshlink.app.data.remote.MeshBackendService
import com.meshlink.app.data.remote.NodeSyncStatusDto
import com.meshlink.app.data.remote.SosSyncPacketDto
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.domain.repository.UserProfileManager
import com.meshlink.app.mesh.battery.BatteryMonitor
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import timber.log.Timber

/**
 * WorkManager worker responsible for syncing locally buffered SOS packets,
 * pending assignment status updates, and server-to-device downlinks via unified Retrofit/OkHttp.
 */
@HiltWorker
class GatewaySyncWorker private constructor(
    context: Context,
    params: WorkerParameters,
    private val sosDao: SosPacketDao,
    private val assignmentDao: AssignmentDao,
    private val backendService: MeshBackendService,
    private val settingsRepository: SettingsRepository,
    private val keyProvider: KeyProvider,
    private val nearbyRepository: NearbyRepository?,
    private val deviceDao: DeviceDao?,
    private val userProfileManager: UserProfileManager?,
    private val batteryMonitor: BatteryMonitor?,
    @Suppress("UNUSED_PARAMETER") unused: Unit
) : CoroutineWorker(context, params) {

    @AssistedInject
    constructor(
        @Assisted context: Context,
        @Assisted params: WorkerParameters,
        sosDao: SosPacketDao,
        assignmentDao: AssignmentDao,
        backendService: MeshBackendService,
        settingsRepository: SettingsRepository,
        keyProvider: KeyProvider,
        nearbyRepository: NearbyRepository,
        deviceDao: DeviceDao,
        userProfileManager: UserProfileManager,
        batteryMonitor: BatteryMonitor
    ) : this(
        context,
        params,
        sosDao,
        assignmentDao,
        backendService,
        settingsRepository,
        keyProvider,
        nearbyRepository,
        deviceDao,
        userProfileManager,
        batteryMonitor,
        Unit
    )

    @androidx.annotation.VisibleForTesting
    constructor(
        context: Context,
        params: WorkerParameters,
        sosDao: SosPacketDao,
        assignmentDao: AssignmentDao,
        backendService: MeshBackendService,
        settingsRepository: SettingsRepository,
        keyProvider: KeyProvider
    ) : this(
        context,
        params,
        sosDao,
        assignmentDao,
        backendService,
        settingsRepository,
        keyProvider,
        null,
        null,
        null,
        null,
        Unit
    )

    companion object {
        const val KEY_GATEWAY_URL = "gateway_url"
        const val KEY_GATEWAY_KEY = "gateway_key"
        const val KEY_PULL_DOWNLINKS = "pull_downlinks"
        const val KEY_SYNC_NODES = "sync_nodes"
        const val KEY_DEVICE_ID = "device_id"
        const val WORK_NAME_IMMEDIATE = "sos_gateway_sync"
        const val WORK_NAME_NODES_SYNC = "gateway_nodes_sync"
        const val WORK_NAME_PERIODIC = "gateway_periodic_sync"

        fun buildWorkRequest(
            gatewayUrl: String? = null,
            gatewayKey: String? = null,
            pullDownlinks: Boolean = false,
            syncNodes: Boolean = false,
            deviceId: String? = null
        ): OneTimeWorkRequest {
            val dataBuilder = Data.Builder()
            if (!gatewayUrl.isNullOrBlank()) {
                dataBuilder.putString(KEY_GATEWAY_URL, gatewayUrl)
            }
            if (!gatewayKey.isNullOrBlank()) {
                dataBuilder.putString(KEY_GATEWAY_KEY, gatewayKey)
            }
            if (pullDownlinks) {
                dataBuilder.putBoolean(KEY_PULL_DOWNLINKS, true)
            }
            if (syncNodes) {
                dataBuilder.putBoolean(KEY_SYNC_NODES, true)
            }
            if (!deviceId.isNullOrBlank()) {
                dataBuilder.putString(KEY_DEVICE_ID, deviceId)
            }

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            return OneTimeWorkRequestBuilder<GatewaySyncWorker>()
                .setConstraints(constraints)
                .setInputData(dataBuilder.build())
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    15_000L,
                    TimeUnit.MILLISECONDS
                )
                .build()
        }

        fun buildPeriodicWorkRequest(): PeriodicWorkRequest {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val periodicData = Data.Builder()
                .putBoolean(KEY_PULL_DOWNLINKS, true)
                .build()
            return PeriodicWorkRequestBuilder<GatewaySyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .setInputData(periodicData)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    30_000L,
                    TimeUnit.MILLISECONDS
                )
                .build()
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val inputUrl = inputData.getString(KEY_GATEWAY_URL)?.trim()?.takeIf { it.isNotBlank() }
        val inputKey = inputData.getString(KEY_GATEWAY_KEY)?.trim()?.takeIf { it.isNotBlank() }

        if (inputUrl != null) {
            try {
                // Allow explicit WorkRequest URL override without touching scheme normalization on full sync endpoint URLs
                val rootUrl = inputUrl.substringBefore("api/").ifBlank { inputUrl }
                settingsRepository.setBackendBaseUrl(rootUrl)
            } catch (e: Exception) {
                val msg = "Invalid backend URL override: ${e.message}"
                Timber.e(e, "GatewaySyncWorker: $msg")
                settingsRepository.recordSyncResult(now, success = false, error = msg)
                return@withContext Result.failure()
            }
        }

        val effectiveKey = inputKey ?: settingsRepository.getEffectiveGatewayKey()
        val effectiveBase = settingsRepository.getEffectiveBackendBaseUrl()
        if (effectiveBase.contains(".invalid", ignoreCase = true)) {
            val msg = "Backend Base URL is not configured; set MESHLINK_PROD_URL or configure in Settings."
            Timber.e("GatewaySyncWorker: $msg")
            settingsRepository.recordSyncResult(now, success = false, error = msg)
            return@withContext Result.failure()
        }
        val hasEcdsaIdentity = keyProvider.deviceId.isNotBlank()
        if (effectiveKey.isBlank() && !hasEcdsaIdentity) {
            val msg = "Gateway API Key and ECDSA device identity are both unconfigured; cannot authenticate sync."
            Timber.e("GatewaySyncWorker: $msg")
            settingsRepository.recordSyncResult(now, success = false, error = msg)
            return@withContext Result.failure()
        }
        Timber.i("GatewaySyncWorker started: syncing against $effectiveBase")

        try {
            // 1. Sync any unsynced local assignment status updates
            val unsyncedAssignments = assignmentDao.getUnsyncedAssignments()
            for (asgn in unsyncedAssignments) {
                val resp = backendService.updateAssignmentStatus(
                    assignmentId = asgn.id,
                    req = AssignmentStatusUpdateRequest(
                        status = asgn.status,
                        deviceId = asgn.responderId.takeIf { it.isNotBlank() }
                    ),
                    deviceId = asgn.responderId.takeIf { it.isNotBlank() },
                    gatewayKey = effectiveKey.takeIf { it.isNotBlank() }
                )
                if (resp.status == "success" || resp.assignmentStatus == asgn.status) {
                    assignmentDao.markSynced(asgn.id)
                    Timber.i("GatewaySyncWorker: Synced status ${asgn.status} for assignment ${asgn.id}")
                }
            }

            // 2. Gather SOS packets not yet confirmed by the cloud gateway (peer-ACKed SOS still syncs!)
            val allPackets = sosDao.getAllPacketsBlocking()
            val packetsToSync = allPackets.filter {
                !it.cloudSynced &&
                    it.status != "DELIVERED" &&
                    it.status != "CANCELLED" &&
                    it.status != "EXPIRED"
            }

            // 2b. Report local gateway node & connected mesh peers to backend node telemetry & admin device registry
            val pullDownlinks = inputData.getBoolean(KEY_PULL_DOWNLINKS, false)
            val syncNodesRequested = inputData.getBoolean(KEY_SYNC_NODES, false)
            if (nearbyRepository != null) {
                val nowSec = now / 1000L
                val selfDeviceId = keyProvider.deviceId.takeIf { it.isNotBlank() }
                    ?: runCatching {
                        Settings.Secure.getString(applicationContext.contentResolver, Settings.Secure.ANDROID_ID)
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                val connectedPeerIds = nearbyRepository.getConnectedPeers().values.distinct()
                val nodesPayload = mutableListOf<NodeSyncStatusDto>()

                if (!selfDeviceId.isNullOrBlank()) {
                    val selfSos = packetsToSync.any { it.senderId == selfDeviceId }
                    nodesPayload.add(
                        NodeSyncStatusDto(
                            deviceId = selfDeviceId,
                            displayName = userProfileManager?.getDisplayName()?.takeIf { it.isNotBlank() } ?: selfDeviceId,
                            role = if (connectedPeerIds.isNotEmpty()) "gateway" else "field_node",
                            batteryLevel = (batteryMonitor?.getBatteryLevel() ?: 100).coerceIn(0, 100),
                            needsHelp = selfSos,
                            timestamp = nowSec
                        )
                    )
                }

                for (peerId in connectedPeerIds) {
                    if (peerId.isBlank() || peerId == selfDeviceId) continue
                    val knownPeer = runCatching { deviceDao?.getById(peerId) }.getOrNull()
                    val peerLat = knownPeer?.lastLatitude?.takeIf { it != 0.0 || (knownPeer.lastLongitude ?: 0.0) != 0.0 }
                    val peerLon = knownPeer?.lastLongitude?.takeIf { (knownPeer.lastLatitude ?: 0.0) != 0.0 || it != 0.0 }
                    nodesPayload.add(
                        NodeSyncStatusDto(
                            deviceId = peerId,
                            displayName = knownPeer?.displayName?.takeIf { it.isNotBlank() } ?: peerId,
                            role = "field_node",
                            batteryLevel = 100,
                            needsHelp = packetsToSync.any { it.senderId == peerId },
                            latitude = peerLat,
                            longitude = peerLon,
                            timestamp = nowSec
                        )
                    )
                }

                if (nodesPayload.isNotEmpty()) {
                    runCatching {
                        backendService.syncNodes(
                            nodes = nodesPayload,
                            gatewayKey = effectiveKey.takeIf { it.isNotBlank() }
                        )
                    }.onFailure { err ->
                        Timber.w(err, "GatewaySyncWorker: unable to upload connected node status")
                        if (syncNodesRequested && packetsToSync.isEmpty() && !pullDownlinks) {
                            throw err
                        }
                    }
                }
            }

            if (packetsToSync.isEmpty() && !pullDownlinks) {
                Timber.i("GatewaySyncWorker: No unsynced SOS packets remaining.")
                settingsRepository.recordSyncResult(
                    timestampMs = now,
                    success = true,
                    syncedCount = unsyncedAssignments.size,
                    httpStatus = 200
                )
                return@withContext Result.success()
            }

            val primaryDeviceId = keyProvider.deviceId.takeIf { it.isNotBlank() }
                ?: inputData.getString(KEY_DEVICE_ID)?.takeIf { it.isNotBlank() }
                ?: runCatching {
                    Settings.Secure.getString(applicationContext.contentResolver, Settings.Secure.ANDROID_ID)
                }.getOrNull()?.takeIf { it.isNotBlank() }

            val payload = packetsToSync.map { packet ->
                val hasFix = (packet.latitude != 0.0 || packet.longitude != 0.0)
                val isRelayed = packet.hopCount > 0 || (!primaryDeviceId.isNullOrBlank() && packet.senderId != primaryDeviceId)
                SosSyncPacketDto(
                    uuid = packet.uuid,
                    senderId = packet.senderId,
                    senderName = packet.senderName.ifBlank { packet.senderId.ifBlank { "Field Node" } },
                    emergencyType = packet.emergencyType,
                    severity = packet.severity,
                    latitude = if (hasFix) packet.latitude else null,
                    longitude = if (hasFix) packet.longitude else null,
                    gpsFixAvailable = hasFix,
                    message = packet.message,
                    timestamp = packet.timestamp,
                    status = packet.status,
                    hopCount = packet.hopCount,
                    originChannel = if (isRelayed) "MESH_RELAY" else "DIRECT_CLOUD",
                    gatewayDeviceId = primaryDeviceId,
                    meshAckAt = packet.hopAckAt
                        ?: if (packet.status in setOf("ACKNOWLEDGED", "DELIVERED", "RESPONDED")) {
                            packet.timestamp
                        } else {
                            null
                        }
                )
            }

            val ackAssignmentIds = unsyncedAssignments.map { it.id }.joinToString(",").takeIf { it.isNotBlank() }

            val response = backendService.syncSos(
                packets = payload,
                deviceId = primaryDeviceId,
                ackAssignmentIds = ackAssignmentIds,
                gatewayKey = effectiveKey.takeIf { it.isNotBlank() }
            )

            // 3. Reconcile explicit cloud Gateway-ACK receipts and optional Responder-ACK metadata
            var reconciledCount = 0
            fun normalizeAckMs(rawTs: Long?): Long = when {
                rawTs == null || rawTs <= 0L -> now
                rawTs < 10_000_000_000L -> rawTs * 1000L
                else -> rawTs
            }
            for (receipt in response.receipts) {
                if (receipt.uuid.isNotBlank() && receipt.synced) {
                    sosDao.markCloudSynced(receipt.uuid)
                    sosDao.recordGatewayAck(receipt.uuid, now)
                    val matching = packetsToSync.find { it.uuid == receipt.uuid }
                    val canPromote = matching != null &&
                        matching.status in setOf("PENDING", "SENT", "RELAYED", "FAILED") &&
                        receipt.responderAckAt == null
                    if (canPromote) {
                        sosDao.updateStatus(receipt.uuid, "DELIVERED")
                    }
                    if (receipt.responderAckAt != null) {
                        sosDao.recordResponderAck(receipt.uuid, normalizeAckMs(receipt.responderAckAt))
                    }
                    reconciledCount++
                }
            }

            // 3b. Reconcile Responder-ACK updates for SOS alerts dispatched/accepted in command
            for (ack in response.sosAcks) {
                if (ack.uuid.isNotBlank()) {
                    sosDao.recordResponderAck(ack.uuid, normalizeAckMs(ack.responderAckAt))
                }
            }

            // 4. Persist any downlink assignments scoped for this device/responder
            for (dl in response.downlinks) {
                val asgnId = dl.id?.takeIf { it.isNotBlank() } ?: dl.assignmentId ?: continue
                val incidentId = dl.incidentId?.takeIf { it.isNotBlank() } ?: continue
                val existing = assignmentDao.getById(asgnId)
                val currentStatus = existing?.status ?: dl.status.orEmpty().ifBlank { "DISPATCHED" }
                val dlRole = dl.role.orEmpty().ifBlank { "SAR" }
                val dlNotes = dl.notes.orEmpty()
                val dlDesc = dl.description.orEmpty()
                val entity = AssignmentEntity(
                    id = asgnId,
                    incidentId = incidentId,
                    responderId = dl.responderId.orEmpty(),
                    role = dlRole,
                    status = currentStatus,
                    notes = dlNotes,
                    description = dlDesc,
                    latitude = dl.latitude,
                    longitude = dl.longitude,
                    priority = dl.priority,
                    severity = dl.severity,
                    offeredAt = dl.offeredAt,
                    respondedAt = existing?.respondedAt,
                    synced = existing?.synced ?: false
                )
                assignmentDao.insertOrUpdate(entity)
                if (existing == null && currentStatus == "DISPATCHED") {
                    try {
                        com.meshlink.app.notification.AssignmentNotificationHelper.showAssignmentHeadsUpNotification(
                            context = applicationContext,
                            assignmentId = asgnId,
                            title = dlNotes.ifBlank { "Incident #$incidentId" },
                            notes = dlDesc.ifBlank { "Role: $dlRole | Priority ${dl.priority}" }
                        )
                    } catch (t: Throwable) {
                        Timber.w(t, "GatewaySyncWorker: unable to display assignment notification")
                    }
                }
            }

            settingsRepository.recordSyncResult(
                timestampMs = now,
                success = true,
                syncedCount = reconciledCount,
                httpStatus = 200
            )
            Timber.i("GatewaySyncWorker: Reconciled $reconciledCount SOS receipts and ${response.downlinks.size} downlinks")
            Result.success()
        } catch (e: HttpException) {
            val code = e.code()
            val errorMsg = when (code) {
                401, 403 -> "Authentication failure (HTTP $code): check X-Gateway-Key"
                429 -> "Rate limited by gateway (HTTP 429); retrying with backoff"
                else -> "Gateway HTTP $code error: ${e.message()}"
            }
            Timber.e(e, "GatewaySyncWorker: $errorMsg")
            settingsRepository.recordSyncResult(now, success = false, httpStatus = code, error = errorMsg)
            if (code == 401 || code == 403) Result.failure() else Result.retry()
        } catch (e: SSLException) {
            val errorMsg = "TLS/Certificate error connecting to $effectiveBase: ${e.message}"
            Timber.e(e, "GatewaySyncWorker: $errorMsg")
            settingsRepository.recordSyncResult(now, success = false, error = errorMsg)
            Result.retry()
        } catch (e: UnknownHostException) {
            val errorMsg = "Host unreachable ($effectiveBase): check DNS or network"
            Timber.w(e, "GatewaySyncWorker: $errorMsg")
            settingsRepository.recordSyncResult(now, success = false, error = errorMsg)
            Result.retry()
        } catch (e: SocketTimeoutException) {
            val errorMsg = "Connection timed out to $effectiveBase"
            Timber.w(e, "GatewaySyncWorker: $errorMsg")
            settingsRepository.recordSyncResult(now, success = false, error = errorMsg)
            Result.retry()
        } catch (e: IOException) {
            val errorMsg = "Network I/O error: ${e.message ?: "connection failed"}"
            Timber.w(e, "GatewaySyncWorker: $errorMsg")
            settingsRepository.recordSyncResult(now, success = false, error = errorMsg)
            Result.retry()
        } catch (e: Exception) {
            val errorMsg = "Sync failed: ${e.message ?: e::class.java.simpleName}"
            Timber.e(e, "GatewaySyncWorker: $errorMsg")
            settingsRepository.recordSyncResult(now, success = false, error = errorMsg)
            Result.retry()
        }
    }
}
