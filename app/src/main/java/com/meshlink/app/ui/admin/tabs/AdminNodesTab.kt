package com.meshlink.app.ui.admin.tabs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.BatteryUnknown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshlink.app.R
import com.meshlink.app.ui.admin.AdminNodeUi
import com.meshlink.app.ui.admin.components.AdminEmptyState
import com.meshlink.app.ui.admin.components.AdminPalette
import com.meshlink.app.ui.admin.components.DarkAdminPalette
import com.meshlink.app.ui.admin.components.StatusBadge
import com.meshlink.app.ui.admin.components.SunlightAdminPalette
import com.meshlink.app.ui.components.MeshAvatar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class NodeSortMode { RECENT, NAME, STATE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminNodesTab(
    nodes: List<AdminNodeUi>,
    selectedFilter: String = "ALL",
    onSelectFilter: (String) -> Unit = {},
    gloveFriendly: Boolean = false,
    palette: AdminPalette = DarkAdminPalette,
    modifier: Modifier = Modifier
) {
    var searchQuery by remember { mutableStateOf("") }
    var sortMode by remember { mutableStateOf(NodeSortMode.RECENT) }
    var inspectNode by remember { mutableStateOf<AdminNodeUi?>(null) }
    val clipboardManager = LocalClipboardManager.current
    val minTargetHeight = if (gloveFriendly) 56.dp else 48.dp

    val filteredNodes = remember(nodes, searchQuery, selectedFilter, sortMode) {
        val filtered = nodes.filter { node ->
            val matchesSearch = if (searchQuery.isBlank()) true else {
                node.displayName.contains(searchQuery, ignoreCase = true) ||
                    node.deviceId.contains(searchQuery, ignoreCase = true)
            }
            val matchesFilter = when (selectedFilter) {
                "CONNECTED" -> node.connectionState == "CONNECTED"
                "ROUTED" -> node.connectionState == "MESH_ROUTE" || node.role == "RELAY"
                "VERIFIED" -> node.isVerified
                else -> true
            }
            matchesSearch && matchesFilter
        }
        when (sortMode) {
            NodeSortMode.RECENT -> filtered.sortedByDescending { it.lastSeenTimestamp }
            NodeSortMode.NAME -> filtered.sortedBy { it.displayName.lowercase(Locale.US) }
            NodeSortMode.STATE -> filtered.sortedBy { it.connectionState }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = {
                Text(
                    text = stringResource(R.string.admin_nodes_search_placeholder),
                    color = palette.textMuted,
                    fontSize = 12.sp
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                    tint = palette.textMuted,
                    modifier = Modifier.size(18.dp)
                )
            },
            trailingIcon = {
                if (searchQuery.isNotBlank()) {
                    IconButton(
                        onClick = { searchQuery = "" },
                        modifier = Modifier.size(minTargetHeight)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.admin_nodes_clear_search),
                            tint = palette.textMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = palette.accent,
                unfocusedBorderColor = palette.border,
                focusedTextColor = palette.textPrimary,
                unfocusedTextColor = palette.textPrimary,
                cursorColor = palette.accent
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = minTargetHeight)
        )

        Spacer(modifier = Modifier.height(8.dp))

        val filterOptions = listOf("ALL", "CONNECTED", "ROUTED", "VERIFIED")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            filterOptions.forEach { opt ->
                val count = if (opt == "ALL") nodes.size else nodes.count {
                    when (opt) {
                        "CONNECTED" -> it.connectionState == "CONNECTED"
                        "ROUTED" -> it.connectionState == "MESH_ROUTE" || it.role == "RELAY"
                        "VERIFIED" -> it.isVerified
                        else -> false
                    }
                }
                FilterChip(
                    selected = selectedFilter == opt,
                    onClick = { onSelectFilter(opt) },
                    label = {
                        Text(
                            text = "$opt ($count)",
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

        Spacer(modifier = Modifier.height(6.dp))

        // Sort Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.admin_nodes_sort_label),
                color = palette.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            listOf(
                NodeSortMode.RECENT to R.string.admin_nodes_sort_recent,
                NodeSortMode.NAME to R.string.admin_nodes_sort_name,
                NodeSortMode.STATE to R.string.admin_nodes_sort_state
            ).forEach { (mode, labelRes) ->
                FilterChip(
                    selected = sortMode == mode,
                    onClick = { sortMode = mode },
                    label = {
                        Text(
                            text = stringResource(labelRes),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    },
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier.heightIn(min = minTargetHeight),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = palette.primaryButtonBg,
                        selectedLabelColor = palette.primaryButtonFg,
                        containerColor = palette.surface,
                        labelColor = palette.textSecondary
                    )
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (filteredNodes.isEmpty()) {
            AdminEmptyState(
                icon = Icons.Filled.Devices,
                title = stringResource(R.string.admin_nodes_empty_title),
                description = if (searchQuery.isNotBlank()) {
                    stringResource(R.string.admin_nodes_empty_search, searchQuery)
                } else {
                    stringResource(R.string.admin_nodes_empty_idle)
                },
                palette = palette,
                modifier = Modifier.verticalScroll(rememberScrollState())
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredNodes, key = { it.deviceId }) { node ->
                    AdminNodeCard(
                        node = node,
                        minHeight = minTargetHeight,
                        palette = palette,
                        onClick = { inspectNode = node }
                    )
                }
            }
        }
    }

    inspectNode?.let { node ->
        val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US) }
        val lastSeenStr = if (node.lastSeenTimestamp > 0L) {
            stringResource(R.string.admin_nodes_last_seen, dateFormat.format(Date(node.lastSeenTimestamp)))
        } else {
            stringResource(R.string.admin_nodes_last_seen_unknown)
        }

        ModalBottomSheet(
            onDismissRequest = { inspectNode = null },
            sheetState = rememberModalBottomSheetState(),
            containerColor = palette.surface,
            contentColor = palette.textPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.admin_nodes_inspector_title),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textMuted,
                        letterSpacing = 0.5.sp
                    )
                    IconButton(
                        onClick = { inspectNode = null },
                        modifier = Modifier.size(minTargetHeight)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.admin_nodes_close_sheet),
                            tint = palette.textMuted
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = node.displayName,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary
                )

                Spacer(modifier = Modifier.height(8.dp))

                DetailRow(
                    label = "Device Key Fingerprint / ID",
                    value = node.deviceId,
                    palette = palette,
                    minHeight = minTargetHeight,
                    copyDesc = stringResource(R.string.admin_nodes_copy_key),
                    onCopy = { clipboardManager.setText(AnnotatedString(node.deviceId)) }
                )
                DetailRow("Connection State", node.connectionState, palette, minTargetHeight)
                DetailRow(
                    "Battery Level",
                    if (node.batteryLevel != null) "${node.batteryLevel}%" else stringResource(R.string.admin_nodes_battery_unknown),
                    palette,
                    minTargetHeight
                )
                DetailRow("Telemetry Freshness", lastSeenStr, palette, minTargetHeight)
                DetailRow("Role", node.role, palette, minTargetHeight)
                DetailRow(
                    "SAS Verification",
                    stringResource(if (node.isVerified) R.string.admin_nodes_verified_sas else R.string.admin_nodes_unverified_sas),
                    palette,
                    minTargetHeight
                )

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun AdminNodeCard(
    node: AdminNodeUi,
    minHeight: Dp,
    palette: AdminPalette,
    onClick: () -> Unit
) {
    val dateFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val lastSeenLabel = if (node.lastSeenTimestamp > 0L) {
        stringResource(R.string.admin_nodes_last_seen, dateFormat.format(Date(node.lastSeenTimestamp)))
    } else {
        stringResource(R.string.admin_nodes_last_seen_unknown)
    }

    val stateColor = when (node.connectionState) {
        "CONNECTED" -> palette.okFg
        "MESH_ROUTE" -> palette.accent
        "DISCOVERED" -> palette.warnFg
        else -> palette.textMuted
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .clip(RoundedCornerShape(6.dp))
            .background(palette.panel)
            .border(1.dp, palette.border, RoundedCornerShape(6.dp))
            .clickable(role = Role.Button, onClickLabel = "Inspect node ${node.displayName}", onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            MeshAvatar(name = node.displayName, size = 36.dp)
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = node.displayName,
                        color = palette.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (node.isVerified) {
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = "Verified SAS key",
                            tint = palette.okFg,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${node.deviceId.take(12)} • ${node.role}",
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = lastSeenLabel,
                    color = palette.textMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Column(horizontalAlignment = Alignment.End) {
            StatusBadge(
                label = node.connectionState,
                icon = Icons.Filled.Router,
                statusColor = stateColor,
                palette = palette
            )
            Spacer(modifier = Modifier.height(4.dp))
            val batteryText = if (node.batteryLevel != null) {
                stringResource(R.string.admin_nodes_battery_percent, node.batteryLevel)
            } else {
                stringResource(R.string.admin_nodes_battery_unknown)
            }
            val batteryColor = if (node.batteryLevel != null && node.batteryLevel < 20) palette.criticalFg else palette.textMuted
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (node.batteryLevel == null) Icons.Filled.BatteryUnknown else Icons.Filled.BatteryFull,
                    contentDescription = null,
                    tint = batteryColor,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = batteryText,
                    color = batteryColor,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun DetailRow(
    label: String,
    value: String,
    palette: AdminPalette,
    minHeight: Dp,
    copyDesc: String = "",
    onCopy: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .background(palette.background, RoundedCornerShape(4.dp))
            .border(1.dp, palette.border, RoundedCornerShape(4.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label.uppercase(), fontSize = 10.sp, color = palette.textMuted, fontWeight = FontWeight.Bold)
            Text(text = value, fontSize = 12.sp, color = palette.textPrimary, fontFamily = FontFamily.Monospace)
        }
        if (onCopy != null) {
            IconButton(
                onClick = onCopy,
                modifier = Modifier.size(minHeight)
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = copyDesc,
                    tint = palette.accent,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0B0F19)
@Composable
private fun AdminNodesLoadedPreview() {
    AdminNodesTab(
        nodes = listOf(
            AdminNodeUi("dev-01", "Relay Alpha", "CONNECTED", 84, System.currentTimeMillis(), "RELAY", true),
            AdminNodeUi("dev-02", "Scout Beta", "KNOWN", null, 0L, "PEER", false)
        ),
        palette = DarkAdminPalette
    )
}

@Preview(showBackground = true, backgroundColor = 0xFFF8FAFC)
@Composable
private fun AdminNodesEmptySunlightPreview() {
    AdminNodesTab(nodes = emptyList(), palette = SunlightAdminPalette)
}
