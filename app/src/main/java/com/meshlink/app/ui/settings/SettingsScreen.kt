package com.meshlink.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.meshlink.app.BuildConfig
import com.meshlink.app.R
import com.meshlink.app.crypto.storage.KeystoreSecurityMonitor
import com.meshlink.app.domain.model.HardwareSosGesture
import com.meshlink.app.domain.model.PowerOperationMode
import com.meshlink.app.ui.components.KeystoreDegradationBanner
import com.meshlink.app.ui.components.NexusCard
import com.meshlink.app.ui.sos.LockScreenSosActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBackClick: () -> Unit,
    onDiagnosticsClick: () -> Unit,
    onDebugDashboardClick: () -> Unit = {},
    onAdminDashboardClick: () -> Unit = {},
    onOfflineMapsClick: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val useMeshtastic by viewModel.useMeshtastic.collectAsState()
    val useNearby by viewModel.useNearby.collectAsState()
    val batteryOptimization by viewModel.batteryOptimization.collectAsState()
    val crashReportingOptIn by viewModel.crashReportingOptIn.collectAsState()

    val isMasterPaused by viewModel.isMasterScanningPaused.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = stringResource(R.string.settings_hw_section),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )

            NexusCard(
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_wifi_mesh),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.settings_wifi_mesh_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = useNearby,
                        onCheckedChange = { viewModel.setUseNearby(it) }
                    )
                }
            }

            NexusCard(
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_lora_mesh),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.settings_lora_mesh_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = useMeshtastic,
                        onCheckedChange = { viewModel.setUseMeshtastic(it) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.settings_battery_section),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )

            NexusCard(
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_battery_opt),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.settings_battery_opt_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = batteryOptimization,
                        onCheckedChange = { viewModel.setBatteryOptimization(it) }
                    )
                }
            }
            NexusCard(
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_pause_mesh),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.settings_pause_mesh_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = isMasterPaused,
                        onCheckedChange = { viewModel.toggleMasterScanning(it) }
                    )
                }
            }

            val powerMode by viewModel.powerOperationMode.collectAsState()
            NexusCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.settings_power_mode_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val options = listOf(
                            PowerOperationMode.BALANCED to R.string.settings_power_balanced,
                            PowerOperationMode.BATTERY_SAVER to R.string.settings_power_saver,
                            PowerOperationMode.SOS_ONLY to R.string.settings_power_sos_only
                        )
                        options.forEach { (mode, labelRes) ->
                            FilterChip(
                                selected = powerMode == mode,
                                onClick = { viewModel.setPowerOperationMode(mode) },
                                label = { Text(stringResource(labelRes), maxLines = 1) },
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            val settingsContext = LocalContext.current
            val hwGesture by viewModel.hardwareSosGesture.collectAsState()
            val cancelWindowSec by viewModel.sosCancelWindowSec.collectAsState()
            Text(
                text = stringResource(R.string.settings_quick_sos_section),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            NexusCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.settings_hw_gesture_label),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            HardwareSosGesture.DISABLED to R.string.settings_gesture_off,
                            HardwareSosGesture.TRIPLE_VOLUME_DOWN to R.string.settings_gesture_triple,
                            HardwareSosGesture.VOLUME_CHORD to R.string.settings_gesture_chord
                        ).forEach { (gesture, labelRes) ->
                            FilterChip(
                                selected = hwGesture == gesture,
                                onClick = { viewModel.setHardwareSosGesture(gesture) },
                                label = { Text(stringResource(labelRes), maxLines = 1) },
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.settings_cancel_window_label, cancelWindowSec),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = cancelWindowSec.toFloat(),
                        onValueChange = { viewModel.setSosCancelWindowSec(it.toInt()) },
                        valueRange = 3f..15f,
                        steps = 11
                    )
                    OutlinedButton(
                        onClick = {
                            settingsContext.startActivity(
                                android.content.Intent(settingsContext, LockScreenSosActivity::class.java)
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(stringResource(R.string.settings_open_lock_sos))
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.settings_offline_maps_section),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )

            NexusCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_20km_maps),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.settings_20km_maps_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = onOfflineMapsClick,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(stringResource(R.string.settings_manage))
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            val themeMode by viewModel.themeMode.collectAsState()
            Text(
                text = stringResource(R.string.settings_theme_section),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            NexusCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.settings_theme_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        com.meshlink.app.domain.model.ThemeMode.entries.forEach { mode ->
                            val selected = themeMode == mode
                            val label = when (mode) {
                                com.meshlink.app.domain.model.ThemeMode.DARK -> stringResource(R.string.settings_theme_dark)
                                com.meshlink.app.domain.model.ThemeMode.LIGHT -> stringResource(R.string.settings_theme_light)
                                com.meshlink.app.domain.model.ThemeMode.SUNLIGHT -> stringResource(R.string.settings_theme_sunlight)
                            }
                            if (selected) {
                                Button(
                                    onClick = { viewModel.setThemeMode(mode) },
                                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text(label, fontWeight = FontWeight.Bold)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { viewModel.setThemeMode(mode) },
                                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text(label)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            val isAiEnabled by viewModel.isAiEnabled.collectAsState()
            val aiState by viewModel.aiState.collectAsState()

            Text(
                text = stringResource(R.string.settings_ai_section),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )

            NexusCard(
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_ai_enable),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.settings_ai_status_desc, aiState.name),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isAiEnabled,
                            onCheckedChange = { viewModel.toggleAiEnabled(it) }
                        )
                    }

                    val importStatus by viewModel.importStatus.collectAsState()
                    val modelPickerLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
                    ) { uri ->
                        if (uri != null) {
                            viewModel.importModel(uri)
                        }
                    }

                    val pendingHash by viewModel.pendingHashConfirmation.collectAsState()
                    if (pendingHash != null) {
                        AlertDialog(
                            onDismissRequest = { viewModel.cancelPendingModelHash() },
                            title = { Text(stringResource(R.string.settings_model_verify_title), fontWeight = FontWeight.Bold) },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(stringResource(R.string.settings_checksum_label))
                                    Text(
                                        text = pendingHash!!,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_checksum_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            },
                            confirmButton = {
                                Button(onClick = { viewModel.confirmPendingModelHash() }) {
                                    Text(stringResource(R.string.settings_confirm_load))
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { viewModel.cancelPendingModelHash() }) {
                                    Text(stringResource(R.string.disc_reject))
                                }
                            }
                        )
                    }

                    if (importStatus != null) {
                        Text(
                            text = importStatus!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    val dlProgress by viewModel.modelDownloadProgress.collectAsState()
                    if (dlProgress != null) {
                        val p = dlProgress!!
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(
                                    R.string.settings_downloading_pct,
                                    p.modelId,
                                    p.percent,
                                    p.bytesDownloaded / 1024,
                                    p.totalBytes / 1024
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace
                            )
                            LinearProgressIndicator(
                                progress = { p.percent / 100f },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    viewModel.curatedModels.forEach { curated ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = curated.displayName,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(
                                        R.string.settings_model_meta,
                                        curated.sizeBytes / (1024 * 1024),
                                        curated.sha256Checksum.take(10)
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            OutlinedButton(
                                onClick = { viewModel.downloadCuratedModel(curated) },
                                enabled = dlProgress == null,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text(stringResource(R.string.common_download))
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                // Accept all binary containers (.litertlm, .task, .bin, octet-stream)
                                modelPickerLauncher.launch(
                                    arrayOf(
                                        "application/octet-stream",
                                        "application/*",
                                        "*/*"
                                    )
                                )
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.settings_import_saf), style = MaterialTheme.typography.labelMedium)
                        }

                        OutlinedButton(
                            onClick = { viewModel.clearAiData() },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Text(stringResource(R.string.settings_clear_ai), style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    val canRollback by viewModel.canRollback.collectAsState()
                    if (canRollback) {
                        OutlinedButton(
                            onClick = { viewModel.rollbackModel() },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary)
                        ) {
                            Text(
                                stringResource(R.string.settings_rollback_model),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    if (isAiEnabled) {
                        Button(
                            onClick = { viewModel.triggerAiKillSwitch() },

                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(
                                stringResource(R.string.settings_ai_kill_switch),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onError
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.settings_privacy_section),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )

            NexusCard(
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_crash_reporting),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.settings_crash_reporting_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = crashReportingOptIn,
                        onCheckedChange = { viewModel.setCrashReportingOptIn(it) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            val persistedUrl by viewModel.backendBaseUrl.collectAsState()
            val persistedKey by viewModel.gatewayKey.collectAsState()
            val syncTelemetry by viewModel.syncTelemetry.collectAsState()
            val pendingSosCount by viewModel.pendingSosCount.collectAsState()
            val connectionTestState by viewModel.connectionTestState.collectAsState()

            var urlInput by remember(persistedUrl) { mutableStateOf(persistedUrl) }
            var keyInput by remember(persistedKey) { mutableStateOf(persistedKey) }
            var showGatewayKey by remember { mutableStateOf(false) }

            Text(
                text = stringResource(R.string.settings_gateway_section),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )

            NexusCard(
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text(stringResource(R.string.settings_backend_url)) },
                        placeholder = { Text(stringResource(R.string.settings_backend_url_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it },
                        label = { Text(stringResource(R.string.settings_gateway_key_label)) },
                        singleLine = true,
                        visualTransformation = if (showGatewayKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showGatewayKey = !showGatewayKey }) {
                                Icon(
                                    imageVector = if (showGatewayKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                    contentDescription = stringResource(
                                        if (showGatewayKey) R.string.settings_hide_key else R.string.settings_show_key
                                    )
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { viewModel.saveAndTestConnection(urlInput, keyInput) },
                            enabled = connectionTestState !is ConnectionTestState.Testing,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    if (connectionTestState is ConnectionTestState.Testing) {
                                        R.string.settings_testing
                                    } else {
                                        R.string.settings_test_connection
                                    }
                                ),
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        OutlinedButton(
                            onClick = { viewModel.triggerManualSync() },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Filled.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_sync_now), fontWeight = FontWeight.SemiBold)
                        }
                    }

                    when (val state = connectionTestState) {
                        is ConnectionTestState.Success -> {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(
                                    Icons.Filled.CheckCircle,
                                    contentDescription = stringResource(R.string.settings_connected),
                                    tint = MaterialTheme.colorScheme.tertiary
                                )
                                Text(state.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                            }
                        }
                        is ConnectionTestState.Error -> {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(
                                    Icons.Filled.ErrorOutline,
                                    contentDescription = stringResource(R.string.settings_conn_error),
                                    tint = MaterialTheme.colorScheme.error
                                )
                                Text(state.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                        else -> Unit
                    }

                    HorizontalDivider()

                    val formatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
                    val neverLabel = stringResource(R.string.common_never)
                    val lastSuccessLabel = syncTelemetry.lastSyncSuccessMs?.let { formatter.format(Date(it)) } ?: neverLabel
                    val lastAttemptLabel = syncTelemetry.lastSyncAttemptMs?.let { formatter.format(Date(it)) } ?: neverLabel

                    Text(
                        text = stringResource(R.string.settings_pending_sos, pendingSosCount),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.settings_last_sync, lastSuccessLabel, lastAttemptLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!syncTelemetry.lastError.isNullOrBlank()) {
                        Text(
                            text = stringResource(R.string.settings_last_sync_error, syncTelemetry.lastError.orEmpty()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            Button(
                onClick = onAdminDashboardClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text(stringResource(R.string.settings_open_admin), fontWeight = FontWeight.Bold)
            }

            val keystoreStatus by KeystoreSecurityMonitor.status.collectAsState()
            Text(
                text = stringResource(R.string.settings_keystore_section),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            if (keystoreStatus.isDegraded) {
                KeystoreDegradationBanner(status = keystoreStatus)
            } else {
                NexusCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Filled.CheckCircle,
                            contentDescription = stringResource(R.string.settings_hw_keystore_cd),
                            tint = MaterialTheme.colorScheme.tertiary
                        )
                        Text(
                            text = stringResource(R.string.settings_hw_keystore_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            val appUpdateState by viewModel.appUpdateState.collectAsState()
            AppVersionUpdateSection(
                updateState = appUpdateState,
                onCheckForUpdate = { viewModel.checkForAppUpdate() }
            )

            if (BuildConfig.DEBUG) {
                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = stringResource(R.string.settings_debug_section),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )

                Button(
                    onClick = onDiagnosticsClick,
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.tertiary)
                ) {
                    Text(stringResource(R.string.settings_view_diag), fontWeight = FontWeight.Bold)
                }

                Spacer(modifier = Modifier.height(8.dp))

                Button(
                    onClick = onDebugDashboardClick,
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(stringResource(R.string.settings_view_qa), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onError)
                }
            }
        }
    }
}
