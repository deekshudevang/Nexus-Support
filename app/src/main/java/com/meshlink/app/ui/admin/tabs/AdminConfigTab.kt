package com.meshlink.app.ui.admin.tabs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshlink.app.ui.admin.AdminConfigUi
import com.meshlink.app.ui.admin.components.AdminConfirmDialog
import com.meshlink.app.ui.components.NexusCard

@Composable
fun AdminConfigTab(
    config: AdminConfigUi,
    onSetUseNearby: (Boolean) -> Unit,
    onSetUseMeshtastic: (Boolean) -> Unit,
    onSetBatteryOptimization: (Boolean) -> Unit,
    gloveFriendly: Boolean = false,
    modifier: Modifier = Modifier
) {
    var showResetDialog by remember { mutableStateOf(false) }
    val minTargetHeight = if (gloveFriendly) 56.dp else 48.dp

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Section: Mesh Transports
        item {
            NexusCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "MESH TRANSPORT PROTOCOLS",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFF8FAFC),
                        letterSpacing = 0.5.sp
                    )
                    Text(
                        text = "Configure active physical and radio transmission channels",
                        fontSize = 11.sp,
                        color = Color(0xFF94A3B8)
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    ConfigSwitchRow(
                        title = "Google Nearby Connections (BLE + Wi-Fi Direct)",
                        description = "High-bandwidth peer-to-peer mesh between Android smartphones. Essential for local file, telemetry, and voice transfers.",
                        icon = Icons.Filled.Router,
                        checked = config.useNearby,
                        onCheckedChange = onSetUseNearby,
                        minHeight = minTargetHeight
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    ConfigSwitchRow(
                        title = "Meshtastic LoRa Radio Bridge",
                        description = "Ultra-long-range off-grid radio link (865-867 MHz in India). Conserves phone battery by routing packets over LoRa nodes.",
                        icon = Icons.Filled.Radio,
                        checked = config.useMeshtastic,
                        onCheckedChange = onSetUseMeshtastic,
                        minHeight = minTargetHeight
                    )
                }
            }
        }

        // Section: Power & Reliability
        item {
            NexusCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "POWER & DISPATCH RELIABILITY",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFF8FAFC),
                        letterSpacing = 0.5.sp
                    )
                    Text(
                        text = "Tradeoff between continuous BLE scanning and battery life",
                        fontSize = 11.sp,
                        color = Color(0xFF94A3B8)
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    ConfigSwitchRow(
                        title = "Adaptive Battery Saver",
                        description = "When enabled, duty-cycles background mesh discovery to extend field device operation up to 36 hours. Disable for continuous emergency beaconing.",
                        icon = Icons.Filled.BatterySaver,
                        checked = config.batteryOptimization,
                        onCheckedChange = onSetBatteryOptimization,
                        minHeight = minTargetHeight
                    )
                }
            }
        }

        // Section: Safe Defaults Reset
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF1E293B))
                    .border(1.dp, Color(0xFF334155), RoundedCornerShape(6.dp))
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "SAFE OPERATIONAL DEFAULTS",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFF8FAFC)
                    )
                    Text(
                        text = "Nearby=ON, Meshtastic=OFF, Battery Saver=ON",
                        fontSize = 11.sp,
                        color = Color(0xFF94A3B8)
                    )
                }

                Button(
                    onClick = { showResetDialog = true },
                    shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF334155),
                        contentColor = Color(0xFFF8FAFC)
                    ),
                    modifier = Modifier.heightIn(min = minTargetHeight)
                ) {
                    Icon(imageVector = Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("RESET", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    if (showResetDialog) {
        AdminConfirmDialog(
            title = "Reset Configuration to Safe Defaults?",
            message = "This will enable Google Nearby transport, disable Meshtastic LoRa, and enable Adaptive Battery Saver. All field routing parameters will be restored to certified base settings.",
            confirmLabel = "RESTORE DEFAULTS",
            dismissLabel = "CANCEL",
            isDestructive = false,
            onConfirm = {
                onSetUseNearby(true)
                onSetUseMeshtastic(false)
                onSetBatteryOptimization(true)
                showResetDialog = false
            },
            onDismiss = { showResetDialog = false }
        )
    }
}

@Composable
private fun ConfigSwitchRow(
    title: String,
    description: String,
    icon: ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    minHeight: androidx.compose.ui.unit.Dp
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF111827))
            .border(1.dp, Color(0xFF334155), RoundedCornerShape(6.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (checked) Color(0xFF38BDF8) else Color(0xFF64748B),
                modifier = Modifier
                    .size(20.dp)
                    .padding(top = 2.dp)
            )

            Spacer(modifier = Modifier.width(10.dp))

            Column {
                Text(
                    text = title,
                    color = Color(0xFFF8FAFC),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Color(0xFF2563EB),
                uncheckedThumbColor = Color(0xFF94A3B8),
                uncheckedTrackColor = Color(0xFF1E293B)
            )
        )
    }
}
