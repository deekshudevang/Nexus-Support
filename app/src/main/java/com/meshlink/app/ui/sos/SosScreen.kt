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
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.ui.components.VerifyPeerDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SosScreen(
    viewModel: SosViewModel,
    onGuideClick: () -> Unit = {},
    onDashboardClick: () -> Unit = {}
) {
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
    var verifyDialogTarget by remember { mutableStateOf<Pair<String, SosViewModel.PeerVerificationMeta>?>(null) }

    val bg = MaterialTheme.colorScheme.background
    val primary = MaterialTheme.colorScheme.primary
    val errorColor = MaterialTheme.colorScheme.error
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bg)
            .statusBarsPadding()
            .padding(horizontal = 24.dp)
            .verticalScroll(rememberScrollState())
            .semantics { contentDescription = "SOS Emergency Screen" },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(20.dp))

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
                        Icon(Icons.Default.Warning, contentDescription = "Active Alert", tint = errorColor)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isBroadcasting) "Emergency signal active" else "Last SOS status",
                            color = errorColor,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = when (deliveryStatus) {
                            SosViewModel.SosDeliveryState.RESPONDER_ACKNOWLEDGED -> "Responder-ACK: Responder confirmed dispatch"
                            SosViewModel.SosDeliveryState.GATEWAY_ACKNOWLEDGED,
                            SosViewModel.SosDeliveryState.DELIVERED -> "Gateway-ACK: Received by cloud command"
                            SosViewModel.SosDeliveryState.PEER_ACKNOWLEDGED -> "Hop-ACK: Relayed by mesh peer (awaiting gateway)"
                            SosViewModel.SosDeliveryState.TRANSMITTING -> "Broadcasting (awaiting hop-ACK)"
                            SosViewModel.SosDeliveryState.PENDING -> "Enqueued: waiting for peer or gateway"
                            SosViewModel.SosDeliveryState.FAILED -> "Transmission paused (queued in durable outbox)"
                            SosViewModel.SosDeliveryState.EXPIRED -> "Signal expired"
                            SosViewModel.SosDeliveryState.IDLE -> "Idle"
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
                        text = "Transmissions sent: $sentCount • Connected peers: $connectedPeerCount",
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
                Icon(Icons.Default.GpsFixed, contentDescription = "GPS Status", tint = primary, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = when {
                        !includeGps -> "GPS disabled by toggle"
                        gpsFixAvailable -> "GPS fix acquired"
                        else -> "No GPS fix (will send without coordinates)"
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

        Spacer(modifier = Modifier.height(28.dp))

        Text(
            text = "Connection method",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.Start)
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            SelectionPill(
                text = "Nearby Direct (BLE/Wi-Fi)",
                selected = activeUplink == SosViewModel.UplinkType.NEARBY_BLE,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.setUplink(SosViewModel.UplinkType.NEARBY_BLE)
                },
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(12.dp))
            SelectionPill(
                text = "LoRa RF (+ BLE Mesh)",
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
            text = "Nature of emergency",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.Start)
        )
        Spacer(modifier = Modifier.height(8.dp))

        Row(modifier = Modifier.fillMaxWidth()) {
            SelectionCard(
                text = "Medical",
                selected = incidentType == SosViewModel.IncidentType.MED_EVAC,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.setIncidentType(SosViewModel.IncidentType.MED_EVAC)
                },
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(12.dp))
            SelectionCard(
                text = "Lost",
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
                text = "Equipment",
                selected = incidentType == SosViewModel.IncidentType.GEAR,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.setIncidentType(SosViewModel.IncidentType.GEAR)
                },
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(12.dp))
            SelectionCard(
                text = "In Danger",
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
            text = "Severity (1-5)",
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
            (1..5).forEach { level ->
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
            label = { Text("Emergency description (optional)") },
            placeholder = { Text("Injuries, floor/room, number of people") },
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
                        Text("Share location", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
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
                        Text("Share medical info", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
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
                text = "Received SOS alerts (${receivedSosAlerts.size})",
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
                    } else null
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
                    text = "Quarantined Unauthenticated BLE (${quarantinedBeacons.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(
                    onClick = { viewModel.clearQuarantinedBeacons() },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(
                        text = "Clear",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Text(
                text = "Silent quarantine only — no alarm sound or notification escalation.",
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
                Text("Guides", fontWeight = FontWeight.SemiBold)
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
                Text("Dashboard", fontWeight = FontWeight.SemiBold)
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
        "No location"
    }
    val safeMessage = remember(alert.message, alert.uuid) {
        if (alert.message.isBlank()) ""
        else com.meshlink.app.domain.message.MessageContentMapper.mapPreview(
            rawText = alert.message,
            isSos = true,
            id = alert.uuid
        )
    }
    val severityTag = when {
        alert.severity >= 8 -> "CRITICAL"
        alert.severity >= 5 -> "URGENT"
        else -> "ALERT"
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
                        text = "${alert.emergencyType.name} • $severityTag (${alert.severity})",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                val stageLabel = when (alert.ackStage) {
                    SosPacketData.AckStage.RESPONDER_ACKED -> "Responder-ACK"
                    SosPacketData.AckStage.GATEWAY_ACKED -> "Gateway-ACK"
                    SosPacketData.AckStage.HOP_ACKED -> "Hop-ACK (${alert.hopCount}h)"
                    SosPacketData.AckStage.QUEUED -> if (alert.hopCount == 0) "Queued (Direct)" else "Queued (${alert.hopCount}h)"
                }
                Text(
                    text = stageLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = "From: ${alert.senderName.ifBlank { alert.senderId }} (${alert.senderId.take(8)})",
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
                        text = "VERIFIED PEER",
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
                                text = "UNVERIFIED PEER — Identity unconfirmed (QR/SAS pending)",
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
                                Text("Verify Peer (QR / SAS)")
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
                text = "Location: $locationText",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = "Received: $timeText",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SosInteractiveButton(
    isBroadcasting: Boolean,
    onToggle: () -> Unit
) {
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

    Box(
        modifier = Modifier
            .size(220.dp)
            .semantics {
                contentDescription = if (isBroadcasting) "Cancel SOS" else "Hold to send SOS"
                onClick(label = if (isBroadcasting) "Stop SOS broadcast" else "Send SOS alert") {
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
                .border(3.dp, Color.White.copy(alpha = 0.2f), CircleShape)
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
                        text = "CANCEL",
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 28.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "HOLD TO STOP",
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 1.sp
                    )
                } else {
                    Text(
                        text = "SOS",
                        color = Color.White,
                        fontSize = 52.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp,
                        lineHeight = 56.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "HOLD TO SEND",
                        color = Color.White.copy(alpha = 0.9f),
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
                color = Color.White,
                strokeWidth = 5.dp,
                trackColor = Color.Transparent
            )
        }
    }
}

@Composable
fun SelectionPill(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val bgColor by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface, label = "bg")
    val textColor by animateColorAsState(if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, label = "text")
    val borderColor = if (selected) Color.Transparent else MaterialTheme.colorScheme.outlineVariant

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
                contentDescription = if (selected) "$text selected" else text
            },
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = textColor, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SelectionCard(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val bgColor by animateColorAsState(if (selected) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surface, label = "bg")
    val textColor by animateColorAsState(if (selected) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface, label = "text")
    val borderColor = if (selected) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant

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
                contentDescription = if (selected) "$text selected" else text
            },
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = textColor, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SosAckStageStepper(
    stage: SosPacketData.AckStage,
    hopAcked: Boolean,
    gatewayAcked: Boolean,
    responderAcked: Boolean
) {
    val activeColor = MaterialTheme.colorScheme.tertiary
    val relayColor = MaterialTheme.colorScheme.primary
    val pendingColor = MaterialTheme.colorScheme.outlineVariant
    val steps = listOf(
        Triple("Queued", true, relayColor),
        Triple("Hop-ACK", hopAcked, if (hopAcked) relayColor else pendingColor),
        Triple("Gateway-ACK", gatewayAcked, if (gatewayAcked) activeColor else pendingColor),
        Triple("Responder-ACK", responderAcked, if (responderAcked) activeColor else pendingColor)
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "SOS delivery stage: ${stage.name.replace('_', ' ').lowercase()}"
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
        "No coordinates"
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
                text = "${beacon.label} • ${beacon.emergencyType} (sev ${beacon.severity})",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Reason: ${beacon.reason}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Hash ${beacon.deviceIdHash} • $coords • $timeText",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
