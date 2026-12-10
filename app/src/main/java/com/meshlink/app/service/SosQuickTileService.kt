package com.meshlink.app.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.meshlink.app.R
import com.meshlink.app.domain.model.SosPacketData
import com.meshlink.app.domain.repository.SettingsRepository
import com.meshlink.app.domain.repository.SosRepository
import com.meshlink.app.ui.sos.LockScreenSosActivity
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Android Quick Settings Tile giving immediate field access to SOS countdown / cancellation,
 * including directly over a locked screen via [LockScreenSosActivity].
 */
class SosQuickTileService : TileService() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SosTileEntryPoint {
        fun sosRepository(): SosRepository
        fun settingsRepository(): SettingsRepository
    }

    private var tileScope: CoroutineScope? = null

    private fun entryPointOrNull(): SosTileEntryPoint? = runCatching {
        EntryPointAccessors.fromApplication(applicationContext, SosTileEntryPoint::class.java)
    }.getOrNull()

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.label = getString(R.string.qs_tile_label)

        val ep = entryPointOrNull()
        if (ep == null) {
            applyTileVisuals(tile, isActive = false)
            return
        }

        tileScope?.cancel()
        tileScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope ->
            scope.launch {
                val active = runCatching { ep.sosRepository().getActiveLocalSos() }.getOrNull()
                val isSosActive = active != null && (
                    active.status == SosPacketData.SosStatus.PENDING ||
                        active.status == SosPacketData.SosStatus.SENT ||
                        active.status == SosPacketData.SosStatus.FAILED
                    )
                qsTile?.let { current -> applyTileVisuals(current, isActive = isSosActive) }
            }
        }
    }

    override fun onStopListening() {
        tileScope?.cancel()
        tileScope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val ep = entryPointOrNull()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope.launch {
            val windowSec = runCatching { ep?.settingsRepository()?.sosCancelWindowSec?.first() }
                .getOrNull() ?: 5
            val launchIntent = LockScreenSosActivity.createCountdownIntent(
                context = this@SosQuickTileService,
                cancelWindowSec = windowSec
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val pending = PendingIntent.getActivity(
                        this@SosQuickTileService,
                        REQUEST_CODE_TILE,
                        launchIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    startActivityAndCollapse(pending)
                } else {
                    startLegacyTileActivity(launchIntent)
                }
            } catch (t: Throwable) {
                Timber.w(t, "SosQuickTileService: fallback launching LockScreenSosActivity")
                runCatching { startActivity(launchIntent) }
            } finally {
                scope.cancel()
            }
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun startLegacyTileActivity(launchIntent: Intent) {
        startActivityAndCollapse(launchIntent)
    }

    internal fun applyTileVisuals(tile: Tile, isActive: Boolean) {
        tile.label = getString(R.string.qs_tile_label)
        tile.state = if (isActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(
                if (isActive) R.string.qs_tile_active_sub else R.string.qs_tile_ready_sub
            )
        }
        tile.updateTile()
    }

    companion object {
        private const val REQUEST_CODE_TILE = 4110
    }
}
