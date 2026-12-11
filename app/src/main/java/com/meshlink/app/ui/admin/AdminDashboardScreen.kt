package com.meshlink.app.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meshlink.app.R
import com.meshlink.app.data.remote.IncidentStatusChainDto
import com.meshlink.app.data.remote.ResponderDto
import com.meshlink.app.ui.components.EmptyStateView
import com.meshlink.app.ui.components.NexusCard
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminDashboardScreen(onNavigateBack: () -> Unit, viewModel: AdminDashboardViewModel = hiltViewModel()) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val incidents by viewModel.incidents.collectAsStateWithLifecycle()
    val pendingLocalCount by viewModel.pendingLocalSyncCount.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var usernameInput by remember { mutableStateOf("operator") }
    var secretInput by remember { mutableStateOf("") }
    var assignTargetIncidentId by remember { mutableStateOf<String?>(null) }
    var reassignMode by remember { mutableStateOf(false) }
    var closeTargetIncidentId by remember { mutableStateOf<String?>(null) }
    var closeNotesInput by remember { mutableStateOf("") }
    var showCreateUserDialog by remember { mutableStateOf(false) }
    var auditFilterInput by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.admin_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (uiState.isAuthenticated) {
                                stringResource(R.string.admin_cloud_connected, uiState.operatorRole ?: "operator")
                            } else {
                                stringResource(R.string.admin_offline_queue_mode)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                },
                actions = {
                    if (uiState.isAuthenticated) {
                        IconButton(
                            onClick = { viewModel.refreshCloudData() },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.admin_refresh_cd))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!uiState.isAuthenticated) {
                item {
                    NexusCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = stringResource(R.string.admin_signin_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.admin_signin_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedTextField(
                                value = usernameInput,
                                onValueChange = { usernameInput = it },
                                label = { Text(stringResource(R.string.admin_username_label)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = secretInput,
                                onValueChange = { secretInput = it },
                                label = { Text(stringResource(R.string.admin_token_label)) },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = { viewModel.signInAndLoad(usernameInput, secretInput) },
                                enabled = !uiState.isLoading && secretInput.isNotBlank(),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text(
                                    stringResource(if (uiState.isLoading) R.string.admin_connecting else R.string.admin_connect_btn),
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            if (uiState.hasSavedSession) {
                                OutlinedButton(
                                    onClick = {
                                        BiometricUnlockHelper.authenticateIfEnrolled(
                                            context = context,
                                            onAuthenticated = { viewModel.unlockSavedSession() },
                                            onError = { errMsg -> viewModel.onBiometricUnlockFailed(errMsg) }
                                        )
                                    },
                                    enabled = !uiState.isLoading,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text(stringResource(R.string.admin_unlock_session, uiState.savedSessionUsername ?: "operator"))
                                }
                            }
                        }
                    }
                }
            }

            uiState.errorMessage?.let { err ->
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                }
            }

            uiState.actionBanner?.let { banner ->
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
                            Text(banner, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
                        }
                    }
                }
            }

            // System Health Summary Card
            item {
                NexusCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                val isDbOk = uiState.health?.databaseStatus == "ok"
                                Icon(
                                    imageVector = if (isDbOk) Icons.Default.CloudDone else Icons.Default.CloudOff,
                                    contentDescription = stringResource(
                                        if (isDbOk) {
                                            R.string.admin_db_connected_cd
                                        } else {
                                            R.string.admin_db_disconnected_cd
                                        }
                                    ),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    stringResource(R.string.admin_system_health),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            if (uiState.isAuthenticated) {
                                OutlinedButton(
                                    onClick = { viewModel.signOut() },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text(stringResource(R.string.admin_sign_out))
                                }
                            }
                        }

                        val h = uiState.health
                        if (h != null) {
                            Text(
                                text = stringResource(
                                    R.string.admin_health_line1,
                                    h.backendStatus.uppercase(),
                                    h.databaseStatus.uppercase(),
                                    h.websocketSubscribers
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = stringResource(
                                    R.string.admin_health_line2,
                                    h.outboxQueueSize,
                                    h.devices.size,
                                    pendingLocalCount
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            h.lastError?.let { lastErr ->
                                Text(
                                    text = stringResource(R.string.admin_last_error, lastErr.source, lastErr.message),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        } else {
                            Text(
                                text = stringResource(R.string.admin_local_queue, pendingLocalCount),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (uiState.isAuthenticated) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AdminDashboardTab.entries.forEach { tab ->
                            FilterChip(
                                selected = uiState.activeTab == tab,
                                onClick = { viewModel.selectTab(tab) },
                                label = { Text(tab.label) },
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                }
            }

            when (if (uiState.isAuthenticated) uiState.activeTab else AdminDashboardTab.QUEUE) {
                AdminDashboardTab.QUEUE -> {
                    item {
                        Text(
                            text = stringResource(R.string.admin_incident_queue, incidents.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    if (incidents.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = Icons.Default.Info,
                                title = stringResource(R.string.admin_no_incidents_title),
                                message = stringResource(R.string.admin_no_incidents_msg)
                            )
                        }
                    } else {
                        items(incidents, key = { it.uuid }) { inc ->
                            AdminIncidentCard(
                                incident = inc,
                                isChainExpanded = uiState.selectedChainIncidentId == inc.uuid,
                                chain = uiState.statusChains[inc.uuid],
                                canCloudDispatch = uiState.isAuthenticated && uiState.responders.isNotEmpty(),
                                canCloudClose = uiState.isAuthenticated && inc.status !in setOf("CLOSED", "RESOLVED", "CANCELLED"),
                                onToggleChain = { viewModel.toggleStatusChain(inc.uuid) },
                                onOpenAssignDialog = {
                                    reassignMode = inc.status in setOf("DISPATCHED", "ON_SCENE", "EN_ROUTE", "ACKNOWLEDGED")
                                    assignTargetIncidentId = inc.uuid
                                },
                                onEscalate = { viewModel.escalateIncident(inc.uuid) },
                                onOpenCloseDialog = {
                                    closeNotesInput = ""
                                    closeTargetIncidentId = inc.uuid
                                }
                            )
                        }
                    }
                }

                AdminDashboardTab.DEVICES -> {
                    item {
                        Text(
                            text = stringResource(R.string.admin_enrolled_devices, uiState.devices.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (uiState.devices.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = Icons.Default.Info,
                                title = stringResource(R.string.admin_no_devices_title),
                                message = stringResource(R.string.admin_no_devices_msg)
                            )
                        }
                    } else {
                        items(uiState.devices, key = { it.deviceId }) { dev ->
                            DeviceManagementCard(
                                device = dev,
                                onUpdateStatus = { nextStatus -> viewModel.updateDeviceStatus(dev.deviceId, nextStatus) }
                            )
                        }
                    }
                }

                AdminDashboardTab.USERS -> {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.admin_console_accounts, uiState.users.size),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                            Button(
                                onClick = { showCreateUserDialog = true },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text(stringResource(R.string.admin_new_user))
                            }
                        }
                    }
                    if (uiState.users.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = Icons.Default.Info,
                                title = stringResource(R.string.admin_no_users_title),
                                message = stringResource(R.string.admin_no_users_msg)
                            )
                        }
                    } else {
                        items(uiState.users, key = { it.id }) { user ->
                            UserManagementCard(
                                user = user,
                                onChangeRole = { newRole -> viewModel.updateUser(user.id, role = newRole) },
                                onToggleActive = { active -> viewModel.updateUser(user.id, isActive = active) }
                            )
                        }
                    }
                }

                AdminDashboardTab.AUDIT -> {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = auditFilterInput,
                                onValueChange = { auditFilterInput = it },
                                label = { Text(stringResource(R.string.admin_audit_filter_label)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = { viewModel.loadAuditLogs(auditFilterInput) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text(stringResource(R.string.admin_filter_upper))
                            }
                        }
                    }
                    if (uiState.auditLogs.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = Icons.Default.Info,
                                title = stringResource(R.string.admin_no_audit_title),
                                message = stringResource(R.string.admin_no_audit_msg)
                            )
                        }
                    } else {
                        items(uiState.auditLogs, key = { it.id }) { logEntry ->
                            AuditLogRowCard(log = logEntry)
                        }
                    }
                }
            }
        }
    }

    val targetIncident = assignTargetIncidentId
    if (targetIncident != null) {
        ResponderPickerDialog(
            incidentId = targetIncident,
            isReassign = reassignMode,
            responders = uiState.responders,
            onDismiss = { assignTargetIncidentId = null },
            onSelectResponder = { respId ->
                assignTargetIncidentId = null
                if (reassignMode) {
                    viewModel.reassignResponder(targetIncident, respId)
                } else {
                    viewModel.assignResponder(targetIncident, respId)
                }
            }
        )
    }

    val closeTarget = closeTargetIncidentId
    if (closeTarget != null) {
        AlertDialog(
            onDismissRequest = { closeTargetIncidentId = null },
            title = { Text(stringResource(R.string.admin_close_incident_title, closeTarget.take(8)), fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.admin_close_incident_desc), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = closeNotesInput,
                        onValueChange = { closeNotesInput = it },
                        label = { Text(stringResource(R.string.admin_resolution_notes)) },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val notes = closeNotesInput
                        closeTargetIncidentId = null
                        viewModel.closeIncident(closeTarget, notes)
                    },
                    enabled = closeNotesInput.trim().length >= 2,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.admin_close_incident_btn))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { closeTargetIncidentId = null },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.common_cancel_upper))
                }
            }
        )
    }

    if (showCreateUserDialog) {
        CreateAdminUserDialog(
            onDismiss = { showCreateUserDialog = false },
            onCreate = { u, e, p, r ->
                showCreateUserDialog = false
                viewModel.createUser(u, e, p, r)
            }
        )
    }
}

@Composable
private fun AdminIncidentCard(
    incident: AdminIncidentItem,
    isChainExpanded: Boolean,
    chain: IncidentStatusChainDto?,
    canCloudDispatch: Boolean,
    canCloudClose: Boolean,
    onToggleChain: () -> Unit,
    onOpenAssignDialog: () -> Unit,
    onEscalate: () -> Unit,
    onOpenCloseDialog: () -> Unit
) {
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val normalizedMs = if (incident.timestamp < 1_000_000_000_000L) incident.timestamp * 1000 else incident.timestamp
    val sevColor = when {
        incident.severity >= 8 -> MaterialTheme.colorScheme.error
        incident.severity >= 5 -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }

    NexusCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = sevColor, modifier = Modifier.size(18.dp))
                    Text(
                        text = stringResource(R.string.admin_incident_sev, incident.emergencyType, incident.severity),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = sevColor
                    )
                }
                Text(
                    text = incident.status,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                text = incident.message.ifBlank { stringResource(R.string.admin_distress_no_msg) },
                style = MaterialTheme.typography.bodyMedium
            )

            Text(
                text = stringResource(
                    R.string.admin_incident_meta,
                    incident.senderName,
                    incident.originChannel,
                    incident.hopCount,
                    timeFormatter.format(Date(normalizedMs))
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace
            )

            if (incident.latitude != null && incident.longitude != null) {
                IncidentMapPreviewBox(
                    latitude = incident.latitude,
                    longitude = incident.longitude,
                    label = incident.senderName
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onToggleChain,
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(stringResource(if (isChainExpanded) R.string.admin_hide_chain else R.string.admin_status_chain))
                }

                if (canCloudDispatch) {
                    Button(
                        onClick = onOpenAssignDialog,
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(
                            stringResource(
                                if (incident.status in setOf("DISPATCHED", "ON_SCENE", "EN_ROUTE", "ACKNOWLEDGED")) {
                                    R.string.admin_reassign
                                } else {
                                    R.string.admin_assign
                                }
                            )
                        )
                    }
                    Button(
                        onClick = onEscalate,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(stringResource(R.string.admin_escalate))
                    }
                }
            }

            if (canCloudClose) {
                OutlinedButton(
                    onClick = onOpenCloseDialog,
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.admin_close_with_notes))
                }
            }

            if (isChainExpanded && chain != null) {
                HorizontalDivider()
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.admin_lifecycle_chain),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    val pendingLabel = stringResource(R.string.common_pending)
                    chain.steps.forEach { step ->
                        val stepTs = step.timestamp?.let {
                            val ms = if (it < 1_000_000_000_000L) it * 1000 else it
                            timeFormatter.format(Date(ms))
                        } ?: pendingLabel
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(
                                    if (step.completed) R.string.admin_chain_step_ok else R.string.admin_chain_step_pending,
                                    step.label
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (step.completed) FontWeight.Bold else FontWeight.Normal
                            )
                            Text(
                                text = stepTs,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ResponderPickerDialog(
    incidentId: String,
    isReassign: Boolean,
    responders: List<ResponderDto>,
    onDismiss: () -> Unit,
    onSelectResponder: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(
                    if (isReassign) R.string.admin_reassign_responder_title else R.string.admin_assign_responder_title,
                    incidentId.take(8)
                ),
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                responders.forEach { r ->
                    OutlinedButton(
                        onClick = { onSelectResponder(r.id) },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                    ) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(r.callsign, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.admin_responder_entry, r.responderType, r.availability))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text(stringResource(R.string.common_cancel_upper))
            }
        }
    )
}
