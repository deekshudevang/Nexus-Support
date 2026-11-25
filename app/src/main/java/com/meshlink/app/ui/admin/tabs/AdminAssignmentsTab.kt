package com.meshlink.app.ui.admin.tabs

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assignment
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshlink.app.R
import com.meshlink.app.ui.admin.AdminAssignmentUi
import com.meshlink.app.ui.admin.components.AdminEmptyState
import com.meshlink.app.ui.admin.components.AdminPalette
import com.meshlink.app.ui.admin.components.DarkAdminPalette
import com.meshlink.app.ui.admin.components.StatusBadge
import com.meshlink.app.ui.admin.components.SunlightAdminPalette
import kotlinx.coroutines.launch

@Composable
fun AdminAssignmentsTab(
    assignments: List<AdminAssignmentUi>,
    selectedStatusFilter: String = "ALL",
    onSelectStatusFilter: (String) -> Unit = {},
    onUpdateStatus: (String, String) -> Unit,
    gloveFriendly: Boolean = false,
    palette: AdminPalette = DarkAdminPalette,
    modifier: Modifier = Modifier
) {
    var selectedPriorityFilter by remember { mutableStateOf("ALL") }
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val minTargetHeight = if (gloveFriendly) 56.dp else 48.dp

    val undoLabel = stringResource(R.string.admin_assignments_undo)
    val updatedTemplate = stringResource(R.string.admin_assignments_updated_msg, "%s")

    val filteredAssignments = remember(assignments, selectedStatusFilter, selectedPriorityFilter) {
        assignments.filter { item ->
            val matchesStatus = selectedStatusFilter == "ALL" || item.status == selectedStatusFilter
            val matchesPriority = when (selectedPriorityFilter) {
                "P1" -> item.priority == 1
                "P2" -> item.priority == 2
                "P3+" -> item.priority >= 3
                else -> true
            }
            matchesStatus && matchesPriority
        }
    }

    val transitionWithUndo: (AdminAssignmentUi, String) -> Unit = { assignment, nextStatus ->
        val previousStatus = assignment.status
        onUpdateStatus(assignment.id, nextStatus)
        coroutineScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = snackbarHostState.showSnackbar(
                message = String.format(updatedTemplate, nextStatus),
                actionLabel = undoLabel,
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) {
                onUpdateStatus(assignment.id, previousStatus)
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(12.dp)
        ) {
            val statusOptions = listOf("ALL", "OFFERED", "DISPATCHED", "ACCEPTED", "COMPLETED")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                statusOptions.forEach { opt ->
                    val count = if (opt == "ALL") assignments.size else assignments.count { it.status == opt }
                    FilterChip(
                        selected = selectedStatusFilter == opt,
                        onClick = { onSelectStatusFilter(opt) },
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

            val priorityOptions = listOf("ALL", "P1", "P2", "P3+")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                priorityOptions.forEach { p ->
                    FilterChip(
                        selected = selectedPriorityFilter == p,
                        onClick = { selectedPriorityFilter = p },
                        label = {
                            Text(
                                text = "Priority: $p",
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

            Spacer(modifier = Modifier.height(10.dp))

            if (filteredAssignments.isEmpty()) {
                AdminEmptyState(
                    icon = Icons.Filled.Assignment,
                    title = stringResource(R.string.admin_assignments_empty_title),
                    description = stringResource(R.string.admin_assignments_empty_desc),
                    palette = palette,
                    modifier = Modifier.verticalScroll(rememberScrollState())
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
                            palette = palette,
                            onUpdateStatus = { nextStatus -> transitionWithUndo(assignment, nextStatus) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AssignmentCard(
    assignment: AdminAssignmentUi,
    minTargetHeight: Dp,
    palette: AdminPalette,
    onUpdateStatus: (String) -> Unit
) {
    val statusColor = when (assignment.status) {
        "OFFERED", "DISPATCHED" -> palette.warnFg
        "ACCEPTED" -> palette.accent
        "COMPLETED" -> palette.okFg
        else -> palette.textMuted
    }

    val priorityColor = when (assignment.priority) {
        1 -> palette.criticalFg
        2 -> palette.warnFg
        else -> palette.accent
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(palette.panel)
            .border(1.dp, palette.border, RoundedCornerShape(6.dp))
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
                    statusColor = priorityColor,
                    palette = palette
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "#${assignment.incidentId.take(8)}",
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }

            StatusBadge(
                label = assignment.status,
                icon = Icons.Filled.Assignment,
                statusColor = statusColor,
                palette = palette
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = assignment.description.ifBlank { stringResource(R.string.admin_assignments_no_desc) },
            color = palette.textSecondary,
            fontSize = 12.sp,
            lineHeight = 16.sp
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = "Responder: ${assignment.responderId.ifBlank { "Unassigned" }} • Role: ${assignment.role}",
            color = palette.textMuted,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace
        )

        Spacer(modifier = Modifier.height(10.dp))

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            when (assignment.status) {
                "OFFERED", "DISPATCHED" -> {
                    Button(
                        onClick = { onUpdateStatus("ACCEPTED") },
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.primaryButtonBg,
                            contentColor = palette.primaryButtonFg
                        ),
                        modifier = Modifier.heightIn(min = minTargetHeight)
                    ) {
                        Icon(imageVector = Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.admin_assignments_mark_accepted), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                "ACCEPTED" -> {
                    Button(
                        onClick = { onUpdateStatus("COMPLETED") },
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.okFg,
                            contentColor = palette.background
                        ),
                        modifier = Modifier.heightIn(min = minTargetHeight)
                    ) {
                        Icon(imageVector = Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.admin_assignments_mark_completed), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                else -> {
                    Text(
                        text = stringResource(R.string.admin_assignments_finalized),
                        color = palette.textMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0B0F19)
@Composable
private fun AdminAssignmentsLoadedPreview() {
    AdminAssignmentsTab(
        assignments = listOf(
            AdminAssignmentUi("a1", "inc-104", "SAR-1", "MEDIC", "OFFERED", 1, "Evacuate ridge camp", 1000L)
        ),
        onUpdateStatus = { _, _ -> },
        palette = DarkAdminPalette
    )
}

@Preview(showBackground = true, backgroundColor = 0xFFF8FAFC)
@Composable
private fun AdminAssignmentsEmptySunlightPreview() {
    AdminAssignmentsTab(assignments = emptyList(), onUpdateStatus = { _, _ -> }, palette = SunlightAdminPalette)
}
