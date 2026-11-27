package com.meshlink.app.ui.admin.tabs

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.LockClock
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.VerifiedUser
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshlink.app.R
import com.meshlink.app.ui.admin.AdminAuditEntry
import com.meshlink.app.ui.admin.AdminOverviewStats
import com.meshlink.app.ui.admin.AdminSosAlertUi
import com.meshlink.app.ui.admin.components.AdminEmptyState
import com.meshlink.app.ui.admin.components.AdminPalette
import com.meshlink.app.ui.admin.components.AdminStatChip
import com.meshlink.app.ui.admin.components.DarkAdminPalette
import com.meshlink.app.ui.admin.components.StatusBadge
import com.meshlink.app.ui.admin.components.SunlightAdminPalette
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
    onJumpToNodes: (String) -> Unit,
    onJumpToAssignments: (String) -> Unit,
    gloveFriendly: Boolean = false,
    palette: AdminPalette = DarkAdminPalette,
    modifier: Modifier = Modifier,
    activeSosAlerts: List<AdminSosAlertUi> = emptyList(),
    onAcknowledgeSos: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val minTargetHeight = if (gloveFriendly) 56.dp else 48.dp
    val shareTitle = stringResource(R.string.admin_audit_share_title)

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("overview_list")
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
                    .background(if (isUrgent) palette.criticalBg else palette.panel)
                    .border(
                        1.dp,
                        if (isUrgent) palette.criticalBorder else palette.border,
                        RoundedCornerShape(6.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.LockClock,
                        contentDescription = null,
                        tint = if (isUrgent) palette.criticalFg else palette.accent,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.admin_session_timeout_label),
                            color = if (isUrgent) palette.criticalFg else palette.textMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.5.sp
                        )
                        Text(
                            text = stringResource(R.string.admin_session_autolock_in, countdownText),
                            color = if (isUrgent) palette.criticalFg else palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Button(
                    onClick = onExtendSession,
                    shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.primaryButtonBg,
                        contentColor = palette.primaryButtonFg
                    ),
                    modifier = Modifier.heightIn(min = minTargetHeight)
                ) {
                    Text(
                        text = stringResource(R.string.admin_session_extend_cta),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp
                    )
                }
            }
        }

        // 2. Non-flashing Unmissable Critical SOS Banner
        if (stats.activeSosCount > 0) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(palette.criticalBg)
                        .border(2.dp, palette.criticalBorder, RoundedCornerShape(6.dp))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = palette.criticalFg,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.admin_sos_banner_title),
                                color = palette.criticalFg,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.admin_sos_banner_desc, stats.activeSosCount),
                                color = palette.criticalFg,
                                fontSize = 12.sp
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Button(
                        onClick = { onJumpToAssignments("OFFERED") },
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.criticalButtonBg,
                            contentColor = palette.primaryButtonFg
                        ),
                        modifier = Modifier.heightIn(min = minTargetHeight)
                    ) {
                        Text(
                            text = stringResource(R.string.admin_sos_dispatch_cta),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        if (activeSosAlerts.isNotEmpty()) {
            items(activeSosAlerts.take(5), key = { it.uuid }) { alert ->
                val locText = if (alert.latitude != null && alert.longitude != null) {
                    String.format(Locale.US, "%.4f, %.4f", alert.latitude, alert.longitude)
                } else {
                    "Location pending"
                }
                val tsText = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(alert.timestamp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(palette.panel)
                        .border(1.dp, palette.criticalBorder, RoundedCornerShape(6.dp))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "P${alert.severity} ${alert.emergencyType} · ${alert.senderName}",
                            color = palette.criticalFg,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "$tsText · ${alert.hopCount} hop(s) · $locText · ${alert.status}",
                            color = palette.textMuted,
                            fontSize = 11.sp
                        )
                        if (alert.message.isNotBlank()) {
                            Text(
                                text = alert.message.lines().firstOrNull().orEmpty(),
                                color = palette.textPrimary,
                                fontSize = 11.sp,
                                maxLines = 1
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onAcknowledgeSos(alert.uuid) },
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.primaryButtonBg,
                            contentColor = palette.primaryButtonFg
                        ),
                        modifier = Modifier.heightIn(min = minTargetHeight)
                    ) {
                        Text("ACK", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 3. Situation At A Glance (Tappable chips jumping to filtered tabs)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AdminStatChip(
                        label = stringResource(R.string.admin_stat_sos),
                        value = stats.activeSosCount.toString(),
                        icon = Icons.Filled.Warning,
                        statusColor = if (stats.activeSosCount > 0) palette.criticalFg else palette.okFg,
                        onClick = { onJumpToAssignments("OFFERED") },
                        gloveFriendly = gloveFriendly,
                        palette = palette,
                        modifier = Modifier.weight(1f)
                    )
                    AdminStatChip(
                        label = stringResource(R.string.admin_stat_nodes),
                        value = "${stats.connectedNodes}/${stats.totalNodes}",
                        icon = Icons.Filled.Router,
                        statusColor = if (stats.connectedNodes > 0) palette.okFg else palette.warnFg,
                        onClick = { onJumpToNodes("CONNECTED") },
                        gloveFriendly = gloveFriendly,
                        palette = palette,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AdminStatChip(
                        label = stringResource(R.string.admin_stat_assignments),
                        value = "${stats.pendingAssignments}/${stats.totalAssignments}",
                        icon = Icons.Filled.Assignment,
                        statusColor = if (stats.pendingAssignments > 0) palette.warnFg else palette.accent,
                        onClick = { onJumpToAssignments("DISPATCHED") },
                        gloveFriendly = gloveFriendly,
                        palette = palette,
                        modifier = Modifier.weight(1f)
                    )
                    AdminStatChip(
                        label = stringResource(R.string.admin_stat_mesh_state),
                        value = "${stats.meshSyncState} • ${stats.systemUptime}",
                        icon = if (stats.meshSyncState == "ACTIVE_MESH") Icons.Filled.Radio else Icons.Filled.Timer,
                        statusColor = if (stats.meshSyncState == "ACTIVE_MESH") palette.okFg else palette.textMuted,
                        gloveFriendly = gloveFriendly,
                        palette = palette,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 4. Append-Only Audit Trail Header & Filters
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surface, RoundedCornerShape(8.dp))
                    .border(1.dp, palette.border, RoundedCornerShape(8.dp))
                    .padding(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.admin_audit_title),
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.5.sp,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(
                            text = stringResource(R.string.admin_audit_subtitle),
                            color = palette.textMuted,
                            fontSize = 11.sp
                        )
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    OutlinedButton(
                        onClick = {
                            coroutineScope.launch {
                                val encryptedJson = onExportAuditLog()
                                if (encryptedJson.isNotBlank()) {
                                    val sendIntent = Intent().apply {
                                        action = Intent.ACTION_SEND
                                        putExtra(Intent.EXTRA_TEXT, encryptedJson)
                                        type = "application/json"
                                    }
                                    context.startActivity(Intent.createChooser(sendIntent, shareTitle))
                                }
                            }
                        },
                        shape = RoundedCornerShape(4.dp),
                        modifier = Modifier.heightIn(min = minTargetHeight)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Share,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.admin_audit_export_cta),
                            color = palette.textPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                val filters = listOf("ALL", "ADMIN_UNLOCKED", "ADMIN_LOCKOUT", "ASSIGNMENT_UPDATE", "CONFIG_CHANGE")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    filters.forEach { filter ->
                        val isSelected = (selectedAuditFilter == null && filter == "ALL") || selectedAuditFilter == filter
                        FilterChip(
                            selected = isSelected,
                            onClick = { onSelectAuditFilter(if (filter == "ALL") null else filter) },
                            label = {
                                Text(
                                    text = filter,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            },
                            shape = RoundedCornerShape(4.dp),
                            modifier = Modifier.heightIn(min = minTargetHeight),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = palette.primaryButtonBg,
                                selectedLabelColor = palette.primaryButtonFg,
                                containerColor = palette.panel,
                                labelColor = palette.textSecondary
                            )
                        )
                    }
                }
            }
        }

        // 5. Filtered Audit Log Entries
        if (auditLog.isEmpty()) {
            item {
                AdminEmptyState(
                    icon = Icons.Filled.Assignment,
                    title = stringResource(R.string.admin_audit_empty_title),
                    description = stringResource(R.string.admin_audit_empty_desc),
                    palette = palette
                )
            }
        } else {
            items(auditLog, key = { it.id }) { entry ->
                AuditLogRow(entry = entry, palette = palette)
            }
        }
    }
}

@Composable
private fun AuditLogRow(entry: AdminAuditEntry, palette: AdminPalette) {
    val dateFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val timeFormatted = remember(entry.timestamp) { dateFormat.format(Date(entry.timestamp)) }

    val actionColor = when {
        entry.action.contains("UNLOCK") -> palette.okFg
        entry.action.contains("LOCK") || entry.action.contains("BLOCKED") -> palette.criticalFg
        entry.action.contains("CONFIG") -> palette.accent
        entry.action.contains("ASSIGNMENT") -> palette.warnFg
        else -> palette.textMuted
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(palette.surface)
            .border(1.dp, palette.border, RoundedCornerShape(6.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = timeFormatted,
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
                StatusBadge(
                    label = entry.action,
                    icon = Icons.Filled.LockClock,
                    statusColor = actionColor,
                    palette = palette
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = entry.detail,
                color = palette.textPrimary,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.admin_audit_actor, entry.actor),
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
                if (entry.entryHash.isNotBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.Filled.VerifiedUser,
                        contentDescription = stringResource(R.string.admin_audit_hash_verified),
                        tint = palette.okFg,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = entry.entryHash.take(10),
                        color = palette.okFg,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0B0F19)
@Composable
private fun AdminOverviewLoadedPreview() {
    AdminOverviewTab(
        stats = AdminOverviewStats(totalNodes = 5, connectedNodes = 3, activeSosCount = 2, totalAssignments = 4, pendingAssignments = 1, systemUptime = "1h 12m", meshSyncState = "ACTIVE_MESH"),
        sessionRemainingSeconds = 215L,
        auditLog = listOf(AdminAuditEntry("a1", System.currentTimeMillis(), "ADMIN_UNLOCKED", "Session started", "local-dev", "GENESIS", "abcdef1234567890", "sig")),
        selectedAuditFilter = null,
        onSelectAuditFilter = {},
        onExtendSession = {},
        onExportAuditLog = { "" },
        onJumpToNodes = {},
        onJumpToAssignments = {},
        palette = DarkAdminPalette
    )
}

@Preview(showBackground = true, backgroundColor = 0xFFF8FAFC)
@Composable
private fun AdminOverviewEmptySunlightPreview() {
    AdminOverviewTab(
        stats = AdminOverviewStats(),
        sessionRemainingSeconds = 45L,
        auditLog = emptyList(),
        selectedAuditFilter = null,
        onSelectAuditFilter = {},
        onExtendSession = {},
        onExportAuditLog = { "" },
        onJumpToNodes = {},
        onJumpToAssignments = {},
        gloveFriendly = true,
        palette = SunlightAdminPalette
    )
}
