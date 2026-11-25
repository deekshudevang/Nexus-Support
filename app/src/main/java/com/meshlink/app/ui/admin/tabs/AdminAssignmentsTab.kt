package com.meshlink.app.ui.admin.tabs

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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshlink.app.ui.admin.AdminAssignmentUi
import com.meshlink.app.ui.admin.components.AdminEmptyState
import com.meshlink.app.ui.admin.components.StatusBadge
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AdminAssignmentsTab(
    assignments: List<AdminAssignmentUi>,
    onUpdateStatus: (String, String) -> Unit,
    gloveFriendly: Boolean = false,
    modifier: Modifier = Modifier
) {
    var selectedFilter by remember { mutableStateOf("ALL") }
    val minTargetHeight = if (gloveFriendly) 56.dp else 48.dp

    val filteredAssignments = remember(assignments, selectedFilter) {
        if (selectedFilter == "ALL") assignments else assignments.filter { it.status == selectedFilter }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        // Status filter chips
        val statusOptions = listOf("ALL", "OFFERED", "DISPATCHED", "ACCEPTED", "COMPLETED")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            statusOptions.forEach { opt ->
                val count = if (opt == "ALL") assignments.size else assignments.count { it.status == opt }
                FilterChip(
                    selected = selectedFilter == opt,
                    onClick = { selectedFilter = opt },
                    label = {
                        Text(
                            text = "$opt ($count)",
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

        if (filteredAssignments.isEmpty()) {
            AdminEmptyState(
                icon = Icons.Filled.Assignment,
                title = "No Assignments Found",
                description = "No field assignments registered with status '$selectedFilter'."
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredAssignments, key = { it.id }) { assignment ->
                    AssignmentCard(
                        assignment = assignment,
                        minTargetHeight = minTargetHeight,
                        onUpdateStatus = onUpdateStatus
                    )
                }
            }
        }
    }
}

@Composable
private fun AssignmentCard(
    assignment: AdminAssignmentUi,
    minTargetHeight: androidx.compose.ui.unit.Dp,
    onUpdateStatus: (String, String) -> Unit
) {
    val statusColor = when (assignment.status) {
        "OFFERED", "DISPATCHED" -> Color(0xFFF59E0B)
        "ACCEPTED" -> Color(0xFF38BDF8)
        "COMPLETED" -> Color(0xFF22C55E)
        else -> Color(0xFF94A3B8)
    }

    val priorityColor = when (assignment.priority) {
        1 -> Color(0xFFEF4444)
        2 -> Color(0xFFF59E0B)
        else -> Color(0xFF38BDF8)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF1E293B))
            .border(1.dp, Color(0xFF334155), RoundedCornerShape(6.dp))
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusBadge(
                    label = "P${assignment.priority}",
                    icon = Icons.Filled.Warning,
                    statusColor = priorityColor
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "INCIDENT #${assignment.incidentId.take(8)}",
                    color = Color(0xFFF8FAFC),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }

            StatusBadge(
                label = assignment.status,
                icon = Icons.Filled.Assignment,
                statusColor = statusColor
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = assignment.description.ifBlank { "No description provided for operational task." },
            color = Color(0xFFCBD5E1),
            fontSize = 12.sp,
            lineHeight = 16.sp
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = "Responder: ${assignment.responderId.ifBlank { "Unassigned" }}  •  Role: ${assignment.role}",
            color = Color(0xFF94A3B8),
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace
        )

        Spacer(modifier = Modifier.height(10.dp))

        // 1-Tap Quick Action Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            when (assignment.status) {
                "OFFERED", "DISPATCHED" -> {
                    Button(
                        onClick = { onUpdateStatus(assignment.id, "ACCEPTED") },
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF2563EB),
                            contentColor = Color.White
                        ),
                        modifier = Modifier.heightIn(min = minTargetHeight)
                    ) {
                        Icon(imageVector = Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("MARK ACCEPTED", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                "ACCEPTED" -> {
                    Button(
                        onClick = { onUpdateStatus(assignment.id, "COMPLETED") },
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF16A34A),
                            contentColor = Color.White
                        ),
                        modifier = Modifier.heightIn(min = minTargetHeight)
                    ) {
                        Icon(imageVector = Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("MARK COMPLETED", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                else -> {
                    Text(
                        text = "Task Finalized",
                        color = Color(0xFF64748B),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}
