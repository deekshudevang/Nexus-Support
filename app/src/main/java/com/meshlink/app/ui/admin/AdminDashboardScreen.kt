package com.meshlink.app.ui.admin

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Assignment
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.meshlink.app.R
import com.meshlink.app.ui.admin.components.AdminAuthView
import com.meshlink.app.ui.admin.components.AdminConfirmDialog
import com.meshlink.app.ui.admin.components.DarkAdminPalette
import com.meshlink.app.ui.admin.components.SunlightAdminPalette
import com.meshlink.app.ui.admin.components.adminPalette
import com.meshlink.app.ui.admin.tabs.AdminAssignmentsTab
import com.meshlink.app.ui.admin.tabs.AdminConfigTab
import com.meshlink.app.ui.admin.tabs.AdminNodesTab
import com.meshlink.app.ui.admin.tabs.AdminOverviewTab
import kotlinx.coroutines.delay

@Composable
fun AdminDashboardScreen(
    onNavigateBack: () -> Unit,
    viewModel: AdminDashboardViewModel = hiltViewModel()
) {
    val stats by viewModel.overviewStats.collectAsState()
    val activeSosAlerts by viewModel.activeSosAlerts.collectAsState()
    val nodes by viewModel.nodes.collectAsState()
    val assignments by viewModel.assignments.collectAsState()
    val config by viewModel.config.collectAsState()
    val auditLog by viewModel.filteredAuditLog.collectAsState()
    val isAuthorized by viewModel.isAuthorized.collectAsState()
    val isProvisioned by viewModel.isProvisioned.collectAsState()
    val lockoutRemainingSeconds by viewModel.lockoutRemainingSeconds.collectAsState()
    val sessionRemainingSeconds by viewModel.sessionRemainingSeconds.collectAsState()
    val authError by viewModel.authError.collectAsState()
    val selectedAuditFilter by viewModel.selectedAuditAction.collectAsState()

    // Lifecycle-scoped UI ticker so session countdown and lockout countdown tick live
    LaunchedEffect(isAuthorized, lockoutRemainingSeconds) {
        while (isAuthorized || lockoutRemainingSeconds > 0L) {
            delay(1000L)
            viewModel.refreshSessionState()
        }
    }

    AdminDashboardContent(
        stats = stats,
        activeSosAlerts = activeSosAlerts,
        nodes = nodes,
        assignments = assignments,
        config = config,
        auditLog = auditLog,
        isAuthorized = isAuthorized,
        isProvisioned = isProvisioned,
        lockoutRemainingSeconds = lockoutRemainingSeconds,
        sessionRemainingSeconds = sessionRemainingSeconds,
        authError = authError,
        selectedAuditFilter = selectedAuditFilter,
        onNavigateBack = onNavigateBack,
        onUnlockWithPin = viewModel::unlockAdmin,
        onUnlockWithBiometric = viewModel::unlockWithBiometric,
        onProvisionPin = viewModel::provisionMasterPin,
        onLockAdmin = { viewModel.lockAdmin("USER_MANUAL") },
        onExtendSession = viewModel::extendSession,
        onSelectAuditFilter = viewModel::setAuditFilter,
        onExportAuditLog = { viewModel.getExportableSignedEncryptedAuditLogJson() },
        onUpdateAssignmentStatus = viewModel::updateAssignmentStatus,
        onSetUseNearby = viewModel::setUseNearby,
        onSetUseMeshtastic = viewModel::setUseMeshtastic,
        onSetBatteryOptimization = viewModel::setBatteryOptimization,
        onAcknowledgeSos = viewModel::acknowledgeSosAlert
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminDashboardContent(
    stats: AdminOverviewStats,
    nodes: List<AdminNodeUi>,
    assignments: List<AdminAssignmentUi>,
    config: AdminConfigUi,
    auditLog: List<AdminAuditEntry>,
    isAuthorized: Boolean,
    isProvisioned: Boolean,
    lockoutRemainingSeconds: Long,
    sessionRemainingSeconds: Long,
    authError: String?,
    selectedAuditFilter: String?,
    onNavigateBack: () -> Unit,
    onUnlockWithPin: (String) -> Unit,
    onUnlockWithBiometric: () -> Unit,
    onProvisionPin: (String) -> Unit,
    onLockAdmin: () -> Unit,
    onExtendSession: () -> Unit,
    onSelectAuditFilter: (String?) -> Unit,
    onExportAuditLog: suspend () -> String,
    onUpdateAssignmentStatus: (String, String) -> Unit,
    onSetUseNearby: (Boolean) -> Unit,
    onSetUseMeshtastic: (Boolean) -> Unit,
    onSetBatteryOptimization: (Boolean) -> Unit,
    activeSosAlerts: List<AdminSosAlertUi> = emptyList(),
    onAcknowledgeSos: (String) -> Unit = {}
) {
    var selectedTabIndex by remember { mutableIntStateOf(0) }
    var nodesFilter by remember { mutableStateOf("ALL") }
    var assignmentsStatusFilter by remember { mutableStateOf("ALL") }
    var gloveFriendly by remember { mutableStateOf(false) }
    var sunlightMode by remember { mutableStateOf(false) }
    var showLockDialog by remember { mutableStateOf(false) }

    val palette = adminPalette(sunlightMode)
    val minTargetSize = if (gloveFriendly) 56.dp else 48.dp

    if (!isAuthorized) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Security,
                                contentDescription = null,
                                tint = palette.accent,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.admin_gate_title),
                                color = palette.textPrimary,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = onNavigateBack,
                            modifier = Modifier.size(minTargetSize)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.admin_nav_back),
                                tint = palette.textPrimary
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { sunlightMode = !sunlightMode },
                            modifier = Modifier.size(minTargetSize)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.BrightnessHigh,
                                contentDescription = stringResource(
                                    if (sunlightMode) R.string.admin_sunlight_mode_disable else R.string.admin_sunlight_mode_enable
                                ),
                                tint = if (sunlightMode) palette.warnFg else palette.textMuted
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = palette.surface,
                        titleContentColor = palette.textPrimary
                    )
                )
            },
            containerColor = palette.background
        ) { innerPadding ->
            AdminAuthView(
                isProvisioned = isProvisioned,
                lockoutRemainingSeconds = lockoutRemainingSeconds,
                authError = authError,
                onUnlockWithPin = onUnlockWithPin,
                onUnlockWithBiometric = onUnlockWithBiometric,
                onProvisionPin = onProvisionPin,
                gloveFriendly = gloveFriendly,
                palette = palette,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        }
    } else {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Security,
                                contentDescription = null,
                                tint = palette.okFg,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.admin_console_title),
                                color = palette.textPrimary,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = onNavigateBack,
                            modifier = Modifier.size(minTargetSize)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.admin_nav_back),
                                tint = palette.textPrimary
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { gloveFriendly = !gloveFriendly },
                            modifier = Modifier.size(minTargetSize)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.TouchApp,
                                contentDescription = stringResource(
                                    if (gloveFriendly) R.string.admin_glove_mode_disable else R.string.admin_glove_mode_enable
                                ),
                                tint = if (gloveFriendly) palette.accent else palette.textMuted
                            )
                        }

                        IconButton(
                            onClick = { sunlightMode = !sunlightMode },
                            modifier = Modifier.size(minTargetSize)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.BrightnessHigh,
                                contentDescription = stringResource(
                                    if (sunlightMode) R.string.admin_sunlight_mode_disable else R.string.admin_sunlight_mode_enable
                                ),
                                tint = if (sunlightMode) palette.warnFg else palette.textMuted
                            )
                        }

                        IconButton(
                            onClick = { showLockDialog = true },
                            modifier = Modifier.size(minTargetSize)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = stringResource(R.string.admin_lock_button),
                                tint = palette.criticalFg
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = palette.surface,
                        titleContentColor = palette.textPrimary
                    )
                )
            },
            containerColor = palette.background
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                val tabs = listOf(
                    stringResource(R.string.admin_tab_overview) to Icons.Filled.Dashboard,
                    stringResource(R.string.admin_tab_nodes) to Icons.Filled.Devices,
                    stringResource(R.string.admin_tab_assignments) to Icons.AutoMirrored.Filled.Assignment,
                    stringResource(R.string.admin_tab_config) to Icons.Filled.Settings
                )

                TabRow(
                    selectedTabIndex = selectedTabIndex,
                    containerColor = palette.surface,
                    contentColor = palette.accent,
                    indicator = { tabPositions ->
                        TabRowDefaults.SecondaryIndicator(
                            Modifier.tabIndicatorOffset(tabPositions[selectedTabIndex]),
                            color = palette.accent,
                            height = 3.dp
                        )
                    }
                ) {
                    tabs.forEachIndexed { index, (title, icon) ->
                        val isSelected = selectedTabIndex == index
                        Tab(
                            selected = isSelected,
                            onClick = { selectedTabIndex = index },
                            modifier = Modifier.heightIn(min = minTargetSize),
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = if (isSelected) palette.accent else palette.textMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = title,
                                        color = if (isSelected) palette.textPrimary else palette.textMuted,
                                        fontSize = 10.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        )
                    }
                }

                when (selectedTabIndex) {
                    0 -> AdminOverviewTab(
                        stats = stats,
                        sessionRemainingSeconds = sessionRemainingSeconds,
                        auditLog = auditLog,
                        selectedAuditFilter = selectedAuditFilter,
                        onSelectAuditFilter = onSelectAuditFilter,
                        onExtendSession = onExtendSession,
                        onExportAuditLog = onExportAuditLog,
                        onJumpToNodes = { filter ->
                            nodesFilter = filter
                            selectedTabIndex = 1
                        },
                        onJumpToAssignments = { statusFilter ->
                            assignmentsStatusFilter = statusFilter
                            selectedTabIndex = 2
                        },
                        gloveFriendly = gloveFriendly,
                        palette = palette,
                        activeSosAlerts = activeSosAlerts,
                        onAcknowledgeSos = onAcknowledgeSos
                    )
                    1 -> AdminNodesTab(
                        nodes = nodes,
                        selectedFilter = nodesFilter,
                        onSelectFilter = { nodesFilter = it },
                        gloveFriendly = gloveFriendly,
                        palette = palette
                    )
                    2 -> AdminAssignmentsTab(
                        assignments = assignments,
                        selectedStatusFilter = assignmentsStatusFilter,
                        onSelectStatusFilter = { assignmentsStatusFilter = it },
                        onUpdateStatus = onUpdateAssignmentStatus,
                        gloveFriendly = gloveFriendly,
                        palette = palette
                    )
                    3 -> AdminConfigTab(
                        config = config,
                        onSetUseNearby = onSetUseNearby,
                        onSetUseMeshtastic = onSetUseMeshtastic,
                        onSetBatteryOptimization = onSetBatteryOptimization,
                        gloveFriendly = gloveFriendly,
                        palette = palette
                    )
                }
            }
        }

        if (showLockDialog) {
            AdminConfirmDialog(
                title = stringResource(R.string.admin_lock_dialog_title),
                message = stringResource(R.string.admin_lock_dialog_message),
                confirmLabel = stringResource(R.string.admin_lock_confirm),
                dismissLabel = stringResource(R.string.admin_cancel),
                isDestructive = true,
                gloveFriendly = gloveFriendly,
                palette = palette,
                onConfirm = {
                    showLockDialog = false
                    onLockAdmin()
                },
                onDismiss = { showLockDialog = false }
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun AdminDashboardLockedPreview() {
    AdminDashboardContent(
        stats = AdminOverviewStats(),
        nodes = emptyList(),
        assignments = emptyList(),
        config = AdminConfigUi(),
        auditLog = emptyList(),
        isAuthorized = false,
        isProvisioned = true,
        lockoutRemainingSeconds = 0L,
        sessionRemainingSeconds = 0L,
        authError = null,
        selectedAuditFilter = null,
        onNavigateBack = {},
        onUnlockWithPin = {},
        onUnlockWithBiometric = {},
        onProvisionPin = {},
        onLockAdmin = {},
        onExtendSession = {},
        onSelectAuditFilter = {},
        onExportAuditLog = { "" },
        onUpdateAssignmentStatus = { _, _ -> },
        onSetUseNearby = {},
        onSetUseMeshtastic = {},
        onSetBatteryOptimization = {}
    )
}
