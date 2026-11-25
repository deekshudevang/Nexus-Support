package com.meshlink.app.ui.admin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Assignment
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.meshlink.app.ui.admin.components.AdminAuthView
import com.meshlink.app.ui.admin.components.AdminConfirmDialog
import com.meshlink.app.ui.admin.tabs.AdminAssignmentsTab
import com.meshlink.app.ui.admin.tabs.AdminConfigTab
import com.meshlink.app.ui.admin.tabs.AdminNodesTab
import com.meshlink.app.ui.admin.tabs.AdminOverviewTab

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminDashboardScreen(
    onNavigateBack: () -> Unit,
    viewModel: AdminDashboardViewModel = hiltViewModel()
) {
    val stats by viewModel.overviewStats.collectAsState()
    val nodes by viewModel.nodes.collectAsState()
    val assignments by viewModel.assignments.collectAsState()
    val config by viewModel.config.collectAsState()
    val auditLog by viewModel.auditLog.collectAsState()
    val isAuthorized by viewModel.isAuthorized.collectAsState()
    val isProvisioned by viewModel.isProvisioned.collectAsState()
    val lockoutRemainingSeconds by viewModel.lockoutRemainingSeconds.collectAsState()
    val sessionRemainingSeconds by viewModel.sessionRemainingSeconds.collectAsState()
    val authError by viewModel.authError.collectAsState()
    val selectedAuditFilter by viewModel.selectedAuditAction.collectAsState()

    var selectedTabIndex by remember { mutableIntStateOf(0) }
    var gloveFriendly by remember { mutableStateOf(false) }
    var sunlightMode by remember { mutableStateOf(false) }
    var showLockDialog by remember { mutableStateOf(false) }

    // Theme tokens
    val bgColor = if (sunlightMode) Color(0xFFF1F5F9) else Color(0xFF0B0F19)
    val surfaceColor = if (sunlightMode) Color(0xFFFFFFFF) else Color(0xFF111827)
    val onSurfaceColor = if (sunlightMode) Color(0xFF0F172A) else Color(0xFFF8FAFC)
    val subtleColor = if (sunlightMode) Color(0xFF475569) else Color(0xFF94A3B8)
    val borderColor = if (sunlightMode) Color(0xFFCBD5E1) else Color(0xFF334155)

    if (!isAuthorized) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Security,
                                contentDescription = null,
                                tint = Color(0xFF38BDF8),
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Admin Authentication Gate",
                                color = onSurfaceColor,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Navigate Back",
                                tint = onSurfaceColor
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = surfaceColor,
                        titleContentColor = onSurfaceColor
                    )
                )
            },
            containerColor = bgColor
        ) { innerPadding ->
            AdminAuthView(
                isProvisioned = isProvisioned,
                lockoutRemainingSeconds = lockoutRemainingSeconds,
                authError = authError,
                onUnlockWithPin = { pin -> viewModel.unlockAdmin(pin) },
                onUnlockWithBiometric = { viewModel.unlockWithBiometric() },
                onProvisionPin = { pin -> viewModel.provisionMasterPin(pin) },
                gloveFriendly = gloveFriendly,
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
                                tint = Color(0xFF22C55E),
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "FIELD ADMIN CONSOLE",
                                color = onSurfaceColor,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.5.sp
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Navigate Back",
                                tint = onSurfaceColor
                            )
                        }
                    },
                    actions = {
                        // Glove Friendly Mode Toggle
                        IconButton(
                            onClick = { gloveFriendly = !gloveFriendly },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.TouchApp,
                                contentDescription = if (gloveFriendly) "Disable glove mode" else "Enable glove mode (56dp touch targets)",
                                tint = if (gloveFriendly) Color(0xFF38BDF8) else subtleColor
                            )
                        }

                        // High-Contrast Sunlight Mode Toggle
                        IconButton(
                            onClick = { sunlightMode = !sunlightMode },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.BrightnessHigh,
                                contentDescription = if (sunlightMode) "Switch to dark slate" else "Switch to sunlight mode",
                                tint = if (sunlightMode) Color(0xFFF59E0B) else subtleColor
                            )
                        }

                        // Lock Admin Panel
                        IconButton(
                            onClick = { showLockDialog = true },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = "Lock admin panel",
                                tint = Color(0xFFEF4444)
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = surfaceColor,
                        titleContentColor = onSurfaceColor
                    )
                )
            },
            containerColor = bgColor
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                // Tab Navigation Row
                val tabs = listOf(
                    "OVERVIEW" to Icons.Filled.Dashboard,
                    "NODES" to Icons.Filled.Devices,
                    "ASSIGNMENTS" to Icons.Filled.Assignment,
                    "CONFIG" to Icons.Filled.Settings
                )

                TabRow(
                    selectedTabIndex = selectedTabIndex,
                    containerColor = surfaceColor,
                    contentColor = Color(0xFF38BDF8),
                    indicator = { tabPositions ->
                        TabRowDefaults.SecondaryIndicator(
                            Modifier.tabIndicatorOffset(tabPositions[selectedTabIndex]),
                            color = Color(0xFF38BDF8),
                            height = 3.dp
                        )
                    }
                ) {
                    tabs.forEachIndexed { index, (title, icon) ->
                        val isSelected = selectedTabIndex == index
                        Tab(
                            selected = isSelected,
                            onClick = { selectedTabIndex = index },
                            modifier = Modifier.padding(vertical = if (gloveFriendly) 8.dp else 4.dp),
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = if (isSelected) Color(0xFF38BDF8) else subtleColor,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = title,
                                        color = if (isSelected) onSurfaceColor else subtleColor,
                                        fontSize = 11.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        )
                    }
                }

                // Active Tab Content
                when (selectedTabIndex) {
                    0 -> AdminOverviewTab(
                        stats = stats,
                        sessionRemainingSeconds = sessionRemainingSeconds,
                        auditLog = auditLog,
                        selectedAuditFilter = selectedAuditFilter,
                        onSelectAuditFilter = { viewModel.setAuditFilter(it) },
                        onExtendSession = { viewModel.extendSession() },
                        onExportAuditLog = { viewModel.getExportableAuditLogJson() },
                        onNavigateToTab = { selectedTabIndex = it },
                        gloveFriendly = gloveFriendly
                    )
                    1 -> AdminNodesTab(
                        nodes = nodes,
                        gloveFriendly = gloveFriendly
                    )
                    2 -> AdminAssignmentsTab(
                        assignments = assignments,
                        onUpdateStatus = { id, status -> viewModel.updateAssignmentStatus(id, status) },
                        gloveFriendly = gloveFriendly
                    )
                    3 -> AdminConfigTab(
                        config = config,
                        onSetUseNearby = { viewModel.setUseNearby(it) },
                        onSetUseMeshtastic = { viewModel.setUseMeshtastic(it) },
                        onSetBatteryOptimization = { viewModel.setBatteryOptimization(it) },
                        gloveFriendly = gloveFriendly
                    )
                }
            }
        }

        if (showLockDialog) {
            AdminConfirmDialog(
                title = "Lock Administrative Console?",
                message = "This will immediately terminate the privileged admin session and return to the PIN gate.",
                confirmLabel = "LOCK NOW",
                dismissLabel = "CANCEL",
                isDestructive = true,
                onConfirm = {
                    showLockDialog = false
                    viewModel.lockAdmin("USER_MANUAL")
                },
                onDismiss = { showLockDialog = false }
            )
        }
    }
}
