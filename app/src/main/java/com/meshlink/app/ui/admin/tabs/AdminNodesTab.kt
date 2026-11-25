package com.meshlink.app.ui.admin.tabs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.BatteryUnknown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Radio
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshlink.app.ui.admin.AdminNodeUi
import com.meshlink.app.ui.admin.components.AdminEmptyState
import com.meshlink.app.ui.admin.components.StatusBadge
import com.meshlink.app.ui.components.MeshAvatar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminNodesTab(
    nodes: List<AdminNodeUi>,
    gloveFriendly: Boolean = false,
    modifier: Modifier = Modifier
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf("ALL") }
    var inspectNode by remember { mutableStateOf<AdminNodeUi?>(null) }
    val clipboardManager = LocalClipboardManager.current
    val minTargetHeight = if (gloveFriendly) 56.dp else 48.dp

    val filteredNodes = remember(nodes, searchQuery, selectedFilter) {
        nodes.filter { node ->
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
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        // Search field
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search by node name or device ID...", color = Color(0xFF64748B), fontSize = 12.sp) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                    tint = Color(0xFF94A3B8),
                    modifier = Modifier.size(18.dp)
                )
            },
            trailingIcon = {
                if (searchQuery.isNotBlank()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Clear search",
                            tint = Color(0xFF94A3B8),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Color(0xFF38BDF8),
                unfocusedBorderColor = Color(0xFF334155),
                focusedTextColor = Color(0xFFF8FAFC),
                unfocusedTextColor = Color(0xFFF8FAFC),
                cursorColor = Color(0xFF38BDF8)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = minTargetHeight)
        )

        Spacer(modifier = Modifier.height(8.dp))

        // Filter chips
        val filterOptions = listOf("ALL", "CONNECTED", "ROUTED", "VERIFIED")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            filterOptions.forEach { opt ->
                FilterChip(
                    selected = selectedFilter == opt,
                    onClick = { selectedFilter = opt },
                    label = {
                        Text(
                            text = "$opt (${if (opt == "ALL") nodes.size else nodes.count { 
                                when (opt) {
                                    "CONNECTED" -> it.connectionState == "CONNECTED"
                                    "ROUTED" -> it.connectionState == "MESH_ROUTE" || it.role == "RELAY"
                                    "VERIFIED" -> it.isVerified
                                    else -> false
                                }
                            }})",
                            fontSize = 11.sp,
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

        Spacer(modifier = Modifier.height(10.dp))

        if (filteredNodes.isEmpty()) {
            AdminEmptyState(
                icon = Icons.Filled.Devices,
                title = "No Nodes Found",
                description = if (searchQuery.isNotBlank()) {
                    "No discovered or mesh nodes match '$searchQuery'."
                } else {
                    "No active mesh peers or known devices registered on local gateway."
                }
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
                        onClick = { inspectNode = node }
                    )
                }
            }
        }
    }

    // Node Inspection Bottom Sheet
    inspectNode?.let { node ->
        ModalBottomSheet(
            onDismissRequest = { inspectNode = null },
            sheetState = rememberModalBottomSheetState(),
            containerColor = Color(0xFF111827),
            contentColor = Color(0xFFF8FAFC)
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
                        text = "NODE TELEMETRY INSPECTOR",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF94A3B8),
                        letterSpacing = 0.5.sp
                    )
                    IconButton(onClick = { inspectNode = null }) {
                        Icon(imageVector = Icons.Filled.Close, contentDescription = "Close sheet", tint = Color(0xFF94A3B8))
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = node.displayName,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFF8FAFC)
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Detail Items
                DetailRow("Device ID", node.deviceId, onCopy = {
                    clipboardManager.setText(AnnotatedString(node.deviceId))
                })
                DetailRow("Connection State", node.connectionState)
                DetailRow(
                    "Battery Level",
                    if (node.batteryLevel != null) "${node.batteryLevel}%" else "Not reported (truthful telemetry)"
                )
                DetailRow("Role", node.role)
                DetailRow("SAS Verification", if (node.isVerified) "VERIFIED (Cryptographic SAS match)" else "UNVERIFIED")

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun AdminNodeCard(
    node: AdminNodeUi,
    minHeight: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit
) {
    val isConnected = node.connectionState == "CONNECTED"
    val stateColor = when (node.connectionState) {
        "CONNECTED" -> Color(0xFF22C55E)
        "MESH_ROUTE" -> Color(0xFF38BDF8)
        "DISCOVERED" -> Color(0xFFF59E0B)
        else -> Color(0xFF94A3B8)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF1E293B))
            .border(1.dp, Color(0xFF334155), RoundedCornerShape(6.dp))
            .clickable(role = Role.Button, onClickLabel = "Inspect node ${node.displayName}", onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            MeshAvatar(
                name = node.displayName,
                size = 36.dp
            )

            Spacer(modifier = Modifier.width(10.dp))

            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = node.displayName,
                        color = Color(0xFFF8FAFC),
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
                            tint = Color(0xFF22C55E),
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))

                Text(
                    text = "ID: ${node.deviceId.take(12)}...  •  Role: ${node.role}",
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Column(horizontalAlignment = Alignment.End) {
            StatusBadge(
                label = node.connectionState,
                icon = Icons.Filled.Router,
                statusColor = stateColor
            )

            Spacer(modifier = Modifier.height(4.dp))

            // Truthful battery display
            val batteryText = if (node.batteryLevel != null) "${node.batteryLevel}%" else "Unknown"
            val batteryColor = if (node.batteryLevel != null && node.batteryLevel < 20) Color(0xFFEF4444) else Color(0xFF94A3B8)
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
    onCopy: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .background(Color(0xFF0B0F19), RoundedCornerShape(4.dp))
            .border(1.dp, Color(0xFF334155), RoundedCornerShape(4.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label.uppercase(), fontSize = 10.sp, color = Color(0xFF94A3B8), fontWeight = FontWeight.Bold)
            Text(text = value, fontSize = 12.sp, color = Color(0xFFF8FAFC), fontFamily = FontFamily.Monospace)
        }
        if (onCopy != null) {
            IconButton(onClick = onCopy) {
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = "Copy $label",
                    tint = Color(0xFF38BDF8),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
