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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshlink.app.R
import com.meshlink.app.ui.admin.AdminConfigUi
import com.meshlink.app.ui.admin.components.AdminConfirmDialog
import com.meshlink.app.ui.admin.components.AdminPalette
import com.meshlink.app.ui.admin.components.DarkAdminPalette
import com.meshlink.app.ui.admin.components.StatusBadge
import com.meshlink.app.ui.admin.components.SunlightAdminPalette

@Composable
fun AdminConfigTab(
    config: AdminConfigUi,
    onSetUseNearby: (Boolean) -> Unit,
    onSetUseMeshtastic: (Boolean) -> Unit,
    onSetBatteryOptimization: (Boolean) -> Unit,
    gloveFriendly: Boolean = false,
    palette: AdminPalette = DarkAdminPalette,
    modifier: Modifier = Modifier
) {
    var showResetDialog by remember { mutableStateOf(false) }
    val minTargetHeight = if (gloveFriendly) 56.dp else 48.dp

    val stateActive = stringResource(R.string.admin_config_state_active)
    val stateDisabled = stringResource(R.string.admin_config_state_disabled)
    val stateSaving = stringResource(R.string.admin_config_state_saving)

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("config_list")
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surface, RoundedCornerShape(8.dp))
                    .border(1.dp, palette.border, RoundedCornerShape(8.dp))
                    .padding(14.dp)
            ) {
                Text(
                    text = stringResource(R.string.admin_config_transports_title),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                    letterSpacing = 0.5.sp,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = stringResource(R.string.admin_config_transports_desc),
                    fontSize = 11.sp,
                    color = palette.textMuted
                )

                Spacer(modifier = Modifier.height(12.dp))

                ConfigSwitchRow(
                    title = stringResource(R.string.admin_config_nearby_title),
                    description = stringResource(R.string.admin_config_nearby_desc),
                    effectiveState = if (config.useNearby) stateActive else stateDisabled,
                    icon = Icons.Filled.Router,
                    checked = config.useNearby,
                    onCheckedChange = onSetUseNearby,
                    minHeight = minTargetHeight,
                    palette = palette
                )

                Spacer(modifier = Modifier.height(8.dp))

                ConfigSwitchRow(
                    title = stringResource(R.string.admin_config_meshtastic_title),
                    description = stringResource(R.string.admin_config_meshtastic_desc),
                    effectiveState = if (config.useMeshtastic) stateActive else stateDisabled,
                    icon = Icons.Filled.Radio,
                    checked = config.useMeshtastic,
                    onCheckedChange = onSetUseMeshtastic,
                    minHeight = minTargetHeight,
                    palette = palette
                )
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surface, RoundedCornerShape(8.dp))
                    .border(1.dp, palette.border, RoundedCornerShape(8.dp))
                    .padding(14.dp)
            ) {
                Text(
                    text = stringResource(R.string.admin_config_power_title),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                    letterSpacing = 0.5.sp,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = stringResource(R.string.admin_config_power_desc),
                    fontSize = 11.sp,
                    color = palette.textMuted
                )

                Spacer(modifier = Modifier.height(12.dp))

                ConfigSwitchRow(
                    title = stringResource(R.string.admin_config_battery_title),
                    description = stringResource(R.string.admin_config_battery_desc),
                    effectiveState = if (config.batteryOptimization) stateSaving else stateActive,
                    icon = Icons.Filled.BatterySaver,
                    checked = config.batteryOptimization,
                    onCheckedChange = onSetBatteryOptimization,
                    minHeight = minTargetHeight,
                    palette = palette
                )
            }
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(palette.panel)
                    .border(1.dp, palette.border, RoundedCornerShape(6.dp))
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.admin_config_reset_title),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                    Text(
                        text = stringResource(R.string.admin_config_reset_summary),
                        fontSize = 11.sp,
                        color = palette.textMuted
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Button(
                    onClick = { showResetDialog = true },
                    shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.primaryButtonBg,
                        contentColor = palette.primaryButtonFg
                    ),
                    modifier = Modifier.heightIn(min = minTargetHeight)
                ) {
                    Icon(imageVector = Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.admin_config_reset_cta), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    if (showResetDialog) {
        AdminConfirmDialog(
            title = stringResource(R.string.admin_config_reset_dialog_title),
            message = stringResource(R.string.admin_config_reset_dialog_message),
            confirmLabel = stringResource(R.string.admin_config_reset_confirm),
            dismissLabel = stringResource(R.string.admin_cancel),
            isDestructive = false,
            gloveFriendly = gloveFriendly,
            palette = palette,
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
    effectiveState: String,
    icon: ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    minHeight: Dp,
    palette: AdminPalette
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .clip(RoundedCornerShape(6.dp))
            .background(palette.background)
            .border(1.dp, palette.border, RoundedCornerShape(6.dp))
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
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
                    tint = if (checked) palette.accent else palette.textMuted,
                    modifier = Modifier
                        .size(20.dp)
                        .padding(top = 2.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = title,
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    StatusBadge(
                        label = effectiveState,
                        icon = if (checked) Icons.Filled.CheckCircle else Icons.Filled.PowerSettingsNew,
                        statusColor = if (checked) palette.okFg else palette.textMuted,
                        palette = palette
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier.heightIn(min = minHeight),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = palette.primaryButtonFg,
                    checkedTrackColor = palette.primaryButtonBg,
                    uncheckedThumbColor = palette.textMuted,
                    uncheckedTrackColor = palette.panel
                )
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = description,
            color = palette.textSecondary,
            fontSize = 11.sp,
            lineHeight = 16.sp
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0B0F19)
@Composable
private fun AdminConfigDarkPreview() {
    AdminConfigTab(
        config = AdminConfigUi(useNearby = true, useMeshtastic = true, batteryOptimization = false),
        onSetUseNearby = {},
        onSetUseMeshtastic = {},
        onSetBatteryOptimization = {},
        palette = DarkAdminPalette
    )
}

@Preview(showBackground = true, backgroundColor = 0xFFF8FAFC)
@Composable
private fun AdminConfigSunlightPreview() {
    AdminConfigTab(
        config = AdminConfigUi(),
        onSetUseNearby = {},
        onSetUseMeshtastic = {},
        onSetBatteryOptimization = {},
        gloveFriendly = true,
        palette = SunlightAdminPalette
    )
}
