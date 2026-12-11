package com.meshlink.app.ui.sos

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.meshlink.app.R
import com.meshlink.app.domain.model.HardwareSosGesture
import com.meshlink.app.domain.model.ThemeMode
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.ui.theme.MeshLinkTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch

/**
 * Dedicated emergency-only Activity permitted over the lock screen (`showWhenLocked`).
 * Exposes ONLY SOS countdown/trigger/cancel status and 112 disclaimer while keeping chats,
 * contacts, medical details, and admin panels locked behind device authentication.
 */
@AndroidEntryPoint
class LockScreenSosActivity : ComponentActivity() {

    @Inject lateinit var settingsRepository: SettingsRepository

    private val sosViewModel: SosViewModel by viewModels()
    private val gestureDetector = HardwareSosGestureDetector()

    @Volatile private var currentGesture = HardwareSosGesture.TRIPLE_VOLUME_DOWN

    @Volatile private var currentCancelWindowSec = DEFAULT_CANCEL_WINDOW_SEC

    override fun onCreate(savedInstanceState: Bundle?) {
        configureLockScreenFlags()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        lifecycleScope.launch {
            settingsRepository.hardwareSosGesture.collect { currentGesture = it }
        }
        lifecycleScope.launch {
            settingsRepository.sosCancelWindowSec.collect { currentCancelWindowSec = it }
        }

        val initialWindowSec = intent.getIntExtra(
            EXTRA_CANCEL_WINDOW_SEC,
            DEFAULT_CANCEL_WINDOW_SEC
        ).coerceIn(3, 15)

        if (intent.getBooleanExtra(EXTRA_START_COUNTDOWN, false)) {
            sosViewModel.triggerQuickSosWithCountdown(initialWindowSec)
        }

        setContent {
            val themeMode by settingsRepository.themeMode.collectAsStateWithLifecycle(initialValue = ThemeMode.DARK)
            val countdownSec by sosViewModel.quickTriggerCountdownSec.collectAsStateWithLifecycle()
            val isBroadcasting by sosViewModel.isBroadcasting.collectAsStateWithLifecycle()
            val deliveryStatus by sosViewModel.deliveryStatus.collectAsStateWithLifecycle()
            val cancelWindowSec by settingsRepository.sosCancelWindowSec.collectAsStateWithLifecycle(initialValue = initialWindowSec)

            MeshLinkTheme(themeMode = themeMode) {
                LockScreenSosContent(
                    countdownSec = countdownSec,
                    isBroadcasting = isBroadcasting,
                    deliveryStatus = deliveryStatus,
                    cancelWindowSec = cancelWindowSec,
                    onTriggerCountdown = { sosViewModel.triggerQuickSosWithCountdown(cancelWindowSec) },
                    onCancelCountdown = { sosViewModel.cancelQuickSosCountdown() },
                    onToggleActiveSos = { sosViewModel.toggleSos() },
                    onDismiss = { finish() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_START_COUNTDOWN, false)) {
            val windowSec = intent.getIntExtra(EXTRA_CANCEL_WINDOW_SEC, DEFAULT_CANCEL_WINDOW_SEC)
                .coerceIn(3, 15)
            sosViewModel.triggerQuickSosWithCountdown(windowSec)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (gestureDetector.onKeyEvent(keyCode, event.action, event.repeatCount, currentGesture)) {
            sosViewModel.triggerQuickSosWithCountdown(currentCancelWindowSec)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun configureLockScreenFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }
    }

    companion object {
        const val EXTRA_START_COUNTDOWN = "extra_start_sos_countdown"
        const val EXTRA_CANCEL_WINDOW_SEC = "extra_cancel_window_sec"
        const val DEFAULT_CANCEL_WINDOW_SEC = 5

        fun createCountdownIntent(context: Context, cancelWindowSec: Int = DEFAULT_CANCEL_WINDOW_SEC): Intent =
            Intent(context, LockScreenSosActivity::class.java).apply {
                putExtra(EXTRA_START_COUNTDOWN, true)
                putExtra(EXTRA_CANCEL_WINDOW_SEC, cancelWindowSec.coerceIn(3, 15))
            }
    }
}

@Composable
internal fun LockScreenSosContent(
    countdownSec: Int?,
    isBroadcasting: Boolean,
    deliveryStatus: SosViewModel.SosDeliveryState,
    cancelWindowSec: Int,
    onTriggerCountdown: () -> Unit,
    onCancelCountdown: () -> Unit,
    onToggleActiveSos: () -> Unit,
    onDismiss: () -> Unit
) {
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.End
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.lock_sos_close),
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = stringResource(R.string.sos_active_alert_cd),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(56.dp)
                )
                Text(
                    text = stringResource(R.string.lock_sos_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = stringResource(R.string.lock_sos_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                when {
                    countdownSec != null -> {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            border = BorderStroke(2.dp, MaterialTheme.colorScheme.error),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.lock_sos_countdown, countdownSec),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    textAlign = TextAlign.Center
                                )
                                Button(
                                    onClick = onCancelCountdown,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error,
                                        contentColor = MaterialTheme.colorScheme.onError
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 56.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.lock_sos_cancel_now),
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                    isBroadcasting -> {
                        val stageText = when (deliveryStatus) {
                            SosViewModel.SosDeliveryState.RESPONDER_ACKNOWLEDGED -> stringResource(R.string.sos_stage_responder_desc)
                            SosViewModel.SosDeliveryState.GATEWAY_ACKNOWLEDGED,
                            SosViewModel.SosDeliveryState.DELIVERED -> stringResource(R.string.sos_stage_gateway_desc)
                            SosViewModel.SosDeliveryState.PEER_ACKNOWLEDGED -> stringResource(R.string.sos_stage_hop_desc)
                            SosViewModel.SosDeliveryState.TRANSMITTING -> stringResource(R.string.sos_stage_transmitting_desc)
                            SosViewModel.SosDeliveryState.PENDING -> stringResource(R.string.sos_stage_pending_desc)
                            SosViewModel.SosDeliveryState.FAILED -> stringResource(R.string.sos_stage_failed_desc)
                            else -> stringResource(R.string.sos_stage_idle_desc)
                        }
                        Text(
                            text = stageText,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center
                        )
                        OutlinedButton(
                            onClick = onToggleActiveSos,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 56.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.lock_sos_stop_active),
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    else -> {
                        Button(
                            onClick = onTriggerCountdown,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 56.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.lock_sos_trigger_now, cancelWindowSec),
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.lock_sos_disclaimer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}
