package com.meshlink.app.ui.chat

import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Assignment
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meshlink.app.BuildConfig
import com.meshlink.app.R
import com.meshlink.app.domain.message.ChatListItem
import com.meshlink.app.domain.message.DeliveryState
import com.meshlink.app.domain.message.MessageUiModel
import com.meshlink.app.domain.model.SosPacketData
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun rememberAnimationsEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        val scale = runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
        }.getOrDefault(1f)
        scale > 0f
    }
}

@Composable
fun ChatTimelineItemRow(
    item: ChatListItem,
    isUnreadHighlight: Boolean = false,
    isSenderVerified: Boolean? = null,
    onRetryClick: (String) -> Unit = {},
    onOpenMapClick: (Double, Double, String) -> Unit = { _, _, _ -> },
    onAcknowledgeClick: ((String) -> Unit)? = null
) {
    val animationsEnabled = rememberAnimationsEnabled()
    when (item) {
        is ChatListItem.DateHeader -> DateHeaderPill(label = item.label)
        is ChatListItem.UnreadDivider -> UnreadDividerBar(count = item.unreadCount)
        is ChatListItem.MessageRow -> {
            val model = item.uiModel
            if (animationsEnabled) {
                AnimatedVisibility(
                    visible = true,
                    enter = fadeIn(tween(200)) + slideInVertically(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    ) { it / 4 }
                ) {
                    TypedMessageRenderer(
                        model = model,
                        isUnreadHighlight = isUnreadHighlight,
                        isSenderVerified = isSenderVerified,
                        animationsEnabled = true,
                        onRetryClick = onRetryClick,
                        onOpenMapClick = onOpenMapClick,
                        onAcknowledgeClick = onAcknowledgeClick
                    )
                }
            } else {
                TypedMessageRenderer(
                    model = model,
                    isUnreadHighlight = isUnreadHighlight,
                    isSenderVerified = isSenderVerified,
                    animationsEnabled = false,
                    onRetryClick = onRetryClick,
                    onOpenMapClick = onOpenMapClick,
                    onAcknowledgeClick = onAcknowledgeClick
                )
            }
        }
    }
}

@Composable
fun DateHeaderPill(label: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
fun UnreadDividerBar(count: Int) {
    val unreadCd = stringResource(R.string.chat_unread_cd, count)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = unreadCd
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.primaryContainer
        ) {
            Text(
                text = stringResource(R.string.chat_unread_pill, count),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
            )
        }
        HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
fun TypedMessageRenderer(
    model: MessageUiModel,
    isUnreadHighlight: Boolean = false,
    isSenderVerified: Boolean? = null,
    animationsEnabled: Boolean = true,
    onRetryClick: (String) -> Unit = {},
    onOpenMapClick: (Double, Double, String) -> Unit = { _, _, _ -> },
    onAcknowledgeClick: ((String) -> Unit)? = null
) {
    val timeFormatter = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val timeText = remember(model.timestamp) { timeFormatter.format(Date(model.timestamp)) }

    when (model) {
        is MessageUiModel.Chat -> ChatBubbleCard(
            model = model,
            timeText = timeText,
            animationsEnabled = animationsEnabled,
            onRetryClick = { onRetryClick(model.id) }
        )
        is MessageUiModel.Sos -> SosMessageCard(
            model = model,
            timeText = timeText,
            isUnreadHighlight = isUnreadHighlight,
            isSenderVerified = isSenderVerified,
            animationsEnabled = animationsEnabled,
            onOpenMapClick = onOpenMapClick,
            onAcknowledgeClick = onAcknowledgeClick
        )
        is MessageUiModel.Ack -> AckCompactRow(model = model, timeText = timeText)
        is MessageUiModel.System -> SystemEventBanner(model = model, timeText = timeText)
        is MessageUiModel.Location -> LocationShareCard(
            model = model,
            timeText = timeText,
            onOpenMapClick = onOpenMapClick
        )
        is MessageUiModel.Assignment -> AssignmentMessageCard(
            model = model,
            timeText = timeText,
            onOpenMapClick = onOpenMapClick
        )
        is MessageUiModel.Unknown -> UnknownMessageCard(model = model, timeText = timeText)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatBubbleCard(model: MessageUiModel.Chat, timeText: String, animationsEnabled: Boolean, onRetryClick: () -> Unit) {
    val align = if (model.isOutgoing) Alignment.End else Alignment.Start
    val bubbleShape = if (model.isOutgoing) {
        RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)
    } else {
        RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp)
    }
    val containerColor = when {
        model.isBroadcast -> MaterialTheme.colorScheme.tertiaryContainer
        model.isOutgoing -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when {
        model.isBroadcast -> MaterialTheme.colorScheme.onTertiaryContainer
        model.isOutgoing -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSurface
    }

    val dir = if (model.isOutgoing) {
        stringResource(R.string.chat_dir_sent)
    } else {
        stringResource(R.string.chat_dir_received_from, model.senderName.ifBlank { model.senderId })
    }
    val bubbleCd = stringResource(R.string.chat_msg_cd, dir, timeText, model.text, model.deliveryState.name.lowercase())

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = bubbleCd
            },
        horizontalAlignment = align
    ) {
        if (!model.isOutgoing && model.senderName.isNotBlank()) {
            Text(
                text = model.senderName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }

        Surface(
            shape = bubbleShape,
            color = containerColor,
            modifier = Modifier
                .widthIn(min = 96.dp, max = 300.dp)
                .animateContentSize()
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                if (model.isBroadcast) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(bottom = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Campaign,
                            contentDescription = stringResource(R.string.chat_broadcast_cd),
                            tint = contentColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(R.string.chat_broadcast_upper),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = contentColor
                        )
                    }
                }
                Text(
                    text = model.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = contentColor
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        FlowRow(
            verticalArrangement = Arrangement.Center,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = timeText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (model.isOutgoing) {
                DeliveryStatusIndicator(
                    state = model.deliveryState,
                    animationsEnabled = animationsEnabled,
                    onRetryClick = onRetryClick
                )
            } else {
                val hopText = if (model.routeHistory.isEmpty()) {
                    stringResource(R.string.chat_direct)
                } else {
                    stringResource(R.string.chat_relayed_hops, model.routeHistory.size)
                }
                Text(
                    text = hopText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun DeliveryStatusIndicator(state: DeliveryState, animationsEnabled: Boolean, onRetryClick: () -> Unit) {
    val label = when (state) {
        DeliveryState.QUEUED -> stringResource(R.string.chat_state_queued)
        DeliveryState.SENT -> stringResource(R.string.chat_dir_sent)
        DeliveryState.DELIVERED -> stringResource(R.string.chat_delivered)
        DeliveryState.ACKNOWLEDGED -> stringResource(R.string.chat_state_acknowledged)
        DeliveryState.FAILED -> stringResource(R.string.chat_state_failed)
    }
    val icon = when (state) {
        DeliveryState.QUEUED -> Icons.Default.AccessTime
        DeliveryState.SENT -> Icons.Default.Check
        DeliveryState.DELIVERED, DeliveryState.ACKNOWLEDGED -> Icons.Default.DoneAll
        DeliveryState.FAILED -> Icons.Default.ErrorOutline
    }
    val tint = when (state) {
        DeliveryState.ACKNOWLEDGED -> MaterialTheme.colorScheme.primary
        DeliveryState.DELIVERED -> MaterialTheme.colorScheme.tertiary
        DeliveryState.FAILED -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (animationsEnabled) {
            AnimatedContent(
                targetState = state,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(150)) },
                label = "deliveryTick"
            ) { target ->
                val targetIcon = when (target) {
                    DeliveryState.QUEUED -> Icons.Default.AccessTime
                    DeliveryState.SENT -> Icons.Default.Check
                    DeliveryState.DELIVERED, DeliveryState.ACKNOWLEDGED -> Icons.Default.DoneAll
                    DeliveryState.FAILED -> Icons.Default.ErrorOutline
                }
                Icon(
                    imageVector = targetIcon,
                    contentDescription = label,
                    tint = tint,
                    modifier = Modifier.size(14.dp)
                )
            }
        } else {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(14.dp)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            fontWeight = if (state == DeliveryState.FAILED || state == DeliveryState.ACKNOWLEDGED) {
                FontWeight.SemiBold
            } else {
                FontWeight.Normal
            }
        )
        if (state == DeliveryState.FAILED) {
            Text(
                text = stringResource(R.string.common_retry),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clickable(onClick = onRetryClick)
                    .padding(horizontal = 8.dp, vertical = 14.dp)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SosMessageCard(
    model: MessageUiModel.Sos,
    timeText: String,
    isUnreadHighlight: Boolean,
    isSenderVerified: Boolean?,
    animationsEnabled: Boolean,
    onOpenMapClick: (Double, Double, String) -> Unit,
    onAcknowledgeClick: ((String) -> Unit)?
) {
    var expanded by remember { mutableStateOf(false) }
    val severityLabel = when {
        model.severity >= 8 -> stringResource(R.string.chat_sev_critical)
        model.severity >= 5 -> stringResource(R.string.chat_sev_urgent)
        else -> stringResource(R.string.chat_sev_alert)
    }
    val categoryIcon: ImageVector = when (model.emergencyType) {
        SosPacketData.EmergencyType.MEDICAL -> Icons.Default.Favorite
        SosPacketData.EmergencyType.FIRE -> Icons.Default.LocalFireDepartment
        SosPacketData.EmergencyType.FLOOD -> Icons.Default.WaterDrop
        SosPacketData.EmergencyType.SECURITY -> Icons.Default.Security
        else -> Icons.Default.Warning
    }

    // Bounded attention pulse only when unread and animations enabled
    val pulseAlpha = if (isUnreadHighlight && animationsEnabled) {
        val transition = rememberInfiniteTransition(label = "unreadSosPulse")
        val alpha by transition.animateFloat(
            initialValue = 0.65f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "unreadBorderAlpha"
        )
        alpha
    } else {
        1.0f
    }

    val sosCd = stringResource(
        R.string.chat_sos_cd,
        model.emergencyType.name,
        model.severity,
        model.senderName.ifBlank { model.senderId },
        model.message,
        model.formattedLocation()
    )
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.28f),
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.error.copy(alpha = pulseAlpha)),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .semantics(mergeDescendants = true) {
                contentDescription = sosCd
            }
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.error
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = categoryIcon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onError,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(R.string.chat_sos_header, model.emergencyType.name, severityLabel, model.severity),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onError
                        )
                    }
                }
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
                if (!model.isOutgoing && isSenderVerified == false) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f))
                    ) {
                        Text(
                            text = stringResource(R.string.chat_unverified_upper),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            if (model.message.isNotBlank()) {
                Text(
                    text = model.message,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            } else {
                Text(
                    text = stringResource(R.string.chat_sos_empty_msg),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(
                        Icons.Default.GpsFixed,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = model.formattedLocation(),
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(
                        Icons.Default.Route,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = if (model.hopCount == 0) {
                            stringResource(R.string.chat_direct_peer)
                        } else {
                            stringResource(R.string.chat_relayed_hops, model.hopCount)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = stringResource(R.string.chat_sos_status, model.sosStatus.name),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.Center
            ) {
                if (model.hasValidLocation && model.latitude != null && model.longitude != null) {
                    Button(
                        onClick = {
                            onOpenMapClick(
                                model.latitude!!,
                                model.longitude!!,
                                model.senderName.ifBlank { model.senderId }
                            )
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.chat_open_on_map), fontWeight = FontWeight.SemiBold)
                    }
                }
                if (onAcknowledgeClick != null && !model.isOutgoing) {
                    OutlinedButton(
                        onClick = { onAcknowledgeClick(model.id) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.chat_acknowledge))
                    }
                }
                OutlinedButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(stringResource(if (expanded) R.string.chat_hide_path else R.string.chat_delivery_chain))
                }
            }

            if (expanded) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val directLinkLabel = stringResource(R.string.chat_direct_link)
                        val path = if (model.routeHistory.isEmpty()) {
                            directLinkLabel
                        } else {
                            model.routeHistory.joinToString(
                                " -> "
                            ) { it.take(8) }
                        }
                        Text(
                            stringResource(
                                R.string.chat_origin,
                                model.senderName.ifBlank {
                                    model.senderId.take(12)
                                }
                            ),
                            style = MaterialTheme.typography.labelSmall
                        )
                        Text(
                            stringResource(R.string.chat_mesh_path, path),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            stringResource(R.string.chat_delivery_details, model.deliveryState.name, model.sosStatus.name),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AckCompactRow(model: MessageUiModel.Ack, timeText: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.Center
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    Icons.Default.DoneAll,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = stringResource(R.string.chat_pair_dot, model.previewText(), timeText),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SystemEventBanner(model: MessageUiModel.System, timeText: String) {
    val icon = when (model.kind) {
        MessageUiModel.SystemKind.HANDSHAKE -> Icons.Default.Lock
        MessageUiModel.SystemKind.BROADCAST_NOTICE -> Icons.Default.Campaign
        else -> Icons.Default.Info
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.Center
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(15.dp))
                Text(
                    text = stringResource(R.string.chat_status_event, model.title, model.detail, timeText),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocationShareCard(model: MessageUiModel.Location, timeText: String, onOpenMapClick: (Double, Double, String) -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    Icons.Default.GpsFixed,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(model.summary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.Center) {
                val sharedLocationLabel = stringResource(R.string.chat_shared_location)
                Text(
                    text = stringResource(R.string.chat_location_points, model.pointCount, timeText),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (model.hasValidCoordinates && model.latitude != null && model.longitude != null) {
                    OutlinedButton(
                        onClick = { onOpenMapClick(model.latitude!!, model.longitude!!, model.senderName.ifBlank { sharedLocationLabel }) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.chat_open_on_map))
                    }
                }
            }
        }
    }
}

@Composable
private fun AssignmentMessageCard(model: MessageUiModel.Assignment, timeText: String, onOpenMapClick: (Double, Double, String) -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.Assignment,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    val unitFallback = stringResource(R.string.chat_assignment_unit)
                    Text(
                        text = stringResource(R.string.chat_assignment_title, model.title, model.callsign ?: unitFallback),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                Text(
                    text = model.status,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (model.notes.isNotBlank()) {
                Text(model.notes, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val assignFallback = stringResource(R.string.chat_assignment_fallback)
                Text(
                    stringResource(R.string.chat_assignment_priority, model.priority, timeText),
                    style = MaterialTheme.typography.labelSmall
                )
                if (model.latitude != null && model.longitude != null) {
                    OutlinedButton(
                        onClick = { onOpenMapClick(model.latitude!!, model.longitude!!, model.callsign ?: assignFallback) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(stringResource(R.string.chat_view_site))
                    }
                }
            }
        }
    }
}

@Composable
private fun UnknownMessageCard(model: MessageUiModel.Unknown, timeText: String) {
    var showDebug by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    Icons.Default.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(R.string.chat_pair_dot, model.fallbackMessage, timeText),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (BuildConfig.DEBUG && !model.debugPayloadSummary.isNullOrBlank()) {
                OutlinedButton(
                    onClick = { showDebug = !showDebug },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(stringResource(if (showDebug) R.string.chat_hide_debug else R.string.chat_show_debug))
                }
                if (showDebug) {
                    Text(
                        text = model.debugPayloadSummary!!,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
