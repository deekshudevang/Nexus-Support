package com.meshlink.app.ui.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.meshlink.app.data.local.entity.OfflineMapRegionEntity
import com.meshlink.app.domain.map.MapGridSnapper
import com.meshlink.app.map.DownloadState
import com.meshlink.app.map.MapRegion
import com.meshlink.app.ui.components.NexusCard
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private data class QuickCenterPreset(val label: String, val lat: Double, val lon: Double)

private val INDIA_CENTER_PRESETS = listOf(
    QuickCenterPreset("Bengaluru", 12.9716, 77.5946),
    QuickCenterPreset("New Delhi", 28.6139, 77.2090),
    QuickCenterPreset("Mumbai", 19.0760, 72.8777),
    QuickCenterPreset("Chennai", 13.0827, 80.2707),
    QuickCenterPreset("Hyderabad", 17.3850, 78.4867),
    QuickCenterPreset("Kolkata", 22.5726, 88.3639)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapDownloadScreen(
    onNavigateBack: () -> Unit,
    viewModel: MapDownloadViewModel = hiltViewModel()
) {
    val regions by viewModel.regions.collectAsState()
    val downloadStates by viewModel.downloadStates.collectAsState()
    val autoDownload by viewModel.autoDownloadEnabled.collectAsState()
    val wifiOnly by viewModel.wifiOnly.collectAsState()
    val radiusKm by viewModel.radiusKm.collectAsState()
    val estimatedSizeMb by viewModel.estimatedSizeMb.collectAsState()
    val storageUsedBytes by viewModel.storageUsedBytes.collectAsState()
    val availableBytes by viewModel.availableStorageBytes.collectAsState()
    val cacheMaxMb by viewModel.cacheMaxMb.collectAsState()
    val customCenter by viewModel.customCenter.collectAsState()
    val pendingMeteredPrompt by viewModel.pendingMeteredPrompt.collectAsState()
    val statusMessage by viewModel.statusMessage.collectAsState()

    var showCenterPicker by remember { mutableStateOf(false) }
    var pendingDeleteRegion by remember { mutableStateOf<OfflineMapRegionEntity?>(null) }

    LaunchedEffect(regions.size) {
        viewModel.refreshStorageStats()
    }

    MapDownloadContent(
        regions = regions,
        fallbackRegions = viewModel.availableRegions,
        downloadStates = downloadStates,
        autoDownload = autoDownload,
        wifiOnly = wifiOnly,
        radiusKm = radiusKm,
        estimatedSizeMb = estimatedSizeMb,
        storageUsedBytes = storageUsedBytes,
        availableBytes = availableBytes,
        cacheMaxMb = cacheMaxMb,
        customCenter = customCenter,
        statusMessage = statusMessage,
        isFallbackDownloaded = { viewModel.isDownloaded(it) },
        onNavigateBack = onNavigateBack,
        onRadiusChange = viewModel::setRadiusKm,
        onAutoDownloadChange = viewModel::setAutoDownload,
        onWifiOnlyChange = viewModel::setWifiOnly,
        onDownloadMyArea = { viewModel.downloadMyArea() },
        onOpenCenterPicker = { showCenterPicker = true },
        onClearCustomCenter = { viewModel.setCustomCenter(null, null) },
        onPauseRegion = viewModel::pauseDownload,
        onResumeRegion = viewModel::resumeRegion,
        onCancelRegion = viewModel::cancelDownload,
        onRequestDeleteRegion = { pendingDeleteRegion = it },
        onDownloadFallbackZone = { viewModel.startDownload(it) }
    )

    if (showCenterPicker) {
        CenterPickerDialog(
            initialCenter = customCenter,
            onDismiss = { showCenterPicker = false },
            onSelectCenter = { lat, lon ->
                viewModel.setCustomCenter(lat, lon)
                showCenterPicker = false
            }
        )
    }

    val meteredPrompt = pendingMeteredPrompt
    if (meteredPrompt != null) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissMeteredDownload() },
            title = { Text("Download on Mobile Data?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "You are on a metered mobile connection. Estimated offline map size is ~${meteredPrompt.estimatedMb} MB."
                )
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmMeteredDownload() },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Download Now")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.dismissMeteredDownload() },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Wait for Wi-Fi")
                }
            }
        )
    }

    val deleteTarget = pendingDeleteRegion
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteRegion = null },
            title = { Text("Delete Offline Map?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Remove \"${deleteTarget.displayName}\" (${formatFileSize(deleteTarget.sizeBytes)}) from local storage?"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteRegion(deleteTarget.id)
                        pendingDeleteRegion = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.onError)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteRegion = null },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapDownloadContent(
    regions: List<OfflineMapRegionEntity>,
    fallbackRegions: List<MapRegion>,
    downloadStates: Map<String, DownloadState>,
    autoDownload: Boolean,
    wifiOnly: Boolean,
    radiusKm: Int,
    estimatedSizeMb: Int,
    storageUsedBytes: Long,
    availableBytes: Long,
    cacheMaxMb: Int,
    customCenter: Pair<Double, Double>?,
    statusMessage: String?,
    isFallbackDownloaded: (String) -> Boolean,
    onNavigateBack: () -> Unit,
    onRadiusChange: (Int) -> Unit,
    onAutoDownloadChange: (Boolean) -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onDownloadMyArea: () -> Unit,
    onOpenCenterPicker: () -> Unit,
    onClearCustomCenter: () -> Unit,
    onPauseRegion: (String) -> Unit,
    onResumeRegion: (OfflineMapRegionEntity) -> Unit,
    onCancelRegion: (String) -> Unit,
    onRequestDeleteRegion: (OfflineMapRegionEntity) -> Unit,
    onDownloadFallbackZone: (MapRegion) -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Offline Maps", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)
        ) {
            item {
                // Privacy notice
                NexusCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Default.PrivacyTip,
                            contentDescription = "Privacy protected",
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Location Privacy Guarantee",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Only your snapped ~9 km grid cell and radius (5-30 km) leave this phone. Exact GPS coordinates are never sent or logged.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item {
                // Primary My Area Controls
                NexusCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "Your Area Map (${radiusKm} km radius)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Estimated size: ~$estimatedSizeMb MB • Cached offline for Airplane Mode.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Slider(
                            value = radiusKm.toFloat(),
                            onValueChange = { onRadiusChange(it.roundToInt()) },
                            valueRange = MapGridSnapper.MIN_RADIUS_KM.toFloat()..MapGridSnapper.MAX_RADIUS_KM.toFloat(),
                            steps = MapGridSnapper.MAX_RADIUS_KM - MapGridSnapper.MIN_RADIUS_KM - 1,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics {
                                    contentDescription = "Map download radius $radiusKm kilometers"
                                }
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("5 km", style = MaterialTheme.typography.labelSmall)
                            Text("20 km (Default)", style = MaterialTheme.typography.labelSmall)
                            Text("30 km max", style = MaterialTheme.typography.labelSmall)
                        }

                        if (customCenter != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Custom cell: ${MapGridSnapper.snapToCell(customCenter.first, customCenter.second)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                TextButton(
                                    onClick = onClearCustomCenter,
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text("Use Current GPS")
                                }
                            }
                        }

                        Button(
                            onClick = onDownloadMyArea,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Download my area", fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = onOpenCenterPicker,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.LocationOn, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Choose center on map")
                        }

                        HorizontalDivider()

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Auto-download my area", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "Automatically prepares a 20 km map near home and refreshes monthly",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = autoDownload, onCheckedChange = onAutoDownloadChange)
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Wi-Fi only", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "Pause automatic downloads on metered cellular data",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = wifiOnly, onCheckedChange = onWifiOnlyChange)
                        }
                    }
                }
            }

            item {
                AnimatedVisibility(visible = !statusMessage.isNullOrBlank()) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                            Text(
                                text = statusMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }

            item {
                // Storage used bar
                NexusCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val maxBytes = (cacheMaxMb.toLong() * 1024L * 1024L).coerceAtLeast(1L)
                        val ratio = (storageUsedBytes.toFloat() / maxBytes.toFloat()).coerceIn(0f, 1f)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Storage, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text("Offline Map Storage", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            }
                            Text(
                                "${formatFileSize(storageUsedBytes)} / $cacheMaxMb MB",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        LinearProgressIndicator(
                            progress = { ratio },
                            modifier = Modifier.fillMaxWidth().height(6.dp)
                        )
                        if (availableBytes != Long.MAX_VALUE) {
                            Text(
                                text = "Device free space: ${formatFileSize(availableBytes)} (oldest unused regions auto-evict above limit)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item {
                Text(
                    text = "Downloaded & Active Areas (${regions.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (regions.isEmpty()) {
                item {
                    NexusCard(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "No area maps saved yet. Tap \"Download my area\" above to cache a ${radiusKm} km map for offline use.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(regions, key = { it.id }) { region ->
                    val state = downloadStates[region.id]
                    AreaRegionCard(
                        region = region,
                        liveState = state,
                        onPause = { onPauseRegion(region.id) },
                        onResume = { onResumeRegion(region) },
                        onCancel = { onCancelRegion(region.id) },
                        onDelete = { onRequestDeleteRegion(region) }
                    )
                }
            }

            item {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "India Fallback Zones (Manual / Large Area)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            items(fallbackRegions, key = { it.id }) { zone ->
                val state = downloadStates[zone.id]
                    ?: if (isFallbackDownloaded(zone.id)) DownloadState.Success else DownloadState.Idle
                MapRegionItem(
                    region = zone,
                    state = state,
                    onDownloadClick = { onDownloadFallbackZone(zone) }
                )
            }

            item {
                Text(
                    text = "Map data © OpenStreetMap contributors (ODbL). Rendered on-device via Mapsforge 0.20.0.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun AreaRegionCard(
    region: OfflineMapRegionEntity,
    liveState: DownloadState?,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    val effectiveStatus = when (liveState) {
        is DownloadState.Downloading -> "DOWNLOADING"
        is DownloadState.Paused -> "PAUSED"
        is DownloadState.Success -> "READY"
        is DownloadState.Error -> "FAILED"
        else -> region.status
    }
    NexusCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(region.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    val dateLabel = remember(region.updatedAt) {
                        SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(region.updatedAt * 1000L))
                    }
                    Text(
                        text = "${region.cellId} • ${formatFileSize(region.sizeBytes)} • $dateLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                AssistChip(
                    onClick = {},
                    enabled = false,
                    leadingIcon = {
                        Icon(
                            imageVector = when (effectiveStatus) {
                                "READY" -> Icons.Default.CheckCircle
                                "FAILED" -> Icons.Default.ErrorOutline
                                else -> Icons.Default.Download
                            },
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = { Text(effectiveStatus) }
                )
            }

            if (liveState is DownloadState.Downloading) {
                val pct = (liveState.progress * 100).toInt().coerceIn(0, 100)
                LinearProgressIndicator(
                    progress = { liveState.progress },
                    modifier = Modifier.fillMaxWidth().height(6.dp)
                )
                Text(
                    text = "$pct% (${formatFileSize(liveState.downloadedBytes)} / ${formatFileSize(liveState.totalBytes)})",
                    style = MaterialTheme.typography.labelSmall
                )
            }

            if (effectiveStatus == "FAILED" && !region.errorMessage.isNullOrBlank()) {
                Text(
                    text = region.errorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (effectiveStatus == "DOWNLOADING" || effectiveStatus == "QUEUED" || effectiveStatus == "BUILDING") {
                    OutlinedButton(
                        onClick = onPause,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.Default.Pause, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Pause")
                    }
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.Default.Cancel, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Cancel")
                    }
                } else {
                    OutlinedButton(
                        onClick = onResume,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(
                            imageVector = if (effectiveStatus == "READY") Icons.Default.Refresh else Icons.Default.PlayArrow,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (effectiveStatus == "READY") "Update" else "Resume")
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { contentDescription = "Delete ${region.displayName}" }
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun CenterPickerDialog(
    initialCenter: Pair<Double, Double>?,
    onDismiss: () -> Unit,
    onSelectCenter: (Double, Double) -> Unit
) {
    var latText by remember { mutableStateOf((initialCenter?.first ?: 12.9716).toString()) }
    var lonText by remember { mutableStateOf((initialCenter?.second ?: 77.5946).toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose Area Center", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Pick a preset city or enter approximate coordinates (snapped locally to ~9 km grid cell):",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    INDIA_CENTER_PRESETS.take(3).forEach { preset ->
                        FilterChip(
                            selected = false,
                            onClick = {
                                latText = preset.lat.toString()
                                lonText = preset.lon.toString()
                            },
                            label = { Text(preset.label) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    INDIA_CENTER_PRESETS.drop(3).forEach { preset ->
                        FilterChip(
                            selected = false,
                            onClick = {
                                latText = preset.lat.toString()
                                lonText = preset.lon.toString()
                            },
                            label = { Text(preset.label) }
                        )
                    }
                }
                OutlinedTextField(
                    value = latText,
                    onValueChange = { latText = it },
                    label = { Text("Latitude (-85..85)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = lonText,
                    onValueChange = { lonText = it },
                    label = { Text("Longitude (-180..180)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val lat = latText.toDoubleOrNull()?.coerceIn(-85.0, 85.0) ?: 12.9716
                    val lon = lonText.toDoubleOrNull()?.coerceIn(-180.0, 180.0) ?: 77.5946
                    onSelectCenter(lat, lon)
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Use This Area")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun MapRegionItem(
    region: MapRegion,
    state: DownloadState,
    onDownloadClick: () -> Unit
) {
    NexusCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = region.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = formatFileSize(region.sizeBytes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                when (state) {
                    is DownloadState.Idle, is DownloadState.Error, is DownloadState.Paused -> {
                        IconButton(
                            onClick = onDownloadClick,
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = "Download ${region.name}",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    is DownloadState.Downloading -> {
                        CircularProgressIndicator(
                            progress = { state.progress },
                            modifier = Modifier.size(24.dp),
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 3.dp
                        )
                    }
                    is DownloadState.Success -> {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "Downloaded",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            if (state is DownloadState.Error) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Failed: ${state.message}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else if (state is DownloadState.Downloading) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { state.progress },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0.0 MB"
    val mb = bytes / (1024 * 1024).toDouble()
    return String.format(Locale.US, "%.1f MB", mb)
}
