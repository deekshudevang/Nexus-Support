package com.meshlink.app.ui.map

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.meshlink.app.data.local.entity.OfflineMapRegionEntity
import com.meshlink.app.domain.map.MapBoundingBox
import com.meshlink.app.domain.map.MapGridSnapper
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.repository.DeviceRepository
import com.meshlink.app.domain.repository.LocationSyncManager
import com.meshlink.app.domain.repository.NearbyRepository
import com.meshlink.app.domain.repository.PendingMessageRepository
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.domain.repository.UserProfileManager
import com.meshlink.app.map.DownloadState
import com.meshlink.app.map.MapDataManager
import com.meshlink.app.map.OfflineMapSyncWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MeshNode(
    val id: String,
    val name: String,
    val batteryLevel: Int,
    val isDirect: Boolean,
    val hopCount: Int,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val colorArgb: Int? = null
)

data class MeshEdge(
    val sourceId: String,
    val targetId: String
)

data class MeshMapUiState(
    val myName: String = "",
    val nodes: List<MeshNode> = emptyList(),
    val edges: List<MeshEdge> = emptyList(),
    val pendingMessagesCount: Int = 0,
    val currentHopLimit: Int = 7
)

@HiltViewModel
class MeshMapViewModel @Inject constructor(
    private val nearbyRepository: NearbyRepository,
    private val deviceRepository: DeviceRepository,
    private val pendingMessageRepository: PendingMessageRepository,
    private val userProfileManager: UserProfileManager,
    private val mapDataManager: MapDataManager,
    private val settingsRepository: SettingsRepository,
    private val locationSyncManager: LocationSyncManager,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private var lastAutoCheckMs: Long = 0L
    private var lastLocationBroadcastMs: Long = 0L
    private var lastBroadcastLat: Double? = null
    private var lastBroadcastLon: Double? = null
    private var lastKnownLat: Double? = null
    private var lastKnownLon: Double? = null
    private var lastKnownAccuracy: Float = 15f
    private var previousDirectPeerIds: Set<String> = emptySet()

    val readyRegions: StateFlow<List<OfflineMapRegionEntity>> = mapDataManager.regionsFlow
        .map { list -> list.filter { it.status == "READY" } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val downloadStates: StateFlow<Map<String, DownloadState>> = mapDataManager.downloadStates
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    fun touchRegionsAccessed(regions: List<OfflineMapRegionEntity>) {
        if (regions.isEmpty()) return
        viewModelScope.launch {
            regions.forEach { mapDataManager.touchRegionAccessed(it.id) }
        }
    }

    fun checkAutoDownloadForLocation(lat: Double, lon: Double) {
        val now = System.currentTimeMillis()
        if (now - lastAutoCheckMs < 60_000L) return
        lastAutoCheckMs = now
        viewModelScope.launch {
            val ready = mapDataManager.getReadyRegionRecords().map {
                Triple(
                    it.id,
                    MapBoundingBox(it.bboxMinLat, it.bboxMinLon, it.bboxMaxLat, it.bboxMaxLon),
                    it.dataVersion
                )
            }
            if (MapGridSnapper.shouldAutoDownloadForLocation(lat, lon, ready)) {
                runCatching {
                    OfflineMapSyncWorker.enqueueOneTime(
                        context = context,
                        manualTrigger = false,
                        lat = lat,
                        lon = lon
                    )
                }
            }
        }
    }

    fun onMyLocationUpdated(lat: Double, lon: Double, accuracy: Float = 15f) {
        if (!isValidCoordinate(lat, lon)) return
        lastKnownLat = lat
        lastKnownLon = lon
        lastKnownAccuracy = accuracy

        val now = System.currentTimeMillis()
        val elapsed = now - lastLocationBroadcastMs
        val prevLat = lastBroadcastLat
        val prevLon = lastBroadcastLon
        val movedEnough = prevLat == null || prevLon == null ||
            kotlin.math.abs(lat - prevLat) > 0.00022 ||
            kotlin.math.abs(lon - prevLon) > 0.00022

        if (elapsed >= 30_000L || movedEnough) {
            lastLocationBroadcastMs = now
            lastBroadcastLat = lat
            lastBroadcastLon = lon
            viewModelScope.launch {
                runCatching { locationSyncManager.broadcastLocation(lat, lon, accuracy) }
            }
        }
    }

    private val myDeviceId = "ME"
    private val myName = userProfileManager.getDisplayName()

    private val _hopLimit = kotlinx.coroutines.flow.MutableStateFlow(7)

    fun setHopLimit(limit: Int) {
        _hopLimit.value = limit
    }

    val uiState: StateFlow<MeshMapUiState> = combine(
        nearbyRepository.connectionStates,
        nearbyRepository.graphFlow,
        deviceRepository.getAllDevices(),
        _hopLimit,
        pendingMessageRepository.getPendingCountFlow()
    ) { connStates, graph, knownDevices, hopLimit, pendingCount ->

        val devicesById = knownDevices.associateBy { it.deviceId }

        // Direct connected peers (hop = 1)
        val connectedEndpoints = connStates.filterValues {
            it == ConnectionState.CONNECTED || it == ConnectionState.AUTHENTICATED
        }.keys
        val directDeviceIds = linkedSetOf<String>()
        for (ep in connectedEndpoints) {
            val peerDeviceId = nearbyRepository.peerDeviceIdForEndpoint(ep) ?: continue
            directDeviceIds.add(peerDeviceId)
        }

        // Trigger a fresh location broadcast when a newly connected peer joins
        if ((directDeviceIds - previousDirectPeerIds).isNotEmpty()) {
            previousDirectPeerIds = directDeviceIds.toSet()
            val lat = lastKnownLat
            val lon = lastKnownLon
            if (lat != null && lon != null && isValidCoordinate(lat, lon)) {
                lastLocationBroadcastMs = System.currentTimeMillis()
                lastBroadcastLat = lat
                lastBroadcastLon = lon
                viewModelScope.launch {
                    runCatching { locationSyncManager.broadcastLocation(lat, lon, lastKnownAccuracy) }
                }
            }
        } else {
            previousDirectPeerIds = directDeviceIds.toSet()
        }

        // BFS shortest hop distance from ME over direct links + topology graph
        val adjacency = mutableMapOf<String, MutableSet<String>>()
        fun linkNodes(a: String, b: String) {
            adjacency.getOrPut(a) { mutableSetOf() }.add(b)
            adjacency.getOrPut(b) { mutableSetOf() }.add(a)
        }
        directDeviceIds.forEach { linkNodes(myDeviceId, it) }
        for ((src, targets) in graph) {
            for (dst in targets.keys) {
                linkNodes(src, dst)
            }
        }

        val hopDistance = mutableMapOf(myDeviceId to 0)
        val queue = ArrayDeque<String>()
        queue.add(myDeviceId)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val nextHop = hopDistance.getValue(current) + 1
            for (neighbor in adjacency[current].orEmpty()) {
                if (neighbor !in hopDistance) {
                    hopDistance[neighbor] = nextHop
                    queue.add(neighbor)
                }
            }
        }

        val allCandidateIds = (directDeviceIds + graph.keys + graph.values.flatMap { it.keys })
            .filter { it != myDeviceId }
            .distinct()

        val peerColors = assignPeerColors(allCandidateIds)
        val rawNodes = mutableListOf<MeshNode>()

        for (peerId in allCandidateIds) {
            val hops = hopDistance[peerId] ?: 2
            if (hops > hopLimit) continue

            val device = devicesById[peerId]
            val name = device?.displayName?.takeIf { it.isNotBlank() } ?: peerId
            val isDirect = peerId in directDeviceIds || hops == 1
            val directLink = graph[myDeviceId]?.get(peerId)
            val inboundLinks = graph.values.mapNotNull { it[peerId] }
            val battery = directLink?.battery
                ?: inboundLinks.maxOfOrNull { it.battery }
                ?: 100

            rawNodes.add(
                MeshNode(
                    id = peerId,
                    name = name,
                    batteryLevel = battery,
                    isDirect = isDirect,
                    hopCount = hops,
                    latitude = device?.lastLatitude,
                    longitude = device?.lastLongitude,
                    colorArgb = peerColors[peerId]
                )
            )
        }

        val visibleIds = rawNodes.map { it.id }.toSet() + myDeviceId
        val edges = buildList {
            for (directId in directDeviceIds) {
                if (directId in visibleIds) add(MeshEdge(myDeviceId, directId))
            }
            for ((sourceId, links) in graph) {
                for ((targetId, _) in links) {
                    if (sourceId in visibleIds && targetId in visibleIds) {
                        add(MeshEdge(sourceId, targetId))
                    }
                }
            }
        }.distinctBy {
            if (it.sourceId <= it.targetId) "${it.sourceId}->${it.targetId}" else "${it.targetId}->${it.sourceId}"
        }

        MeshMapUiState(
            myName = myName,
            nodes = rawNodes.sortedWith(compareBy<MeshNode> { it.hopCount }.thenBy { it.name }),
            edges = edges,
            pendingMessagesCount = pendingCount,
            currentHopLimit = hopLimit
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = MeshMapUiState(myName = myName)
    )
}
