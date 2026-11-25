package com.meshlink.app.ui.admin.tabs

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assignment
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.LockClock
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshlink.app.ui.admin.AdminAuditEntry
import com.meshlink.app.ui.admin.AdminOverviewStats
import com.meshlink.app.ui.admin.components.AdminEmptyState
import com.meshlink.app.ui.admin.components.AdminStatChip
import com.meshlink.app.ui.admin.components.StatusBadge
import com.meshlink.app.ui.components.NexusCard
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AdminOverviewTab(
    stats: AdminOverviewStats,
    sessionRemainingSeconds: Long,
    auditLog: List<AdminAuditEntry>,
    selectedAuditFilter: String?,
    onSelectAuditFilter: (String?) -> Unit,
    onExtendSession: () -> Unit,
    onExportAuditLog: suspend () -> String,
    onNavigateToTab: (Int) -> Unit,
    gloveFriendly: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val minTargetHeight = if (gloveFriendly) 56.dp else 48.dp

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Session Expiry Countdown & Extend Action
        item {
            val minutes = sessionRemainingSeconds / 60
            val seconds = sessionRemainingSeconds % 60
            val countdownText = String.format(Locale.US, "%02d:%02d", minutes, seconds)
            val isUrgent = sessionRemainingSeconds < 60L

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (isUrgent) Color(0xFF450A0A) else Color(0xFF1E293B))
                    .border(
                        1.dp,
                        if (isUrgent) Color(0xFFDC2626) else Color(0xFF334155),
                        RoundedCornerShape(6.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.LockClock,
                        contentDescription = null,
                        tint = if (isUrgent) Color(0xFFEF4444) else Color(0xFF38BDF8),
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "ADMIN SESSION TIMEOUT",
                            color = Color(0xFF94A3B8),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.5.sp
                        )
                        Text(
                            text = "AUTO-LOCK IN $countdownText",
                            color = if (isUrgent) Color(0xFFFECACA) else Color(0xFFF8FAFC),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                Button(
                    onClick = onExtendSession,
                    shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF2563EB),
                        contentColor = Color.White
                    ),
                    modifier = Modifier.heightIn(min = minTargetHeight)
                ) {
                    Text(
                        text = "+5M EXTEND",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp
                    )
                }
            }
        }

        // 2. Critical SOS Banner (if any)
        if (stats.activeSosCount > 0) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF450A0A))
                        .border(1.dp, Color(0xFFDC2626), RoundedCornerShape(6.dp))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = Color(0xFFEF4444),
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "ACTIVE EMERGENCY ALERTS",
                                color = Color(0xFFFECACA),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${stats.activeSosCount} unacknowledged SOS packets in mesh queue",
                                color = Color(0xFFFCA5A5),
                                fontSize = 12.sp
                            )
                        }
                    }

                    Button(
                        onClick = { onNavigateToTab(2) }, // Tab 2 = Assignments
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFB91C1C),
                            contentColor = Color.White
                        ),
                        modifier = Modifier.heightIn(min = minTargetHeight)
                    ) {
                        Text("DISPATCH", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 3. System Vital Stat Chips (Grid)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AdminStatChip(
                        label = "Mesh Nodes",
                        value = "${stats.connectedNodes}/${stats.totalNodes}",
                        icon = Icons.Filled.Router,
                        statusColor = if (stats.connectedNodes > 0) Color(0xFF22C55E) else Color(0xFFEF4444),
                        onClick = { onNavigateToTab(1) },
                        gloveFriendly = gloveFriendly,
                        modifier = Modifier.weight(1f)
                    )
                    AdminStatChip(
                        label = "Assignments",
                        value = "${stats.pendingAssignments}/${stats.totalAssignments}",
                        icon = Icons.Filled.Assignment,
                        statusColor = if (stats.pendingAssignments > 0) Color(0xFFF59E0B) else Color(0xFF38BDF8),
                        onClick = { onNavigateToTab(2) },
                        gloveFriendly = gloveFriendly,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AdminStatChip(
                        label = "Hardware Uptime",
                        value = stats.systemUptime,
                        icon = Icons.Filled.Timer,
                        statusColor = Color(0xFF38BDF8),
                        gloveFriendly = gloveFriendly,
                        modifier = Modifier.weight(1f)
                    )
                    AdminStatChip(
                        label = "Mesh Sync",
                        value = stats.meshSyncState,
                        icon = Icons.Filled.Radio,
                        statusColor = if (stats.meshSyncState == "ACTIVE_MESH") Color(0xFF22C55E) else Color(0xFF94A3B8),
                        gloveFriendly = gloveFriendly,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 4. Room Audit Trail Header & Filters
        item {
            NexusCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "HARDWARE AUDIT TRAIL",
                                color = Color(0xFFF8FAFC),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.5.sp
                            )
                            Text(
                                text = "Cryptographically logged administrative state transitions",
                                color = Color(0xFF94A3B8),
                                fontSize = 11.sp
                            )
                        }

                        OutlinedButton(
                            onClick = {
                                coroutineScope.launch {
                                    val json = onExportAuditLog()
                                    val sendIntent = Intent().apply {
                                        action = Intent.ACTION_SEND
                                        putExtra(Intent.EXTRA_TEXT, json)
                                        type = "application/json"
                                    }
                                    val shareIntent = Intent.createChooser(sendIntent, "Export Admin Audit Log")
                                    context.startActivity(shareIntent)
                                }
                            },
                            shape = RoundedCornerShape(4.dp),
                            modifier = Modifier.heightIn(min = minTargetHeight)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Share,
                                contentDescription = null,
                                tint = Color(0xFF38BDF8),
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "EXPORT",
                                color = Color(0xFFF8FAFC),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Audit filter chips
                    val filters = listOf("ALL", "ADMIN_UNLOCKED", "ADMIN_LOCKOUT", "ASSIGNMENT_UPDATE", "CONFIG_CHANGE")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        filters.forEach { filter ->
                            val isSelected = (selectedAuditFilter == null && filter == "ALL") || selectedAuditFilter == filter
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    onSelectAuditFilter(if (filter == "ALL") null else filter)
                                },
                                label = {
                                    Text(
                                        text = filter,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                },
                                shape = RoundedCornerShape(4.dp),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Color(0xFF2563EB),
                                    selectedLabelColor = Color.White,
                                    containerColor = Color(0xFF1E293B),
                                    labelColor = Color(0xFF94A3B8)
                                )
                            )
                        }
                    }
                }
            }
        }

        // 5. Audit Log Entries
        if (auditLog.isEmpty()) {
            item {
                AdminEmptyState(
                    icon = Icons.Filled.Assignment,
                    title = "Audit Trail Empty",
                    description = "No administrative events matching filter criteria recorded on device."
                )
            }
        } else {
            items(auditLog, key = { it.id }) { entry ->
                AuditLogRow(entry = entry)
            }
        }
    }
}

@Composable
private fun AuditLogRow(entry: AdminAuditEntry) {
    val dateFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val timeFormatted = remember(entry.timestamp) { dateFormat.format(Date(entry.timestamp)) }

    val actionColor = when {
        entry.action.contains("UNLOCK") -> Color(0xFF22C55E)
        entry.action.contains("LOCK") || entry.action.contains("BLOCKED") -> Color(0xFFEF4444)
        entry.action.contains("CONFIG") -> Color(0xFF38BDF8)
        entry.action.contains("ASSIGNMENT") -> Color(0xFFF59E0B)
        else -> Color(0xFF94A3B8)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF111827))
            .border(1.dp, Color(0xFF334155), RoundedCornerShape(6.dp))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = timeFormatted,
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.width(8.dp))
                StatusBadge(
                    label = entry.action,
                    icon = Icons.Filled.LockClock,
                    statusColor = actionColor
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = entry.detail,
                color = Color(0xFFF8FAFC),
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "Actor: ${entry.actor}",
                color = Color(0xFF64748B),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}
