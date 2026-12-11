package com.meshlink.app.ui.sos

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.MedicalServices
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshlink.app.R
import com.meshlink.app.domain.model.PowerOperationMode
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.ui.components.VerifyPeerDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SosScreen(viewModel: SosViewModel, onGuideClick: () -> Unit = {}, onDashboardClick: () -> Unit = {}) {
    val isBroadcasting by viewModel.isBroadcasting.collectAsState()
    val deliveryStatus by viewModel.deliveryStatus.collectAsState()
    val activeSosRecord by viewModel.activeSosRecord.collectAsState()
    val ackStage by viewModel.ackStage.collectAsState()
    val gpsFixAvailable by viewModel.gpsFixAvailable.collectAsState()
    val activeUplink by viewModel.activeUplink.collectAsState()
    val incidentType by viewModel.incidentType.collectAsState()
    val includeGps by viewModel.includeGps.collectAsState()
    val includeMedical by viewModel.includeMedical.collectAsState()
    val description by viewModel.description.collectAsState()
    val severity by viewModel.severity.collectAsState()
    val sentCount by viewModel.sentCount.collectAsState()
    val connectedPeerCount by viewModel.connectedPeerCount.collectAsState()
    val lastMeshError by viewModel.lastMeshError.collectAsState()
    val receivedSosAlerts by viewModel.receivedSosAlerts.collectAsState()
    val peerVerificationMap by viewModel.peerVerificationMap.collectAsState()
    val quarantinedBeacons by viewModel.quarantinedBeacons.collectAsState()
    val quickCountdownSec by viewModel.quickTriggerCountdownSec.collectAsState()
    val powerStatus by viewModel.powerStatus.collectAsState()
    var verifyDialogTarget by remember { mutableStateOf<Pair<String, SosViewModel.PeerVerificationMeta>?>(null) }

    val bg = MaterialTheme.colorScheme.background
    val primary = MaterialTheme.colorScheme.primary
    val errorColor = MaterialTheme.colorScheme.error
    val haptic = LocalHapticFeedback.current

    val sosScreenCd = stringResource(R.string.sos_screen_cd)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bg)
            .statusBarsPadding()
            .padding(horizontal = 24.dp)
            .verticalScroll(rememberScrollState())
            .semantics { contentDescription = sosScreenCd },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(20.dp))

        if (powerStatus.effectiveMode != PowerOperationMode.BALANCED) {
            SosPowerModeBanner(
                effectiveMode = powerStatus.effectiveMode,
                batteryPercent = powerStatus.levelPercent
            )
            Spacer(modifier = Modifier.height(12.dp))
        }

        if (quickCountdownSec != null) {
            QuickSosCountdownBanner(
                remainingSeconds = quickCountdownSec ?: 0,
                onCancel = { viewModel.cancelQuickSosCountdown() }
            )
            Spacer(modifier = Modifier.height(12.dp))
        }

        AnimatedVisibility(
            visible = isBroadcasting || deliveryStatus != SosViewModel.SosDeliveryState.IDLE,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                shape = RoundedCornerShape(16.dp),
                color = errorColor.copy(alpha = 0.1f),
                border = BorderStroke(1.dp, errorColor.copy(alpha = 0.35f))
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(16.dp).fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = stringResource(R.string.sos_active_alert_cd), tint = errorColor)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(if (isBroadcasting) R.string.sos_signal_active else R.string.sos_last_status),
                            color = errorColor,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = when (deliveryStatus) {
                            SosViewModel.SosDeliveryState.RESPONDER_ACKNOWLEDGED -> stringResource(R.string.sos_stage_responder_desc)
                            SosViewModel.SosDeliveryState.GATEWAY_ACKNOWLEDGED,
                            SosViewModel.SosDeliveryState.DELIVERED -> stringResource(R.string.sos_stage_gateway_desc)
                            SosViewModel.SosDeliveryState.PEER_ACKNOWLEDGED -> stringResource(R.string.sos_stage_hop_desc)
                            SosViewModel.SosDeliveryState.TRANSMITTING -> stringResource(R.string.sos_stage_transmitting_desc)
                            SosViewModel.SosDeliveryState.PENDING -> stringResource(R.string.sos_stage_pending_desc)
                            SosViewModel.SosDeliveryState.FAILED -> stringResource(R.string.sos_stage_failed_desc)
                            SosViewModel.SosDeliveryState.EXPIRED -> stringResource(R.string.sos_stage_expired_desc)
                            SosViewModel.SosDeliveryState.IDLE -> stringResource(R.string.sos_stage_idle_desc)
                        },
                        color = when (deliveryStatus) {
                            SosViewModel.SosDeliveryState.RESPONDER_ACKNOWLEDGED,
                            SosViewModel.SosDeliveryState.GATEWAY_ACKNOWLEDGED,
                            SosViewModel.SosDeliveryState.DELIVERED -> MaterialTheme.colorScheme.tertiary
                            SosViewModel.SosDeliveryState.PEER_ACKNOWLEDGED -> MaterialTheme.colorScheme.primary
                            SosViewModel.SosDeliveryState.FAILED,
                            SosViewModel.SosDeliveryState.EXPIRED -> errorColor
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SosAckStageStepper(
                        stage = ackStage,
                        hopAcked = activeSosRecord?.hopAckAt != null || deliveryStatus == SosViewModel.SosDeliveryState.PEER_ACKNOWLEDGED,
                        gatewayAcked = activeSosRecord?.gatewayAckAt != null ||
                            deliveryStatus == SosViewModel.SosDeliveryState.GATEWAY_ACKNOWLEDGED ||
                            deliveryStatus == SosViewModel.SosDeliveryState.DELIVERED,
                        responderAcked = activeSosRecord?.responderAckAt != null ||
                            deliveryStatus == SosViewModel.SosDeliveryState.RESPONDER_ACKNOWLEDGED
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.sos_tx_summary, sentCount, connectedPeerCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (lastMeshError != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, errorColor.copy(alpha = 0.4f))
            ) {
                Text(
                    text = lastMeshError!!.userMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .background(primary.copy(alpha = 0.1f), RoundedCornerShape(12.dp))
                    .clickable { viewModel.refreshGpsStatus() }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Icon(
                    Icons.Default.GpsFixed,
                    contentDescription = stringResource(R.string.sos_gps_status_cd),
                    tint = primary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = when {
                        !includeGps -> stringResource(R.string.sos_gps_disabled)
                        gpsFixAvailable -> stringResource(R.string.sos_gps_fix)
                        else -> stringResource(R.string.sos_gps_no_fix)
                    },
                    color = primary,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        Spacer(modifier = Modifier.height(28.dp))

        SosInteractiveButton(
            isBroadcasting = isBroadcasting,
            onToggle = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                viewModel.toggleSos()
            }
        )

        Spacer(modifier = Modifier.height(16.dp))

        SosEmergencyServiceDisclaimer()

        Spacer(modifier = Modifier.height(16.dp))

        WhatHappensNextCard(
            isBroadcasting = isBroadcasting,
            deliveryStatus = deliveryStatus,
            ackStage = ackStage
        )

        Spacer(modifier = Modifier.height(28.dp))

        Text(
            text = stringResource(R.string.sos_conn_method),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.Start)
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            SelectionPill(
                text = stringResource(R.string.sos_method_nearby),
                selected = activeUplink == SosViewModel.UplinkType.NEARBY_BLE,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.setUplink(SosViewModel.UplinkType.NEARBY_BLE)
                },
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(12.dp))
            SelectionPill(
                text = stringResource(R.string.sos_method_lora),
                selected = activeUplink == SosViewModel.UplinkType.LORA_RF,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.setUplink(SosViewModel.UplinkType.LORA_RF)
                },
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        Text(
            text = stringResource(R.string.sos_nature),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.Start)
        )
        Spacer(modifier = Modifier.height(8.dp))

        Row(modifier = Modifier.fillMaxWidth()) {
            SelectionCard(
                text = stringResource(R.string.sos_type_medical),
                selected = incidentType == SosViewModel.IncidentType.MED_EVAC,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.setIncidentType(SosViewModel.IncidentType.MED_EVAC)
                },
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(12.dp))
            SelectionCard(
                text = stringResource(R.string.sos_type_lost),
                selected = incidentType == SosViewModel.IncidentType.LOST,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.setIncidentType(SosViewModel.IncidentType.LOST)
                },
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            SelectionCard(
                text = stringResource(R.string.sos_type_equipment),
                selected = incidentType == SosViewModel.IncidentType.GEAR,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.setIncidentType(SosViewModel.IncidentType.GEAR)
                },
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(12.dp))
            SelectionCard(
                text = stringResource(R.string.sos_type_danger),
                selected = incidentType == SosViewModel.IncidentType.SECURITY,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.setIncidentType(SosViewModel.IncidentType.SECURITY)
                },
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        Text(
            text = stringResource(R.string.sos_severity_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.Start)
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            for (level in 1..5) {
                SelectionPill(
                    text = level.toString(),
                    selected = severity == level,
                    onClick = { viewModel.setSeverity(level) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        OutlinedTextField(
            value = description,
            onValueChange = { viewModel.setDescription(it) },
            label = { Text(stringResource(R.string.sos_desc_label)) },
            placeholder = { Text(stringResource(R.string.sos_desc_placeholder)) },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(20.dp))

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .toggleable(
                            value = includeGps,
                            role = Role.Switch,
                            onValueChange = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.toggleGps()
                            }
                        )
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Map, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            stringResource(R.string.sos_share_location),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Switch(checked = includeGps, onCheckedChange = null)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(horizontal = 16.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .toggleable(
                            value = includeMedical,
                            role = Role.Switch,
                            onValueChange = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.toggleMedical()
                            }
                        )
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.MedicalServices, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            stringResource(R.string.sos_share_medical),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Switch(checked = includeMedical, onCheckedChange = null)
                }
            }
        }

        if (verifyDialogTarget != null) {
            val (peerName, meta) = verifyDialogTarget!!
            if (!meta.sasCode.isNullOrBlank()) {
                VerifyPeerDialog(
                    peerName = peerName,
                    peerId = meta.peerId,
                    sasCode = meta.sasCode,
                    keyFingerprint = meta.keyFingerprint ?: "",
                    onDismiss = { verifyDialogTarget = null },
                    onConfirmVerified = {
                        viewModel.verifyPeer(meta.peerId)
                        verifyDialogTarget = null
                    }
                )
            }
        }

        if (receivedSosAlerts.isNotEmpty()) {
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.sos_received_alerts, receivedSosAlerts.size),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.Start)
            )
            Spacer(modifier = Modifier.height(8.dp))
            val safeVerificationMap = peerVerificationMap ?: emptyMap()
            receivedSosAlerts.forEach { alert ->
                val peerMeta = safeVerificationMap[alert.senderId]
                val isVerified = peerMeta?.isVerified == true
                ReceivedSosCard(
                    alert = alert,
                    isSenderVerified = isVerified,
                    canVerifyPeer = peerMeta?.sasCode != null && !isVerified,
                    onVerifyPeerClick = if (peerMeta?.sasCode != null && !isVerified) {
                        { verifyDialogTarget = alert.senderName.ifBlank { alert.senderId } to peerMeta }
                    } else {
                        null
                    }
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
        }

        if (quarantinedBeacons.isNotEmpty()) {
            Spacer(modifier = Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.sos_quarantined_ble, quarantinedBeacons.size),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(
                    onClick = { viewModel.clearQuarantinedBeacons() },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(
                        text = stringResource(R.string.sos_clear),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Text(
                text = stringResource(R.string.sos_quarantine_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Start)
            )
            Spacer(modifier = Modifier.height(8.dp))
            quarantinedBeacons.forEach { beacon ->
                QuarantinedBeaconCard(beacon = beacon)
                Spacer(modifier = Modifier.height(8.dp))
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Row(modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onGuideClick()
                },
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            ) {
                Text(stringResource(R.string.sos_guides_btn), fontWeight = FontWeight.SemiBold)
            }
            Spacer(modifier = Modifier.width(16.dp))
            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onDashboardClick()
                },
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            ) {
                Text(stringResource(R.string.sos_dashboard_btn), fontWeight = FontWeight.SemiBold)
            }
        }

        Spacer(modifier = Modifier.height(48.dp))
    }
}

@Composable
private fun ReceivedSosCard(
    alert: SosPacketData,
    isSenderVerified: Boolean = false,
    canVerifyPeer: Boolean = false,
    onVerifyPeerClick: (() -> Unit)? = null
) {
    val formatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    val timeText = formatter.format(Date(alert.timestamp))
    val locationText = if (alert.hasValidLocation) {
        String.format(Locale.US, "%.5f, %.5f", alert.latitude, alert.longitude)
    } else {
        stringResource(R.string.sos_no_location)
    }
    val safeMessage = remember(alert.message, alert.uuid) {
        if (alert.message.isBlank()) {
            ""
        } else {
            com.meshlink.app.domain.message.MessageContentMapper.mapPreview(
                rawText = alert.message,
                isSos = true,
                id = alert.uuid
            )
        }
    }
    val severityTag = when {
        alert.severity >= 8 -> stringResource(R.string.chat_sev_critical)
        alert.severity >= 5 -> stringResource(R.string.chat_sev_urgent)
        else -> stringResource(R.string.chat_sev_alert)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.sos_alert_title, alert.emergencyType.name, severityTag, alert.severity),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                val stageLabel = when (alert.ackStage) {
                    SosPacketData.AckStage.RESPONDER_ACKED -> stringResource(R.string.sos_ack_responder)
                    SosPacketData.AckStage.GATEWAY_ACKED -> stringResource(R.string.sos_ack_gateway)
                    SosPacketData.AckStage.HOP_ACKED -> stringResource(R.string.sos_ack_hop_hops, alert.hopCount)
                    SosPacketData.AckStage.QUEUED -> if (alert.hopCount == 0) {
                        stringResource(R.string.sos_queued_direct)
                    } else {
                        stringResource(R.string.sos_queued_hops, alert.hopCount)
                    }
                }
                Text(
                    text = stageLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = stringResource(R.string.sos_from_sender, alert.senderName.ifBlank { alert.senderId }, alert.senderId.take(8)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (isSenderVerified) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.VerifiedUser,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = stringResource(R.string.sos_verified_peer_upper),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            } else {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
                ) {
                    Column(
                        modifier = Modifier.padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = stringResource(R.string.sos_unverified_banner),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        if (canVerifyPeer && onVerifyPeerClick != null) {
                            OutlinedButton(
                                onClick = onVerifyPeerClick,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Icon(Icons.Default.QrCode2, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.disc_verify_qr_sas))
                            }
                        }
                    }
                }
            }
            if (safeMessage.isNotBlank()) {
                Text(
                    text = safeMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Text(
                text = stringResource(R.string.sos_location_line, locationText),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stringResource(R.string.sos_received_line, timeText),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SosInteractiveButton(isBroadcasting: Boolean, onToggle: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    var isPressed by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.94f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "buttonScale"
    )

    val errorColor = MaterialTheme.colorScheme.error
    val primaryColor = MaterialTheme.colorScheme.primary
    val mainColor = if (isBroadcasting) errorColor else primaryColor
    val mainContentColor = if (isBroadcasting) {
        MaterialTheme.colorScheme.onError
    } else {
        MaterialTheme.colorScheme.onPrimary
    }

    val holdBtnCd = stringResource(if (isBroadcasting) R.string.sos_cancel_sos_cd else R.string.sos_hold_send_cd)
    val holdActionLabel = stringResource(if (isBroadcasting) R.string.sos_stop_broadcast_label else R.string.sos_send_alert_label)
    Box(
        modifier = Modifier
            .size(220.dp)
            .semantics {
                contentDescription = holdBtnCd
                onClick(label = holdActionLabel) {
                    onToggle()
                    true
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(192.dp)
                .scale(scale)
                .clip(CircleShape)
                .background(mainColor)
                .border(3.dp, mainContentColor.copy(alpha = 0.25f), CircleShape)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = {
                            isPressed = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val pressStartTime = System.currentTimeMillis()
                            try {
                                awaitRelease()
                                val duration = System.currentTimeMillis() - pressStartTime
                                if (duration > 500) {
                                    onToggle()
                                }
                            } finally {
                                isPressed = false
                            }
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                if (isBroadcasting) {
                    Text(
                        text = stringResource(R.string.common_cancel_upper),
                        color = mainContentColor,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 28.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.sos_hold_to_stop),
                        color = mainContentColor.copy(alpha = 0.9f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 1.sp
                    )
                } else {
                    Text(
                        text = stringResource(R.string.nav_sos),
                        color = mainContentColor,
                        fontSize = 52.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp,
                        lineHeight = 56.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.sos_hold_to_send),
                        color = mainContentColor.copy(alpha = 0.9f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 1.sp
                    )
                }
            }
        }

        if (isPressed) {
            val progress by animateFloatAsState(
                targetValue = 1f,
                animationSpec = tween(500, easing = LinearEasing),
                label = "holdProgress"
            )
            CircularProgressIndicator(
                progress = { progress },
                modifier = Modifier.size(212.dp),
                color = mainContentColor,
                strokeWidth = 5.dp,
                trackColor = Color.Transparent
            )
        }
    }
}

@Composable
fun SelectionPill(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val bgColor by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface, label = "bg")
    val textColor by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        label = "text"
    )
    val borderColor = if (selected) Color.Transparent else MaterialTheme.colorScheme.outlineVariant

    val selectionCd = if (selected) stringResource(R.string.sos_selected_cd, text) else text
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .background(bgColor, RoundedCornerShape(12.dp))
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(vertical = 12.dp)
            .semantics {
                this.role = Role.RadioButton
                this.selected = selected
                contentDescription = selectionCd
            },
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = textColor, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SelectionCard(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val bgColor by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surface,
        label = "bg"
    )
    val textColor by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
        label = "text"
    )
    val borderColor = if (selected) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant

    val selectionCd = if (selected) stringResource(R.string.sos_selected_cd, text) else text
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .background(bgColor, RoundedCornerShape(12.dp))
            .border(if (selected) 2.dp else 1.dp, borderColor, RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(vertical = 16.dp)
            .semantics {
                this.role = Role.RadioButton
                this.selected = selected
                contentDescription = selectionCd
            },
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = textColor, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SosAckStageStepper(stage: SosPacketData.AckStage, hopAcked: Boolean, gatewayAcked: Boolean, responderAcked: Boolean) {
    val activeColor = MaterialTheme.colorScheme.tertiary
    val relayColor = MaterialTheme.colorScheme.primary
    val pendingColor = MaterialTheme.colorScheme.outlineVariant
    val steps = listOf(
        Triple(stringResource(R.string.chat_state_queued), true, relayColor),
        Triple(stringResource(R.string.sos_chip_hop_ack), hopAcked, if (hopAcked) relayColor else pendingColor),
        Triple(stringResource(R.string.sos_ack_gateway), gatewayAcked, if (gatewayAcked) activeColor else pendingColor),
        Triple(stringResource(R.string.sos_ack_responder), responderAcked, if (responderAcked) activeColor else pendingColor)
    )
    val deliveryStageCd = stringResource(R.string.sos_delivery_stage_cd, stage.name.replace('_', ' ').lowercase())
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = deliveryStageCd
            },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        steps.forEach { (label, completed, dotColor) ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (completed) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (completed) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun QuarantinedBeaconCard(beacon: com.meshlink.app.domain.model.QuarantinedSosBeacon) {
    val formatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    val timeText = formatter.format(Date(beacon.receivedAtMs))
    val coords = if (beacon.latitude != null && beacon.longitude != null) {
        String.format(Locale.US, "%.5f, %.5f", beacon.latitude, beacon.longitude)
    } else {
        stringResource(R.string.sos_beacon_no_coords)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = stringResource(R.string.sos_beacon_title, beacon.label, beacon.emergencyType, beacon.severity),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.sos_beacon_reason, beacon.reason),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.sos_beacon_hash_meta, beacon.deviceIdHash, coords, timeText),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun SosPowerModeBanner(effectiveMode: PowerOperationMode, batteryPercent: Int) {
    val isSosOnly = effectiveMode == PowerOperationMode.SOS_ONLY
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = if (isSosOnly) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        border = BorderStroke(
            1.dp,
            if (isSosOnly) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = stringResource(
                    if (isSosOnly) R.string.sos_power_mode_sos_only else R.string.sos_power_mode_saver,
                    batteryPercent
                ),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = if (isSosOnly) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
            )
            if (isSosOnly) {
                Text(
                    text = stringResource(R.string.sos_power_mode_sos_only_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    }
}

@Composable
internal fun QuickSosCountdownBanner(remainingSeconds: Int, onCancel: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        border = BorderStroke(2.dp, MaterialTheme.colorScheme.error)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.lock_sos_countdown, remainingSeconds),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Button(
                onClick = onCancel,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text(stringResource(R.string.lock_sos_cancel_now), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun WhatHappensNextCard(isBroadcasting: Boolean, deliveryStatus: SosViewModel.SosDeliveryState, ackStage: SosPacketData.AckStage) {
    val activeStepIndex = when {
        !isBroadcasting && deliveryStatus == SosViewModel.SosDeliveryState.IDLE -> -1
        ackStage == SosPacketData.AckStage.RESPONDER_ACKED ||
            deliveryStatus == SosViewModel.SosDeliveryState.RESPONDER_ACKNOWLEDGED -> 3
        ackStage == SosPacketData.AckStage.GATEWAY_ACKED ||
            deliveryStatus == SosViewModel.SosDeliveryState.GATEWAY_ACKNOWLEDGED ||
            deliveryStatus == SosViewModel.SosDeliveryState.DELIVERED -> 2
        ackStage == SosPacketData.AckStage.HOP_ACKED ||
            deliveryStatus == SosViewModel.SosDeliveryState.PEER_ACKNOWLEDGED ||
            deliveryStatus == SosViewModel.SosDeliveryState.TRANSMITTING -> 1
        else -> 0
    }

    val steps = listOf(
        R.string.sos_whn_step1_title to R.string.sos_whn_step1_desc,
        R.string.sos_whn_step2_title to R.string.sos_whn_step2_desc,
        R.string.sos_whn_step3_title to R.string.sos_whn_step3_desc,
        R.string.sos_whn_step4_title to R.string.sos_whn_step4_desc
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.sos_whn_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )
            steps.forEachIndexed { idx, (titleRes, descRes) ->
                val isCompleted = activeStepIndex > idx || (idx == 3 && activeStepIndex == 3)
                val isCurrent = activeStepIndex == idx
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = 5.dp)
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isCompleted -> MaterialTheme.colorScheme.tertiary
                                    isCurrent -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.outlineVariant
                                }
                            )
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(titleRes),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (isCurrent || isCompleted) FontWeight.Bold else FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (isCurrent) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Text(
                                        text = stringResource(R.string.sos_whn_active_tag),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = stringResource(descRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SosEmergencyServiceDisclaimer() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Text(
            text = stringResource(R.string.sos_emergency_service_disclaimer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(12.dp)
        )
    }
}
