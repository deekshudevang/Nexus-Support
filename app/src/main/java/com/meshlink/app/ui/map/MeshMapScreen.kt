package com.meshlink.app.ui.map

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.graphics.drawable.BitmapDrawable
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import com.meshlink.app.R
import com.meshlink.app.domain.map.MapBoundingBox
import com.meshlink.app.domain.map.MapGridSnapper
import com.meshlink.app.map.DownloadState
import com.meshlink.app.map.MapDataManager
import com.meshlink.app.ui.chat.rememberAnimationsEnabled
import com.meshlink.app.ui.components.MetricBadge
import com.meshlink.app.ui.components.NexusCard
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.rendertheme.InternalRenderTheme
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.mapsforge.MapsForgeTileProvider
import org.osmdroid.mapsforge.MapsForgeTileSource
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.util.SimpleRegisterReceiver
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.IMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeshMapScreen(viewModel: MeshMapViewModel = hiltViewModel(), onNavigateToDownloads: () -> Unit = {}) {
    val uiState by viewModel.uiState.collectAsState()
    val readyRegions by viewModel.readyRegions.collectAsState()
    val downloadStates by viewModel.downloadStates.collectAsState()
    var showFilterModal by remember { mutableStateOf(false) }
    var selectedNode by remember { mutableStateOf<com.meshlink.app.ui.map.MeshNode?>(null) }
    val context = LocalContext.current
    val animationsEnabled = rememberAnimationsEnabled()

    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    var offlineMapCount by remember { mutableStateOf(0) }
    var hasCenteredInitialLocation by remember { mutableStateOf(false) }
    var viewportCenter by remember { mutableStateOf<GeoPoint?>(null) }
    var myCurrentPoint by remember { mutableStateOf<GeoPoint?>(null) }
    var loadedFilesSignature by remember { mutableStateOf("") }
    var scannedDiskMaps by remember { mutableStateOf<ScannedOfflineMaps?>(null) }

    LaunchedEffect(readyRegions, downloadStates) {
        scannedDiskMaps = withContext(Dispatchers.IO) {
            scanOfflineMapFiles(context)
        }
    }

    val hasLocationPermission = remember(context) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
    val hasNetwork = remember(context, offlineMapCount, downloadStates) {
        isNetworkConnected(context)
    }

    LaunchedEffect(readyRegions) {
        if (readyRegions.isNotEmpty()) {
            viewModel.touchRegionsAccessed(readyRegions)
        }
    }

    val activeDownloadProgress = remember(downloadStates) {
        downloadStates.values.filterIsInstance<DownloadState.Downloading>()
            .maxOfOrNull { (it.progress * 100).toInt().coerceIn(0, 100) }
    }
    val peerColors = remember(uiState.nodes) {
        val fallback = assignPeerColors(uiState.nodes.map { it.id })
        uiState.nodes.associate { node ->
            node.id to (node.colorArgb ?: fallback[node.id] ?: PEER_HUMAN_PALETTE.first())
        }
    }

    val isOutsideDownloadedMap = remember(viewportCenter, readyRegions, offlineMapCount) {
        val center = viewportCenter
        if (offlineMapCount <= 0 || center == null || readyRegions.isEmpty()) {
            false
        } else {
            val isZoneOnly = readyRegions.any { !it.cellId.startsWith("cell_") }
            if (isZoneOnly) {
                false
            } else {
                readyRegions.none { region ->
                    MapGridSnapper.isInsideBbox(
                        center.latitude,
                        center.longitude,
                        MapBoundingBox(region.bboxMinLat, region.bboxMinLon, region.bboxMaxLat, region.bboxMaxLon)
                    )
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        val config = Configuration.getInstance()
        config.load(context, context.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
        config.userAgentValue = context.packageName // Important for Mapnik to not reject tile requests

        // Performance & Battery Tuning: Map rendering limits
        config.tileFileSystemCacheMaxBytes = 50L * 1024 * 1024 // Limit cache to 50MB
        config.tileFileSystemCacheTrimBytes = 40L * 1024 * 1024 // Trim to 40MB when limit reached
        config.osmdroidTileCache = File(context.cacheDir, "osmdroid_tiles")
    }

    DisposableEffect(Unit) {
        onDispose {
            (mapViewRef?.tag as? MyLocationNewOverlay)?.disableMyLocation()
            mapViewRef?.onDetach()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.mesh_map_title), fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
                actions = {
                    IconButton(onClick = onNavigateToDownloads) {
                        Icon(Icons.Default.Download, contentDescription = stringResource(R.string.map_offline_title))
                    }
                    IconButton(onClick = { showFilterModal = true }) {
                        Icon(Icons.Default.FilterList, contentDescription = stringResource(R.string.common_filter))
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(MaterialTheme.colorScheme.background)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(MaterialTheme.colorScheme.surface)
            ) {
                AndroidView(
                    factory = { ctx ->
                        MapView(ctx).apply {
                            mapViewRef = this
                            val app = ctx.applicationContext as? Application
                            if (app != null) {
                                runCatching {
                                    MapsForgeTileSource.createInstance(app)
                                    AndroidGraphicFactory.createInstance(app)
                                }
                            }

                            val (sig, count, offlineBoundsCenter) = applyScannedTileSource(
                                this,
                                ctx,
                                scannedDiskMaps,
                                loadedFilesSignature
                            )
                            loadedFilesSignature = sig
                            offlineMapCount = count

                            setMultiTouchControls(true)
                            addMapListener(object : MapListener {
                                override fun onScroll(event: ScrollEvent?): Boolean {
                                    viewportCenter = GeoPoint(mapCenter.latitude, mapCenter.longitude)
                                    return false
                                }

                                override fun onZoom(event: ZoomEvent?): Boolean {
                                    viewportCenter = GeoPoint(mapCenter.latitude, mapCenter.longitude)
                                    return false
                                }
                            })

                            // Persistent MyLocationNewOverlay kept across Compose recompositions
                            // (works offline via GPS/PASSIVE in Airplane Mode)
                            val locProvider = GpsMyLocationProvider(ctx).apply {
                                addLocationSource(LocationManager.GPS_PROVIDER)
                                addLocationSource(LocationManager.PASSIVE_PROVIDER)
                                addLocationSource(LocationManager.NETWORK_PROVIDER)
                                locationUpdateMinTime = 2000L
                                locationUpdateMinDistance = 2f
                            }
                            val density = ctx.resources.displayMetrics.density
                            val myHumanIcon = createMyLocationHumanBitmap(density)
                            val myLocationOverlay = object : MyLocationNewOverlay(locProvider, this) {
                                override fun onLocationChanged(location: Location?, source: IMyLocationProvider?) {
                                    super.onLocationChanged(location, source)
                                    if (location != null && isValidCoordinate(location.latitude, location.longitude)) {
                                        post {
                                            myCurrentPoint = GeoPoint(location.latitude, location.longitude)
                                            viewModel.onMyLocationUpdated(location.latitude, location.longitude, location.accuracy)
                                            viewModel.checkAutoDownloadForLocation(location.latitude, location.longitude)
                                        }
                                    }
                                }
                            }.apply {
                                isDrawAccuracyEnabled = true
                                setPersonIcon(myHumanIcon)
                                setPersonAnchor(0.5f, 0.5f)
                                enableMyLocation()
                                runOnFirstFix {
                                    post {
                                        val fix = myLocation
                                        if (fix != null) {
                                            myCurrentPoint = fix
                                            viewModel.onMyLocationUpdated(fix.latitude, fix.longitude)
                                            viewModel.checkAutoDownloadForLocation(fix.latitude, fix.longitude)
                                            if (!hasCenteredInitialLocation) {
                                                hasCenteredInitialLocation = true
                                                controller.animateTo(fix)
                                                if (zoomLevelDouble < 15.0) controller.setZoom(16.0)
                                            }
                                        }
                                    }
                                }
                            }
                            tag = myLocationOverlay

                            val lastKnownPoint = getLastKnownGeoPoint(ctx)
                            when {
                                lastKnownPoint != null -> {
                                    hasCenteredInitialLocation = true
                                    myCurrentPoint = lastKnownPoint
                                    controller.setZoom(16.0)
                                    controller.setCenter(lastKnownPoint)
                                    viewportCenter = lastKnownPoint
                                    viewModel.onMyLocationUpdated(lastKnownPoint.latitude, lastKnownPoint.longitude)
                                    viewModel.checkAutoDownloadForLocation(lastKnownPoint.latitude, lastKnownPoint.longitude)
                                }
                                offlineBoundsCenter != null -> {
                                    controller.setZoom(11.0)
                                    controller.setCenter(offlineBoundsCenter)
                                    viewportCenter = offlineBoundsCenter
                                }
                                else -> {
                                    controller.setZoom(5.5)
                                    val fallbackCenter = GeoPoint(20.5937, 78.9629)
                                    controller.setCenter(fallbackCenter)
                                    viewportCenter = fallbackCenter
                                }
                            }
                        }
                    },
                    update = { mapView ->
                        val (sig, count, offlineCenter) = applyScannedTileSource(
                            mapView,
                            mapView.context,
                            scannedDiskMaps,
                            loadedFilesSignature
                        )
                        if (sig != loadedFilesSignature) {
                            loadedFilesSignature = sig
                            offlineMapCount = count
                            if (!hasCenteredInitialLocation && myCurrentPoint == null && offlineCenter != null) {
                                mapView.controller.setZoom(11.0)
                                mapView.controller.setCenter(offlineCenter)
                                viewportCenter = offlineCenter
                            }
                        }
                        val myLocationOverlay = mapView.tag as? MyLocationNewOverlay
                        mapView.overlays.clear()

                        val validNodes = uiState.nodes.filter { isValidCoordinate(it.latitude, it.longitude) }
                        val myGeoPoint = myCurrentPoint ?: myLocationOverlay?.myLocation ?: getLastKnownGeoPoint(mapView.context)
                        val nodePoints = computeNonOverlappingPoints(
                            nodes = validNodes,
                            myLat = myGeoPoint?.latitude,
                            myLon = myGeoPoint?.longitude
                        ).toMutableMap()
                        if (myGeoPoint != null) {
                            nodePoints["ME"] = myGeoPoint
                        }

                        // Draw mesh edges first so colored human markers render cleanly above link lines
                        for (edge in uiState.edges) {
                            val startPoint = nodePoints[edge.sourceId]
                            val endPoint = nodePoints[edge.targetId]
                            if (startPoint != null && endPoint != null) {
                                val line = Polyline(mapView)
                                line.addPoint(startPoint)
                                line.addPoint(endPoint)
                                val peerColor = peerColors[edge.targetId] ?: peerColors[edge.sourceId]
                                val isDirectFromMe = edge.sourceId == "ME" || edge.targetId == "ME"
                                line.outlinePaint.color = if (isDirectFromMe && peerColor != null) {
                                    AndroidColor.argb(
                                        180,
                                        AndroidColor.red(peerColor),
                                        AndroidColor.green(peerColor),
                                        AndroidColor.blue(peerColor)
                                    )
                                } else {
                                    AndroidColor.argb(150, 249, 115, 22)
                                }
                                line.outlinePaint.strokeWidth = 5f
                                mapView.overlays.add(line)
                            }
                        }

                        // Render every peer directly with a distinct-colored human pin icon (never hidden by cluster bubbles)
                        val density = mapView.context.resources.displayMetrics.density
                        for (node in validNodes) {
                            val point = nodePoints[node.id] ?: continue
                            val peerColor = peerColors[node.id] ?: PEER_HUMAN_PALETTE.first()
                            val marker = Marker(mapView)
                            marker.position = point
                            marker.setAnchor(Marker.ANCHOR_CENTER, HUMAN_PIN_ANCHOR_V)
                            marker.icon = BitmapDrawable(
                                mapView.context.resources,
                                createHumanPinBitmap(
                                    colorInt = peerColor,
                                    label = node.name,
                                    isDirect = node.isDirect,
                                    hopCount = node.hopCount,
                                    density = density
                                )
                            )
                            marker.title = node.name
                            marker.snippet = if (node.isDirect) {
                                mapView.context.getString(R.string.mesh_map_direct_battery, node.batteryLevel)
                            } else {
                                mapView.context.getString(R.string.mesh_map_hops_battery, node.hopCount, node.batteryLevel)
                            }
                            marker.setOnMarkerClickListener { _, _ ->
                                selectedNode = node
                                true
                            }
                            mapView.overlays.add(marker)
                        }

                        // Re-attach persistent MyLocation overlay without tearing down GPS listener
                        if (myLocationOverlay != null) {
                            if (!myLocationOverlay.isMyLocationEnabled) {
                                myLocationOverlay.enableMyLocation()
                            }
                            mapView.overlays.add(myLocationOverlay)
                        }

                        if (!hasCenteredInitialLocation && validNodes.isNotEmpty() && myGeoPoint == null) {
                            nodePoints[validNodes.first().id]?.let { firstPeer ->
                                hasCenteredInitialLocation = true
                                mapView.controller.setCenter(firstPeer)
                                mapView.controller.setZoom(15.0)
                                viewportCenter = firstPeer
                            }
                        }

                        mapView.invalidate()
                    },
                    modifier = Modifier.fillMaxSize()
                )

                // Top status & alerts stack
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(16.dp)
                        .padding(end = 76.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MapTileStatusChip(
                        offlineMapCount = offlineMapCount,
                        downloadProgressPct = activeDownloadProgress,
                        hasNetwork = hasNetwork,
                        onClick = onNavigateToDownloads
                    )

                    if (!hasLocationPermission) {
                        MapWarningBanner(
                            text = stringResource(R.string.mesh_map_location_perm),
                            actionLabel = null,
                            onAction = null
                        )
                    }

                    val showOutside = isOutsideDownloadedMap
                    if (animationsEnabled) {
                        AnimatedVisibility(visible = showOutside) {
                            OutsideDownloadedAreaBanner(
                                onRecenter = {
                                    val overlay = mapViewRef?.tag as? MyLocationNewOverlay
                                    val target = overlay?.myLocation ?: readyRegions.firstOrNull()?.let {
                                        GeoPoint((it.bboxMinLat + it.bboxMaxLat) / 2.0, (it.bboxMinLon + it.bboxMaxLon) / 2.0)
                                    }
                                    if (target != null) {
                                        mapViewRef?.controller?.animateTo(target)
                                        mapViewRef?.controller?.setZoom(14.0)
                                    }
                                },
                                onDownloadArea = onNavigateToDownloads
                            )
                        }
                    } else if (showOutside) {
                        OutsideDownloadedAreaBanner(
                            onRecenter = {
                                val overlay = mapViewRef?.tag as? MyLocationNewOverlay
                                val target = overlay?.myLocation ?: readyRegions.firstOrNull()?.let {
                                    GeoPoint((it.bboxMinLat + it.bboxMaxLat) / 2.0, (it.bboxMinLon + it.bboxMaxLon) / 2.0)
                                }
                                if (target != null) {
                                    mapViewRef?.controller?.animateTo(target)
                                    mapViewRef?.controller?.setZoom(14.0)
                                }
                            },
                            onDownloadArea = onNavigateToDownloads
                        )
                    }
                }

                // My Location FAB (48dp+ touch target)
                val centerMapCd = stringResource(R.string.mesh_map_center_cd)
                FloatingActionButton(
                    onClick = {
                        val overlay = mapViewRef?.tag as? MyLocationNewOverlay
                        val location = overlay?.myLocation
                        if (location != null) {
                            mapViewRef?.controller?.animateTo(location)
                            mapViewRef?.controller?.setZoom(17.0)
                        } else {
                            overlay?.enableFollowLocation()
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { contentDescription = centerMapCd },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ) {
                    Icon(Icons.Default.MyLocation, contentDescription = stringResource(R.string.mesh_map_my_location_cd))
                }

                // OpenStreetMap attribution pill (required ODbL)
                OsmAttributionBadge(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp)
                )

                // Stats overlay
                NexusCard(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(16.dp)
                        .padding(bottom = 32.dp),
                    elevation = 4.dp
                ) {
                    MetricBadge(
                        text = stringResource(R.string.mesh_map_peers_count, uiState.nodes.size),
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )

                    if (uiState.nodes.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val gpsAvailLabel = stringResource(R.string.mesh_map_gps_avail)
                            val noGpsLabel = stringResource(R.string.mesh_map_no_gps)
                            uiState.nodes.take(8).forEach { node ->
                                val dotColor = Color(peerColors[node.id] ?: PEER_HUMAN_PALETTE.first())
                                val hasGps = isValidCoordinate(node.latitude, node.longitude)
                                val inspectCd = stringResource(
                                    R.string.mesh_map_inspect_peer_cd,
                                    node.name,
                                    if (hasGps) gpsAvailLabel else noGpsLabel
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable {
                                            if (hasGps) {
                                                mapViewRef?.controller?.animateTo(GeoPoint(node.latitude!!, node.longitude!!))
                                                if ((mapViewRef?.zoomLevelDouble ?: 0.0) < 16.0) {
                                                    mapViewRef?.controller?.setZoom(16.0)
                                                }
                                            }
                                            selectedNode = node
                                        }
                                        .semantics {
                                            contentDescription = inspectCd
                                        }
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .background(
                                                color = dotColor,
                                                shape = CircleShape
                                            )
                                    )
                                    Text(
                                        text = if (hasGps) node.name else stringResource(R.string.mesh_map_peer_no_gps, node.name),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                            if (uiState.nodes.size > 8) {
                                Text(
                                    text = stringResource(R.string.mesh_map_more_peers, uiState.nodes.size - 8),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (uiState.pendingMessagesCount > 0) {
                        Spacer(modifier = Modifier.height(12.dp))
                        MetricBadge(
                            text = stringResource(R.string.mesh_map_pending_count, uiState.pendingMessagesCount),
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }
        }

        if (showFilterModal) {
            val sheetState = rememberModalBottomSheetState()
            ModalBottomSheet(
                onDismissRequest = { showFilterModal = false },
                sheetState = sheetState,
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp)
                ) {
                    Text(
                        text = stringResource(R.string.mesh_map_topo_filter),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    Text(
                        text = stringResource(R.string.mesh_map_hop_limit_desc, uiState.currentHopLimit),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                    NexusCard(elevation = 0.dp) {
                        Slider(
                            value = uiState.currentHopLimit.toFloat(),
                            onValueChange = { viewModel.setHopLimit(it.roundToInt()) },
                            valueRange = 1f..7f,
                            steps = 5,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Spacer(modifier = Modifier.height(32.dp))
                }
            }
        }

        // Node Details Bottom Sheet
        val activeNode = selectedNode
        if (activeNode != null) {
            val sheetState = rememberModalBottomSheetState()
            ModalBottomSheet(
                onDismissRequest = { selectedNode = null },
                sheetState = sheetState,
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp)
                ) {
                    val activePeerColor = Color(peerColors[activeNode.id] ?: PEER_HUMAN_PALETTE.first())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .background(activePeerColor, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Person, contentDescription = stringResource(R.string.diag_peer_fallback), tint = Color.White)
                        }
                        Spacer(modifier = Modifier.width(16.dp))
                        Column {
                            Text(
                                text = activeNode.name,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (activeNode.isDirect) {
                                    stringResource(R.string.mesh_map_direct_conn)
                                } else {
                                    stringResource(R.string.mesh_map_hops_away, activeNode.hopCount)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (activeNode.isDirect) {
                                    MaterialTheme.colorScheme.tertiary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(24.dp))

                    NexusCard(elevation = 0.dp, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                stringResource(R.string.mesh_map_details),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(8.dp))

                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(stringResource(R.string.mesh_map_battery_level), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("${activeNode.batteryLevel}%", fontWeight = FontWeight.Bold)
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(stringResource(R.string.mesh_map_last_seen), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(stringResource(R.string.mesh_map_just_now), fontWeight = FontWeight.Bold)
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(stringResource(R.string.mesh_map_coordinates), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                val coordText = if (isValidCoordinate(activeNode.latitude, activeNode.longitude)) {
                                    "${String.format(
                                        Locale.US,
                                        "%.4f",
                                        activeNode.latitude
                                    )}, ${String.format(Locale.US, "%.4f", activeNode.longitude)}"
                                } else {
                                    stringResource(R.string.mesh_map_awaiting_gps)
                                }
                                Text(coordText, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(32.dp))
                }
            }
        }
    }
}

private fun getLastKnownGeoPoint(context: Context): GeoPoint? {
    val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    if (!hasFine && !hasCoarse) return null

    val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
    val providers = listOf(
        LocationManager.GPS_PROVIDER,
        LocationManager.PASSIVE_PROVIDER,
        LocationManager.NETWORK_PROVIDER
    )
    var bestLocation: android.location.Location? = null
    for (provider in providers) {
        val loc = runCatching {
            @Suppress("MissingPermission")
            lm.getLastKnownLocation(provider)
        }.getOrNull() ?: continue
        if (bestLocation == null || loc.time > bestLocation.time) {
            bestLocation = loc
        }
    }
    return bestLocation?.let { GeoPoint(it.latitude, it.longitude) }
}

@Composable
internal fun MapTileStatusChip(offlineMapCount: Int, downloadProgressPct: Int?, hasNetwork: Boolean, onClick: () -> Unit) {
    val style = when {
        downloadProgressPct != null -> MapTileChipStyle(
            stringResource(R.string.mesh_map_pill_downloading, downloadProgressPct),
            Icons.Default.Download,
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primary
        )
        offlineMapCount > 0 -> MapTileChipStyle(
            stringResource(R.string.mesh_map_pill_ready, offlineMapCount),
            Icons.Default.OfflinePin,
            MaterialTheme.colorScheme.tertiary,
            MaterialTheme.colorScheme.tertiary
        )
        hasNetwork -> MapTileChipStyle(
            stringResource(R.string.mesh_map_pill_online),
            Icons.Default.Public,
            MaterialTheme.colorScheme.outline,
            MaterialTheme.colorScheme.onSurfaceVariant
        )
        else -> MapTileChipStyle(
            stringResource(R.string.mesh_map_pill_none),
            Icons.Default.CloudOff,
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.error
        )
    }

    val mapPillCd = stringResource(R.string.mesh_map_pill_cd, style.label)
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, style.borderColor),
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .clickable(onClick = onClick)
            .semantics { contentDescription = mapPillCd }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = style.icon, contentDescription = null, tint = style.contentColor, modifier = Modifier.size(18.dp))
            Text(
                text = style.label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = style.contentColor
            )
        }
    }
}

@Composable
internal fun OutsideDownloadedAreaBanner(onRecenter: () -> Unit, onDownloadArea: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = stringResource(R.string.mesh_map_outside_downloaded),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f, fill = false)
            )
            TextButton(
                onClick = onRecenter,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text(stringResource(R.string.mesh_map_recenter))
            }
            TextButton(
                onClick = onDownloadArea,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text(stringResource(R.string.common_download))
            }
        }
    }
}

@Composable
internal fun MapWarningBanner(text: String, actionLabel: String?, onAction: (() -> Unit)?) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.96f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            if (actionLabel != null && onAction != null) {
                TextButton(onClick = onAction, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                    Text(actionLabel)
                }
            }
        }
    }
}

@Composable
internal fun OsmAttributionBadge(modifier: Modifier = Modifier) {
    val osmCd = stringResource(R.string.mesh_map_osm_cd)
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.semantics { contentDescription = osmCd }
    ) {
        Text(
            text = stringResource(R.string.mesh_map_osm_text),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

private data class MapTileChipStyle(
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val borderColor: Color,
    val contentColor: Color
)

private class ScannedOfflineMaps(
    val signature: String,
    val files: Array<File>
)

private fun scanOfflineMapFiles(ctx: Context): ScannedOfflineMaps {
    val mapDir = File(ctx.filesDir, "offline_maps")
    val mapFiles = (
        mapDir.listFiles { file ->
            file.name.endsWith(".map") && MapDataManager.isValidMapsforgeFile(file)
        } ?: emptyArray()
        ).sortedBy { it.name }.toTypedArray()
    val sig = if (mapFiles.isEmpty()) {
        "ONLINE"
    } else {
        mapFiles.joinToString("|") { "${it.name}:${it.length()}:${it.lastModified()}" }
    }
    return ScannedOfflineMaps(signature = sig, files = mapFiles)
}

private fun applyScannedTileSource(
    mapView: MapView,
    ctx: Context,
    scanned: ScannedOfflineMaps?,
    previousSig: String
): Triple<String, Int, GeoPoint?> {
    if (scanned == null) {
        return Triple(previousSig, 0, null)
    }
    val mapFiles = scanned.files
    val newSig = scanned.signature
    if (newSig == previousSig && previousSig.isNotEmpty()) {
        return Triple(previousSig, mapFiles.size, null)
    }

    if (mapFiles.isNotEmpty()) {
        return try {
            val forge = MapsForgeTileSource.createFromFiles(
                mapFiles,
                InternalRenderTheme.OSMARENDER,
                "osmarender"
            )
            val provider = MapsForgeTileProvider(SimpleRegisterReceiver(ctx), forge, null)
            mapView.setTileProvider(provider)
            mapView.setTileSource(forge)
            mapView.setUseDataConnection(false)
            Triple(newSig, mapFiles.size, forge.boundsOsmdroid?.centerWithDateLine)
        } catch (_: Exception) {
            mapView.setTileSource(TileSourceFactory.MAPNIK)
            mapView.setUseDataConnection(true)
            Triple("ONLINE", 0, null)
        }
    } else if (previousSig != "ONLINE") {
        mapView.setTileSource(TileSourceFactory.MAPNIK)
        mapView.setUseDataConnection(true)
    }
    return Triple("ONLINE", 0, null)
}

private fun isNetworkConnected(ctx: Context): Boolean {
    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val active = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(active) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}
