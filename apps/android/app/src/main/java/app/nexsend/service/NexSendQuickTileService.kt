package app.nexsend.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.nexsend.bridge.NexSendAppHolder
import app.nexsend.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Quick Settings Tile toggling NexSend's 10-minute "Everyone" receive visibility directly
 * and syncing tile visuals after confirmed state updates from Rust core.
 */
class NexSendQuickTileService : TileService() {

    private val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        syncTileVisual()
        val bridge = NexSendAppHolder.getIfAlive() ?: return
        stateJob?.cancel()
        stateJob = tileScope.launch {
            bridge.uiState.collectLatest {
                syncTileVisual()
            }
        }
    }

    override fun onStopListening() {
        stateJob?.cancel()
        stateJob = null
        super.onStopListening()
    }

    override fun onDestroy() {
        tileScope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        val bridge = NexSendAppHolder.getOrCreate(applicationContext)
        val startedService = NexSendAppHolder.startBackgroundService(applicationContext)
        val currentlyVisible = bridge.uiState.value.visibilityMode == "Everyone"
        tileScope.launch {
            if (currentlyVisible) {
                bridge.dispatchCommandSuspend(
                    """{"command":"set_visibility_mode","mode":"Hidden"}""",
                    "Visibility set to Hidden"
                )
            } else {
                bridge.dispatchCommandSuspend(
                    """{"command":"enable_everyone_for_ten_minutes"}""",
                    "Visible to Everyone for 10m"
                )
            }
            syncTileVisual()
        }
        if (!startedService) {
            val openMain = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this,
                    11,
                    openMain,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                runCatching { startActivityAndCollapse(pi) }
            } else {
                @Suppress("DEPRECATION")
                runCatching { startActivityAndCollapse(openMain) }
            }
        }
    }

    private fun syncTileVisual() {
        val tile = qsTile ?: return
        val state = NexSendAppHolder.getIfAlive()?.uiState?.value
        val visible = state?.visibilityMode == "Everyone"
        tile.state = if (visible) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "NexSend"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (visible) "Visible (10m)" else (state?.visibilityMode ?: "Hidden")
        }
        tile.updateTile()
    }
}
