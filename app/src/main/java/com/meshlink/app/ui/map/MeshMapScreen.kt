package com.meshlink.app.ui.map

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import com.meshlink.app.data.local.entity.OfflineMapRegionEntity
import com.meshlink.app.domain.map.MapBoundingBox
import com.meshlink.app.domain.map.MapGridSnapper
import com.meshlink.app.map.DownloadState
import com.meshlink.app.map.MapDataManager
import com.meshlink.app.ui.chat.rememberAnimationsEnabled
import com.meshlink.app.ui.components.MetricBadge
import com.meshlink.app.ui.components.NexusCard
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.rendertheme.InternalRenderTheme
import org.osmdroid.bonuspack.clustering.RadiusMarkerClusterer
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
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeshMapScreen(
    viewModel: MeshMapViewModel = hiltViewModel(),
    onNavigateToDownloads: () -> Unit = {}
) {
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
    var loadedFilesSignature by remember { mutableStateOf("") }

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
                title = { Text("Mesh Topology Map", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
                actions = {
                    IconButton(onClick = onNavigateToDownloads) {
                        Icon(Icons.Default.Download, contentDescription = "Offline Maps")
                    }
                    IconButton(onClick = { showFilterModal = true }) {
                        Icon(Icons.Default.FilterList, contentDescription = "Filter")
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

                            val (sig, count, offlineBoundsCenter) = applyTileSourceFromDisk(this, ctx, loadedFilesSignature)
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

                            // Persistent MyLocationNewOverlay kept across Compose recompositions (works offline via GPS/PASSIVE in Airplane Mode)
                            val locProvider = GpsMyLocationProvider(ctx).apply {
                                addLocationSource(LocationManager.GPS_PROVIDER)
                                addLocationSource(LocationManager.PASSIVE_PROVIDER)
                                addLocationSource(LocationManager.NETWORK_PROVIDER)
                                locationUpdateMinTime = 2000L
                                locationUpdateMinDistance = 2f
                            }
                            val myLocationOverlay = MyLocationNewOverlay(locProvider, this).apply {
                                isDrawAccuracyEnabled = true
                                enableMyLocation()
                                runOnFirstFix {
                                    post {
                                        val fix = myLocation
                                        if (fix != null) {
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
                                    controller.setZoom(16.0)
                                    controller.setCenter(lastKnownPoint)
                                    viewportCenter = lastKnownPoint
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
                        val (sig, count, _) = applyTileSourceFromDisk(mapView, mapView.context, loadedFilesSignature)
                        if (sig != loadedFilesSignature) {
                            loadedFilesSignature = sig
                            offlineMapCount = count
                        }
                        val myLocationOverlay = mapView.tag as? MyLocationNewOverlay
                        mapView.overlays.clear()

                        val validNodes = uiState.nodes.filter { it.latitude != null && it.longitude != null }
                        val nodePoints = mutableMapOf<String, GeoPoint>()

                        // Create a RadiusMarkerClusterer
                        val clusterer = RadiusMarkerClusterer(mapView.context)
                        // Create a default cluster icon (blue circle)
                        val clusterIcon = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(clusterIcon)
                        val paint = android.graphics.Paint().apply {
                            color = AndroidColor.argb(200, 33, 150, 243)
                            isAntiAlias = true
                        }
                        canvas.drawCircle(40f, 40f, 40f, paint)
                        clusterer.setIcon(clusterIcon)

                        for (node in validNodes) {
                            val point = GeoPoint(node.latitude!!, node.longitude!!)
                            nodePoints[node.id] = point

                            val marker = Marker(mapView)
                            marker.position = point
                            marker.title = node.name
                            marker.snippet = "Battery: ${node.batteryLevel}% | Hops: ${node.hopCount}"
                            marker.setOnMarkerClickListener { _, _ ->
                                selectedNode = node
                                true
                            }
                            clusterer.add(marker)
                        }

                        mapView.overlays.add(clusterer)

                        // Draw edges
                        for (edge in uiState.edges) {
                            val startPoint = nodePoints[edge.sourceId]
                            val endPoint = nodePoints[edge.targetId]
                            if (startPoint != null && endPoint != null) {
                                val line = Polyline(mapView)
                                line.addPoint(startPoint)
                                line.addPoint(endPoint)
                                line.outlinePaint.color = AndroidColor.argb(128, 255, 69, 0)
                                line.outlinePaint.strokeWidth = 5f
                                mapView.overlays.add(line)
                            }
                        }

                        // Re-attach persistent MyLocation overlay without tearing down GPS listener
                        if (myLocationOverlay != null) {
                            if (!myLocationOverlay.isMyLocationEnabled) {
                                myLocationOverlay.enableMyLocation()
                            }
                            mapView.overlays.add(myLocationOverlay)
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
                            text = "Location permission needed for live GPS dot",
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
                        .semantics { contentDescription = "Center map on my location" },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ) {
                    Icon(Icons.Default.MyLocation, contentDescription = "My Location")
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
                        text = "Peers: ${uiState.nodes.size}",
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    
                    if (uiState.nodes.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            uiState.nodes.take(5).forEach { node ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .background(
                                                color = if (node.isDirect) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary,
                                                shape = CircleShape
                                            )
                                    )
                                    Text(
                                        text = node.name,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                            if (uiState.nodes.size > 5) {
                                Text(
                                    text = "and ${uiState.nodes.size - 5} more...",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (uiState.pendingMessagesCount > 0) {
                        Spacer(modifier = Modifier.height(12.dp))
                        MetricBadge(
                            text = "Pending: ${uiState.pendingMessagesCount}",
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
                        text = "Topology Filter",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    Text(
                        text = "Displaying nodes up to ${uiState.currentHopLimit} RF hops away.",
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Person, contentDescription = "Peer", tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        Spacer(modifier = Modifier.width(16.dp))
                        Column {
                            Text(
                                text = activeNode.name,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (activeNode.isDirect) "Direct Connection" else "${activeNode.hopCount} Hops Away",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (activeNode.isDirect) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(24.dp))
                    
                    NexusCard(elevation = 0.dp, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text("Details", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.height(8.dp))
                            
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Battery Level:", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("${activeNode.batteryLevel}%", fontWeight = FontWeight.Bold)
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Last Seen:", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("Just now", fontWeight = FontWeight.Bold)
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Coordinates:", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("${String.format("%.4f", activeNode.latitude)}, ${String.format("%.4f", activeNode.longitude)}", fontWeight = FontWeight.Bold)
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
internal fun MapTileStatusChip(
    offlineMapCount: Int,
    downloadProgressPct: Int?,
    hasNetwork: Boolean,
    onClick: () -> Unit
) {
    val (label, icon, borderColor, contentColor) = when {
        downloadProgressPct != null -> Quadruple(
            "Downloading $downloadProgressPct%",
            Icons.Default.Download,
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primary
        )
        offlineMapCount > 0 -> Quadruple(
            "Offline map ready ($offlineMapCount)",
            Icons.Default.OfflinePin,
            MaterialTheme.colorScheme.tertiary,
            MaterialTheme.colorScheme.tertiary
        )
        hasNetwork -> Quadruple(
            "Using online tiles",
            Icons.Default.Public,
            MaterialTheme.colorScheme.outline,
            MaterialTheme.colorScheme.onSurfaceVariant
        )
        else -> Quadruple(
            "No map for this area",
            Icons.Default.CloudOff,
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.error
        )
    }

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .clickable(onClick = onClick)
            .semantics { contentDescription = "Map status: $label. Tap to manage offline maps." }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(18.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = contentColor
            )
        }
    }
}

@Composable
internal fun OutsideDownloadedAreaBanner(
    onRecenter: () -> Unit,
    onDownloadArea: () -> Unit
) {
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
                text = "Outside your downloaded map",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f, fill = false)
            )
            TextButton(
                onClick = onRecenter,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Re-center")
            }
            TextButton(
                onClick = onDownloadArea,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Download")
            }
        }
    }
}

@Composable
internal fun MapWarningBanner(
    text: String,
    actionLabel: String?,
    onAction: (() -> Unit)?
) {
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
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.semantics { contentDescription = "Map data copyright OpenStreetMap contributors" }
    ) {
        Text(
            text = "© OpenStreetMap contributors",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

private fun applyTileSourceFromDisk(
    mapView: MapView,
    ctx: Context,
    previousSig: String
): Triple<String, Int, GeoPoint?> {
    val mapDir = File(ctx.filesDir, "offline_maps")
    val mapFiles = (mapDir.listFiles { file ->
        file.name.endsWith(".map") && MapDataManager.isValidMapsforgeFile(file)
    } ?: emptyArray()).sortedBy { it.name }.toTypedArray()

    val newSig = mapFiles.joinToString("|") { "${it.name}:${it.length()}:${it.lastModified()}" }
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
