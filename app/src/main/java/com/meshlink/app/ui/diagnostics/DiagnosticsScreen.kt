package com.meshlink.app.ui.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.meshlink.app.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(viewModel: DiagnosticsViewModel = hiltViewModel(), onBackClick: () -> Unit) {
    val uiState by viewModel.uiState.collectAsState()
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshEnvironment()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.diag_title), fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refreshEnvironment() }) {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.diag_refresh_cd))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text(
                    stringResource(R.string.diag_section_identity),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            item {
                val unnamedStr = stringResource(R.string.diag_unnamed)
                DiagnosticCard(
                    title = stringResource(R.string.diag_local_device),
                    value = stringResource(
                        R.string.diag_local_device_val,
                        uiState.localDisplayName.ifBlank { unnamedStr },
                        uiState.localDeviceId.ifBlank { "-" }
                    ),
                    icon = Icons.Filled.Info,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            item {
                DiagnosticCard(
                    title = stringResource(R.string.diag_adv_disc),
                    value = stringResource(
                        R.string.diag_adv_disc_val,
                        boolLabel(uiState.isAdvertising),
                        boolLabel(uiState.isDiscovering),
                        uiState.scanStrategyName
                    ),
                    icon = Icons.Filled.WifiTethering,
                    color = if (uiState.isAdvertising || uiState.isDiscovering) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.outline
                    }
                )
            }
            item {
                DiagnosticCard(
                    title = stringResource(R.string.diag_conn_topo),
                    value = stringResource(
                        R.string.diag_conn_topo_val,
                        uiState.activeConnections,
                        uiState.knownNodesCount,
                        uiState.totalLinks,
                        uiState.pendingMessagesCount
                    ),
                    icon = Icons.Filled.NetworkCheck,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            item {
                DiagnosticCard(
                    title = stringResource(R.string.diag_sos_counters),
                    value = stringResource(
                        R.string.diag_sos_counters_val,
                        uiState.messagesSentCount,
                        uiState.messagesReceivedCount
                    ),
                    icon = Icons.Filled.Storage,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            item {
                DiagnosticCard(
                    title = stringResource(R.string.diag_last_sos_summary),
                    value = uiState.lastReceivedSosSummary ?: stringResource(R.string.diag_none_yet),
                    icon = Icons.Filled.Info,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            item {
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.diag_env_perms),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            item {
                val env = uiState.environmentStatus
                val permsSummary = if (env.allPermissionsGranted) {
                    stringResource(R.string.diag_perms_ok)
                } else {
                    stringResource(R.string.diag_perms_missing, env.missingPermissions.joinToString { it.substringAfterLast('.') })
                }
                DiagnosticCard(
                    title = stringResource(R.string.diag_radios_gms),
                    value = stringResource(
                        R.string.diag_radios_gms_val,
                        boolLabel(env.bluetoothEnabled),
                        boolLabel(env.wifiEnabled),
                        boolLabel(env.locationEnabled),
                        boolLabel(env.playServicesAvailable),
                        boolLabel(env.ignoringBatteryOptimizations)
                    ),
                    icon = Icons.Filled.Info,
                    color = if (env.firstBlockingIssue == null) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                )
                Spacer(Modifier.height(8.dp))
                DiagnosticCard(
                    title = stringResource(R.string.diag_runtime_perms),
                    value = permsSummary,
                    icon = Icons.Filled.Info,
                    color = if (env.allPermissionsGranted) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                )
            }

            item {
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.diag_discovered_endpoints, uiState.discoveredEndpoints.size),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (uiState.discoveredEndpoints.isEmpty() && uiState.endpointStates.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.diag_no_endpoints),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                val allEndpointIds = (uiState.discoveredEndpoints.map { it.endpointId } + uiState.endpointStates.keys).distinct()
                items(allEndpointIds) { epId ->
                    val peerFallback = stringResource(R.string.diag_peer_fallback)
                    val name = uiState.discoveredEndpoints.firstOrNull { it.endpointId == epId }?.name ?: peerFallback
                    val stateLabel = when (val st = uiState.endpointStates[epId]) {
                        com.meshlink.app.domain.model.ConnectionState.DISCOVERED -> stringResource(R.string.diag_state_discovered)
                        null -> stringResource(R.string.diag_state_idle)
                        else -> st.name
                    }
                    val sas = uiState.sasTokens[epId]?.let { stringResource(R.string.diag_sas_suffix, it) } ?: ""
                    DiagnosticCard(
                        title = stringResource(R.string.diag_local_device_val, name, epId),
                        value = "$stateLabel$sas",
                        icon = Icons.Filled.WifiTethering,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }

            item {
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.diag_recent_errors, uiState.recentErrors.size),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (uiState.recentErrors.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.diag_no_errors),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(uiState.recentErrors.reversed()) { err ->
                    val ts = timeFormatter.format(Date(err.timestampMs))
                    Text(
                        text = stringResource(R.string.diag_error_line, ts, err.code.name, err.userMessage),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            item {
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.diag_structured_logs, uiState.recentLogs.size),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            items(uiState.recentLogs.reversed()) { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun boolLabel(flag: Boolean): String = stringResource(if (flag) R.string.common_on else R.string.common_off)

@Composable
fun DiagnosticCard(title: String, value: String, icon: ImageVector, color: Color) {
    com.meshlink.app.ui.components.TacticalCard(
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .padding(14.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(28.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    value,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}
