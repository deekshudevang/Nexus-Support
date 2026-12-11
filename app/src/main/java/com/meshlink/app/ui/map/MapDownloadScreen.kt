package com.meshlink.app.ui.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.meshlink.app.R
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
fun MapDownloadScreen(onNavigateBack: () -> Unit, viewModel: MapDownloadViewModel = hiltViewModel()) {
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
            title = { Text(stringResource(R.string.map_mobile_data_title), fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    stringResource(R.string.map_mobile_data_desc, meteredPrompt.estimatedMb)
                )
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmMeteredDownload() },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.map_download_now))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.dismissMeteredDownload() },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.map_wait_wifi))
                }
            }
        )
    }

    val deleteTarget = pendingDeleteRegion
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteRegion = null },
            title = { Text(stringResource(R.string.map_delete_title), fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    stringResource(R.string.map_delete_desc, deleteTarget.displayName, formatFileSize(deleteTarget.sizeBytes))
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
                    Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.onError)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteRegion = null },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.common_cancel))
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
                title = { Text(stringResource(R.string.map_offline_title), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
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
                            contentDescription = stringResource(R.string.map_privacy_cd),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(R.string.map_privacy_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.map_privacy_desc),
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
                            text = stringResource(R.string.map_area_radius, radiusKm),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.map_est_size, estimatedSizeMb),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        val radiusCd = stringResource(R.string.map_radius_cd, radiusKm)
                        Slider(
                            value = radiusKm.toFloat(),
                            onValueChange = { onRadiusChange(it.roundToInt()) },
                            valueRange = MapGridSnapper.MIN_RADIUS_KM.toFloat()..MapGridSnapper.MAX_RADIUS_KM.toFloat(),
                            steps = MapGridSnapper.MAX_RADIUS_KM - MapGridSnapper.MIN_RADIUS_KM - 1,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics {
                                    contentDescription = radiusCd
                                }
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(stringResource(R.string.map_5km), style = MaterialTheme.typography.labelSmall)
                            Text(stringResource(R.string.map_20km_default), style = MaterialTheme.typography.labelSmall)
                            Text(stringResource(R.string.map_30km_max), style = MaterialTheme.typography.labelSmall)
                        }

                        if (customCenter != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.map_custom_cell,
                                        MapGridSnapper.snapToCell(customCenter.first, customCenter.second)
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                TextButton(
                                    onClick = onClearCustomCenter,
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text(stringResource(R.string.map_use_current_gps))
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
                            Text(stringResource(R.string.map_download_my_area), fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = onOpenCenterPicker,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.LocationOn, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.map_choose_center))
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
                                Text(
                                    stringResource(R.string.map_auto_download),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    stringResource(R.string.map_auto_download_desc),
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
                                Text(
                                    stringResource(R.string.map_wifi_only),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    stringResource(R.string.map_wifi_only_desc),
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
                                Text(
                                    stringResource(R.string.map_storage_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Text(
                                stringResource(R.string.map_storage_used, formatFileSize(storageUsedBytes), cacheMaxMb),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        LinearProgressIndicator(
                            progress = { ratio },
                            modifier = Modifier.fillMaxWidth().height(6.dp)
                        )
                        if (availableBytes != Long.MAX_VALUE) {
                            Text(
                                text = stringResource(R.string.map_free_space, formatFileSize(availableBytes)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item {
                Text(
                    text = stringResource(R.string.map_downloaded_areas, regions.size),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (regions.isEmpty()) {
                item {
                    NexusCard(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.map_empty_areas, radiusKm),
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
                    text = stringResource(R.string.map_india_zones),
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
                    text = stringResource(R.string.map_attribution_odbl),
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
                        text = stringResource(R.string.map_region_meta, region.cellId, formatFileSize(region.sizeBytes), dateLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val chipStatusText = when (effectiveStatus) {
                    "DOWNLOADING" -> stringResource(R.string.map_region_status_downloading)
                    "PAUSED" -> stringResource(R.string.map_region_status_paused)
                    "READY" -> stringResource(R.string.map_region_status_ready)
                    "FAILED" -> stringResource(R.string.disc_status_failed)
                    else -> effectiveStatus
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
                    label = { Text(chipStatusText) }
                )
            }

            if (liveState is DownloadState.Downloading) {
                val pct = (liveState.progress * 100).toInt().coerceIn(0, 100)
                LinearProgressIndicator(
                    progress = { liveState.progress },
                    modifier = Modifier.fillMaxWidth().height(6.dp)
                )
                Text(
                    text = stringResource(
                        R.string.map_progress_bytes,
                        pct,
                        formatFileSize(liveState.downloadedBytes),
                        formatFileSize(liveState.totalBytes)
                    ),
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
                        Text(stringResource(R.string.map_pause))
                    }
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.Default.Cancel, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.common_cancel))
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
                        Text(stringResource(if (effectiveStatus == "READY") R.string.map_update else R.string.map_resume_btn))
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                val deleteRegionCd = stringResource(R.string.map_delete_region_cd, region.displayName)
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { contentDescription = deleteRegionCd }
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = stringResource(R.string.common_delete),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun CenterPickerDialog(initialCenter: Pair<Double, Double>?, onDismiss: () -> Unit, onSelectCenter: (Double, Double) -> Unit) {
    var latText by remember { mutableStateOf((initialCenter?.first ?: 12.9716).toString()) }
    var lonText by remember { mutableStateOf((initialCenter?.second ?: 77.5946).toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.map_choose_center_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    stringResource(R.string.map_choose_center_hint),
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
                    label = { Text(stringResource(R.string.map_lat_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = lonText,
                    onValueChange = { lonText = it },
                    label = { Text(stringResource(R.string.map_lon_label)) },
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
                Text(stringResource(R.string.map_use_this_area))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

@Composable
fun MapRegionItem(region: MapRegion, state: DownloadState, onDownloadClick: () -> Unit) {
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
                                contentDescription = stringResource(R.string.map_download_region_cd, region.name),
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
                            contentDescription = stringResource(R.string.map_downloaded_cd),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            if (state is DownloadState.Error) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.map_failed_msg, state.message),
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
