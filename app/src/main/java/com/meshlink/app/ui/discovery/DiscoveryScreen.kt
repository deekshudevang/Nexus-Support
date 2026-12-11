package com.meshlink.app.ui.discovery

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meshlink.app.R
import com.meshlink.app.domain.model.ConnectionState
import com.meshlink.app.domain.model.DiscoveredDevice
import com.meshlink.app.domain.model.MeshErrorEvent
import com.meshlink.app.domain.model.PendingConnectionRequest
import com.meshlink.app.ui.components.VerifyPeerDialog
import com.meshlink.app.util.MeshEnvironmentChecker
import com.meshlink.app.util.MeshEnvironmentStatus

private fun deviceIcon(index: Int): ImageVector = when (index % 3) {
    0 -> Icons.Default.Person
    1 -> Icons.Default.CellTower
    else -> Icons.Default.SignalCellularAlt
}

@Composable
fun DiscoveryScreen(
    onDeviceClick: (endpointId: String, deviceName: String) -> Unit,
    onSettingsClick: () -> Unit = {},
    viewModel: DiscoveryViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val devices by viewModel.devices.collectAsStateWithLifecycle()
    val connectionStates by viewModel.connectionStates.collectAsStateWithLifecycle()
    val isAdvertising by viewModel.isAdvertising.collectAsStateWithLifecycle()
    val isDiscovering by viewModel.isDiscovering.collectAsStateWithLifecycle()
    val requestingEndpoints by viewModel.requestingEndpoints.collectAsStateWithLifecycle()
    val pendingConnections by viewModel.pendingConnections.collectAsStateWithLifecycle()
    val endpointFailures by viewModel.endpointFailures.collectAsStateWithLifecycle()
    val lastError by viewModel.lastError.collectAsStateWithLifecycle()
    val sasTokens by viewModel.sasTokens.collectAsStateWithLifecycle()
    val endpointVerifications by viewModel.endpointVerifications.collectAsStateWithLifecycle()

    var envStatus by remember { mutableStateOf(MeshEnvironmentChecker.inspect(context)) }
    var verifyDialogPeer by remember { mutableStateOf<Pair<String, Pair<String, DiscoveryViewModel.EndpointVerificationInfo>>?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                envStatus = MeshEnvironmentChecker.inspect(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        viewModel.navigateToChat.collect { (endpointId, deviceName) ->
            onDeviceClick(endpointId, deviceName)
        }
    }

    // Manual accept/reject verification modal with Nearby authentication digits
    val activePending = pendingConnections.firstOrNull()
    if (activePending != null) {
        PendingConnectionDialog(
            request = activePending,
            onAccept = { viewModel.acceptConnection(activePending.endpointId) },
            onReject = { viewModel.rejectConnection(activePending.endpointId) }
        )
    }

    if (verifyDialogPeer != null) {
        val (peerName, pairInfo) = verifyDialogPeer!!
        val (sas, verificationInfo) = pairInfo
        VerifyPeerDialog(
            peerName = peerName,
            peerId = verificationInfo.peerId,
            sasCode = sas,
            keyFingerprint = verificationInfo.keyFingerprint,
            onDismiss = { verifyDialogPeer = null },
            onConfirmVerified = {
                viewModel.verifyPeer(verificationInfo.peerId)
                verifyDialogPeer = null
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        DeviceListHeader(onSettingsClick = onSettingsClick)

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                EnvironmentStatusBanner(
                    status = envStatus,
                    onRefresh = { envStatus = MeshEnvironmentChecker.inspect(context) },
                    onOpenBluetooth = { context.startActivity(MeshEnvironmentChecker.openBluetoothSettingsIntent()) },
                    onOpenWifi = { context.startActivity(MeshEnvironmentChecker.openWifiSettingsIntent()) },
                    onOpenLocation = { context.startActivity(MeshEnvironmentChecker.openLocationSettingsIntent()) },
                    onOpenAppSettings = { context.startActivity(MeshEnvironmentChecker.openAppSettingsIntent(context)) }
                )
            }

            if (lastError != null) {
                item {
                    ErrorBannerCard(
                        error = lastError!!,
                        onDismiss = { viewModel.clearError() }
                    )
                }
            }

            item {
                NetworkStatusCard(
                    deviceCount = devices.size,
                    isAdvertising = isAdvertising,
                    isDiscovering = isDiscovering,
                    onStartAdvertising = { viewModel.startAdvertisingOnly() },
                    onStopAdvertising = { viewModel.stopAdvertisingOnly() },
                    onStartDiscovery = { viewModel.startDiscoveryOnly() },
                    onStopDiscovery = { viewModel.stopDiscoveryOnly() }
                )
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.disc_peers_in_range),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = when {
                            isAdvertising && isDiscovering -> stringResource(R.string.disc_state_both)
                            isAdvertising -> stringResource(R.string.disc_state_adv)
                            isDiscovering -> stringResource(R.string.disc_state_disc)
                            else -> stringResource(R.string.disc_state_idle)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isAdvertising || isDiscovering) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }

            if (devices.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (isDiscovering) {
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.primary,
                                    strokeWidth = 3.dp,
                                    modifier = Modifier.size(36.dp)
                                )
                            }
                            Text(
                                text = stringResource(
                                    if (isDiscovering) R.string.disc_empty_scanning else R.string.disc_empty_hint
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(devices.mapIndexed { i, d -> i to d }, key = { it.second.endpointId }) { (idx, device) ->
                    val rawState = connectionStates[device.endpointId] ?: ConnectionState.IDLE
                    val isRequesting = device.endpointId in requestingEndpoints
                    val failure = endpointFailures[device.endpointId]
                    val sasToken = sasTokens[device.endpointId]

                    val requestingLabel = stringResource(R.string.disc_status_requesting)
                    val failedLabel = stringResource(R.string.disc_status_failed)
                    val displayStatus = when {
                        isRequesting && rawState == ConnectionState.CONNECTING -> requestingLabel
                        rawState == ConnectionState.DISCONNECTED && failure != null -> failedLabel
                        else -> rawState.name
                    }
                    val isBusy = rawState == ConnectionState.CONNECTING ||
                        rawState == ConnectionState.HANDSHAKING ||
                        isRequesting
                    val isConnected = rawState == ConnectionState.CONNECTED ||
                        rawState == ConnectionState.AUTHENTICATED
                    val verificationInfo = endpointVerifications[device.endpointId]

                    DeviceCard(
                        device = device,
                        icon = deviceIcon(idx),
                        statusLabel = displayStatus,
                        sasToken = sasToken,
                        isVerified = verificationInfo?.isVerified == true,
                        failureMessage = if (displayStatus == failedLabel) failure?.userMessage else null,
                        isBusy = isBusy,
                        isConnected = isConnected,
                        onVerifyClick = if (sasToken != null && isConnected && verificationInfo != null && !verificationInfo.isVerified) {
                            { verifyDialogPeer = device.name to (sasToken to verificationInfo) }
                        } else {
                            null
                        },
                        onClick = { if (!isBusy) viewModel.onDeviceClick(device) },
                        onDisconnect = { viewModel.onDisconnectClick(device.endpointId) }
                    )
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun PendingConnectionDialog(request: PendingConnectionRequest, onAccept: () -> Unit, onReject: () -> Unit) {
    AlertDialog(
        onDismissRequest = onReject,
        title = {
            Text(
                text = stringResource(if (request.isIncoming) R.string.disc_incoming_req else R.string.disc_verify_conn),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.disc_peer_ep, request.endpointName, request.endpointId),
                    style = MaterialTheme.typography.bodyMedium
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = stringResource(R.string.disc_auth_token_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = request.authDigits.ifBlank { stringResource(R.string.common_pending) },
                            style = MaterialTheme.typography.headlineMedium,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.disc_auth_confirm_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(onClick = onAccept) {
                Text(stringResource(R.string.disc_accept))
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onReject) {
                Text(stringResource(R.string.disc_reject))
            }
        }
    )
}

@Composable
private fun EnvironmentStatusBanner(
    status: MeshEnvironmentStatus,
    onRefresh: () -> Unit,
    onOpenBluetooth: () -> Unit,
    onOpenWifi: () -> Unit,
    onOpenLocation: () -> Unit,
    onOpenAppSettings: () -> Unit
) {
    val blockingIssue = status.firstBlockingIssue ?: return
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                Text(
                    text = blockingIssue,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!status.bluetoothEnabled) {
                    OutlinedButton(onClick = onOpenBluetooth) { Text(stringResource(R.string.disc_perm_bluetooth)) }
                }
                if (!status.wifiEnabled) {
                    OutlinedButton(onClick = onOpenWifi) { Text(stringResource(R.string.disc_perm_wifi)) }
                }
                if (!status.locationEnabled) {
                    OutlinedButton(onClick = onOpenLocation) { Text(stringResource(R.string.chat_quick_location)) }
                }
                if (!status.allPermissionsGranted) {
                    OutlinedButton(onClick = onOpenAppSettings) { Text(stringResource(R.string.disc_perm_app_settings)) }
                }
                TextButton(onClick = onRefresh) { Text(stringResource(R.string.disc_recheck)) }
            }
        }
    }
}

@Composable
private fun ErrorBannerCard(error: MeshErrorEvent, onDismiss: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f))
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            Text(
                text = error.userMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.disc_dismiss)) }
        }
    }
}

@Composable
private fun DeviceListHeader(onSettingsClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.WifiTethering,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(22.dp)
                )
            }
            Text(
                text = stringResource(R.string.disc_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.SemiBold
            )
        }
        IconButton(
            onClick = onSettingsClick,
            modifier = Modifier
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
        ) {
            Icon(
                Icons.Outlined.Settings,
                contentDescription = stringResource(R.string.common_settings),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun NetworkStatusCard(
    deviceCount: Int,
    isAdvertising: Boolean,
    isDiscovering: Boolean,
    onStartAdvertising: () -> Unit,
    onStopAdvertising: () -> Unit,
    onStartDiscovery: () -> Unit,
    onStopDiscovery: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = if (deviceCount == 0) {
                    stringResource(R.string.disc_no_peers)
                } else {
                    stringResource(R.string.disc_peer_count, deviceCount)
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { if (isAdvertising) onStopAdvertising() else onStartAdvertising() },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isAdvertising) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
                    )
                ) {
                    Text(stringResource(if (isAdvertising) R.string.disc_adv_on else R.string.disc_adv_btn))
                }
                Button(
                    onClick = { if (isDiscovering) onStopDiscovery() else onStartDiscovery() },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isDiscovering) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary
                    )
                ) {
                    Text(stringResource(if (isDiscovering) R.string.disc_disc_on else R.string.disc_disc_btn))
                }
            }
        }
    }
}

@Composable
private fun DeviceCard(
    device: DiscoveredDevice,
    icon: ImageVector,
    statusLabel: String,
    sasToken: String?,
    isVerified: Boolean = false,
    failureMessage: String?,
    isBusy: Boolean,
    isConnected: Boolean,
    onVerifyClick: (() -> Unit)? = null,
    onClick: () -> Unit,
    onDisconnect: () -> Unit
) {
    val badgeColor = when {
        isConnected -> MaterialTheme.colorScheme.tertiary
        statusLabel == stringResource(R.string.disc_status_failed) -> MaterialTheme.colorScheme.error
        isBusy -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val containerColor by animateColorAsState(
        targetValue = if (isConnected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        label = "cardColor"
    )

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .animateContentSize(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = stringResource(R.string.disc_peer_icon_cd),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = device.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.disc_endpoint_id, device.endpointId),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = badgeColor.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.3f))
                ) {
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            if (sasToken != null && isConnected) {
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isVerified) {
                        Icon(
                            Icons.Default.VerifiedUser,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(R.string.disc_verified_sas, sasToken),
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(R.string.disc_unverified_sas, sasToken),
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                if (!isVerified && onVerifyClick != null) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onVerifyClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.QrCode2, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.disc_verify_qr_sas))
                    }
                }
            }

            if (!failureMessage.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = failureMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            when {
                                isConnected -> MaterialTheme.colorScheme.primary
                                isBusy -> MaterialTheme.colorScheme.surfaceVariant
                                else -> MaterialTheme.colorScheme.secondary
                            }
                        )
                        .clickable(enabled = !isBusy) { onClick() },
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isBusy) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = statusLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (isConnected) {
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                stringResource(R.string.disc_open_chat),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Text(
                                stringResource(R.string.disc_connect),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSecondary
                            )
                        }
                    }
                }

                if (isConnected) {
                    OutlinedButton(
                        onClick = onDisconnect,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(stringResource(R.string.disc_disconnect))
                    }
                }
            }
        }
    }
}
