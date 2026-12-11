package com.meshlink.app.ui.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.meshlink.app.BuildConfig
import com.meshlink.app.R
import com.meshlink.app.ui.components.NexusCard
import com.meshlink.app.update.AppUpdateState

@Composable
internal fun AppVersionUpdateSection(
    updateState: AppUpdateState,
    onCheckForUpdate: () -> Unit,
    versionName: String = BuildConfig.VERSION_NAME,
    versionCode: Int = BuildConfig.VERSION_CODE
) {
    val context = LocalContext.current
    Text(
        text = stringResource(R.string.settings_version_section),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold
    )
    NexusCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.settings_version_current, versionName, versionCode),
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace
            )
            OutlinedButton(
                onClick = onCheckForUpdate,
                enabled = updateState !is AppUpdateState.Checking,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text(stringResource(R.string.settings_check_updates))
            }
            UpdateStatusFeedback(
                updateState = updateState,
                onOpenUpdateUrl = { url ->
                    val intent = Intent(Intent.ACTION_VIEW, url.toUri())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(intent)
                    } catch (_: ActivityNotFoundException) {
                        // Browser unavailable on offline/minimal devices; stay resilient.
                    }
                }
            )
            Text(
                text = stringResource(R.string.sos_emergency_service_disclaimer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun UpdateStatusFeedback(updateState: AppUpdateState, onOpenUpdateUrl: (String) -> Unit) {
    when (updateState) {
        AppUpdateState.Idle -> Unit
        AppUpdateState.Checking -> {
            Text(
                text = stringResource(R.string.settings_checking_updates),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        is AppUpdateState.UpToDate -> {
            Text(
                text = stringResource(
                    R.string.settings_update_up_to_date,
                    updateState.versionName,
                    updateState.versionCode
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary
            )
        }
        is AppUpdateState.UpdateAvailable -> {
            Text(
                text = stringResource(
                    R.string.settings_update_available,
                    updateState.latestVersionName,
                    updateState.latestVersionCode
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
            updateState.updateUrl?.let { url ->
                TextButton(
                    onClick = { onOpenUpdateUrl(url) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.settings_update_open_page))
                }
            }
        }
        is AppUpdateState.UpdateRequired -> {
            Text(
                text = stringResource(
                    R.string.settings_update_required,
                    updateState.minSupportedVersionCode,
                    updateState.latestVersionName
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.Bold
            )
            updateState.updateUrl?.let { url ->
                TextButton(
                    onClick = { onOpenUpdateUrl(url) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.settings_update_open_page))
                }
            }
        }
        is AppUpdateState.UnavailableOffline -> {
            Text(
                text = stringResource(R.string.settings_update_offline, updateState.reason),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
