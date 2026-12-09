package com.meshlink.app.ui.admin

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.meshlink.app.R
import com.meshlink.app.data.remote.AdminUserDto
import com.meshlink.app.data.remote.AuditLogDto
import com.meshlink.app.data.remote.DeviceSummaryDto
import com.meshlink.app.ui.components.NexusCard
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.floor

@Composable
internal fun IncidentMapPreviewBox(
    latitude: Double,
    longitude: Double,
    label: String,
    modifier: Modifier = Modifier
) {
    val snappedCell = remember(latitude, longitude) {
        "cell_${floor(latitude / 0.08).toInt()}_${floor(longitude / 0.08).toInt()}"
    }
    val coordsText = remember(latitude, longitude) {
        String.format(Locale.US, "%.5f, %.5f", latitude, longitude)
    }
    val gridLineColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
    val pinColor = MaterialTheme.colorScheme.error

    val mapPreviewCd = stringResource(R.string.admin_map_preview_cd, label, coordsText, snappedCell)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                shape = RoundedCornerShape(8.dp)
            )
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(8.dp)
            )
            .padding(8.dp)
            .semantics {
                contentDescription = mapPreviewCd
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .background(Color(0xFF101820), RoundedCornerShape(6.dp))
                .border(1.dp, gridLineColor, RoundedCornerShape(6.dp))
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val step = size.width / 4f
                for (i in 1..3) {
                    drawLine(gridLineColor, Offset(step * i, 0f), Offset(step * i, size.height), strokeWidth = 1f)
                    drawLine(gridLineColor, Offset(0f, step * i), Offset(size.width, step * i), strokeWidth = 1f)
                }
                val center = Offset(size.width / 2f, size.height / 2f)
                drawCircle(color = pinColor.copy(alpha = 0.25f), radius = 14f, center = center)
                drawCircle(color = pinColor, radius = 5f, center = center)
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Default.LocationOn, contentDescription = null, modifier = Modifier.size(14.dp), tint = pinColor)
                Text(
                    text = stringResource(R.string.admin_incident_fix_preview),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = coordsText,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(R.string.admin_map_cell, snappedCell),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
internal fun DeviceManagementCard(
    device: DeviceSummaryDto,
    onUpdateStatus: (String) -> Unit
) {
    val formatter = remember { SimpleDateFormat("MMM dd HH:mm", Locale.getDefault()) }
    val neverLabel = stringResource(R.string.common_never)
    val lastSeenLabel = device.last_seen_at?.let {
        val ms = if (it < 1_000_000_000_000L) it * 1000 else it
        formatter.format(Date(ms))
    } ?: neverLabel
    val isRevoked = device.status.equals("REVOKED", ignoreCase = true)

    NexusCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = device.device_id,
                        style = MaterialTheme.typography.titleSmall,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.admin_device_role_seen, device.role, lastSeenLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    color = if (isRevoked) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = device.status.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isRevoked) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isRevoked) {
                    Button(
                        onClick = { onUpdateStatus("ACTIVE") },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(stringResource(R.string.admin_reactivate_device))
                    }
                } else {
                    Button(
                        onClick = { onUpdateStatus("REVOKED") },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(stringResource(R.string.admin_revoke_device))
                    }
                }
            }
        }
    }
}

@Composable
internal fun UserManagementCard(
    user: AdminUserDto,
    onChangeRole: (String) -> Unit,
    onToggleActive: (Boolean) -> Unit
) {
    val roles = listOf("operator", "dispatcher", "commander", "viewer", "auditor")
    NexusCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(user.username, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    val activeText = stringResource(
                        if (user.is_active) R.string.admin_user_active else R.string.admin_user_suspended
                    )
                    Text(
                        text = stringResource(R.string.admin_user_role_status, user.role.uppercase(), activeText),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = { onToggleActive(!user.is_active) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(stringResource(if (user.is_active) R.string.admin_suspend else R.string.admin_activate))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                roles.take(3).forEach { r ->
                    FilterChip(
                        selected = user.role.equals(r, ignoreCase = true),
                        onClick = { if (!user.role.equals(r, ignoreCase = true)) onChangeRole(r) },
                        label = { Text(r) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun AuditLogRowCard(log: AuditLogDto) {
    val formatter = remember { SimpleDateFormat("MMM dd HH:mm:ss", Locale.getDefault()) }
    val ms = if (log.created_at < 1_000_000_000_000L) log.created_at * 1000 else log.created_at
    NexusCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = log.event_type,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = formatter.format(Date(ms)),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = stringResource(
                    R.string.admin_audit_actor_target,
                    log.actor_id ?: "-",
                    log.target_type ?: "-",
                    log.target_id ?: "-"
                ),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
internal fun CreateAdminUserDialog(
    onDismiss: () -> Unit,
    onCreate: (username: String, email: String?, password: String, role: String) -> Unit
) {
    var username by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var selectedRole by remember { mutableStateOf("dispatcher") }
    val roles = listOf("operator", "dispatcher", "commander", "viewer", "auditor")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.admin_create_account_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(stringResource(R.string.admin_username_min)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text(stringResource(R.string.admin_email_optional)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.admin_password_min)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    roles.take(3).forEach { r ->
                        FilterChip(
                            selected = selectedRole == r,
                            onClick = { selectedRole = r },
                            label = { Text(r) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(username, email, password, selectedRole) },
                enabled = username.trim().length >= 3 && password.length >= 6,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text(stringResource(R.string.admin_create_upper))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text(stringResource(R.string.common_cancel_upper))
            }
        }
    )
}
