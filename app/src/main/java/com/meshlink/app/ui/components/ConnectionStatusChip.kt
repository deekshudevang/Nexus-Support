package com.meshlink.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.meshlink.app.R
import com.meshlink.app.ui.chat.rememberAnimationsEnabled

enum class ConnectivityBannerState {
    OFFLINE_MESH,
    MESH_READY,
    GATEWAY_ONLINE,
    SYNCING,
    ERROR
}

@Composable
fun ConnectionStatusChip(
    state: ConnectivityBannerState,
    connectedPeers: Int = 0,
    modifier: Modifier = Modifier
) {
    val animationsEnabled = rememberAnimationsEnabled()
    val label = when (state) {
        ConnectivityBannerState.OFFLINE_MESH -> stringResource(R.string.status_offline_mesh)
        ConnectivityBannerState.MESH_READY -> stringResource(R.string.status_mesh_ready, connectedPeers)
        ConnectivityBannerState.GATEWAY_ONLINE -> stringResource(R.string.status_gateway_online)
        ConnectivityBannerState.SYNCING -> stringResource(R.string.status_syncing)
        ConnectivityBannerState.ERROR -> stringResource(R.string.status_sync_error)
    }
    val statusSemantics = stringResource(R.string.status_connection_cd, label)
    val icon: ImageVector = when (state) {
        ConnectivityBannerState.OFFLINE_MESH -> Icons.Default.CloudOff
        ConnectivityBannerState.MESH_READY -> Icons.Default.Sensors
        ConnectivityBannerState.GATEWAY_ONLINE -> Icons.Default.CloudDone
        ConnectivityBannerState.SYNCING -> Icons.Default.Sync
        ConnectivityBannerState.ERROR -> Icons.Default.ErrorOutline
    }
    val tint: Color = when (state) {
        ConnectivityBannerState.ERROR -> MaterialTheme.colorScheme.error
        ConnectivityBannerState.GATEWAY_ONLINE,
        ConnectivityBannerState.MESH_READY -> MaterialTheme.colorScheme.tertiary
        ConnectivityBannerState.SYNCING -> MaterialTheme.colorScheme.primary
        ConnectivityBannerState.OFFLINE_MESH -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = tint.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.45f)),
        modifier = modifier
            .defaultMinSize(minHeight = 32.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = statusSemantics
            }
    ) {
        if (animationsEnabled) {
            AnimatedContent(
                targetState = state to label,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(150)) },
                label = "connectionStatusChip"
            ) { (_, targetLabel) ->
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
                    Text(
                        text = targetLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = tint
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = tint
                )
            }
        }
    }
}
