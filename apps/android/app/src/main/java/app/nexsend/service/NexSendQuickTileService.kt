package app.nexsend.service

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.nexsend.bridge.NexSendAppHolder
import app.nexsend.bridge.NexSendDiagLog
import app.nexsend.bridge.safeCatching
import app.nexsend.ui.NexSendActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Quick Settings Tile toggling NexSend's 10-minute "Everyone" receive visibility directly
 * without booting Rust/Tokio on the main thread during `onStartListening()`.
 */
class NexSendQuickTileService : TileService() {

    private val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        val liveBridge = NexSendAppHolder.getIfAlive()
        if (liveBridge != null && liveBridge.isNativeInitialized) {
            applyTileVisual(liveBridge.uiState.value.visibilityMode)
            observeLiveBridge(liveBridge)
            return
        }

        // Fast lightweight SharedPreferences read without initializing Rust/Tokio.
        val cachedMode = readMirroredVisibilityFromPrefs(applicationContext)
        if (cachedMode != null) {
            applyTileVisual(cachedMode)
        } else {
            applyTileVisual("Hidden")
            tileScope.launch {
                val diskMode = withContext(Dispatchers.IO) {
                    readVisibilityFallbackFromStateFile(applicationContext)
                }
                if (diskMode != null) {
                    mirrorVisibilityState(applicationContext, diskMode, null, requestRefresh = false)
                    applyTileVisual(diskMode)
                }
            }
        }

        if (liveBridge != null) {
            observeLiveBridge(liveBridge)
        }
    }

    private fun observeLiveBridge(bridge: app.nexsend.bridge.NexSendAndroidBridge) {
        stateJob?.cancel()
        stateJob = tileScope.launch {
            bridge.uiState.collectLatest { state ->
                applyTileVisual(state.visibilityMode)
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
        // Changing who can see this device is not something to allow from a locked phone.
        if (isLocked) {
            unlockAndRun { handleTileClick() }
        } else {
            handleTileClick()
        }
    }

    // The Intent overload of startActivityAndCollapse is only reached below API 34, where the
    // PendingIntent overload does not exist.
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    private fun handleTileClick() {
        val currentMode = NexSendAppHolder.getIfAlive()
            ?.takeIf { it.isNativeInitialized }
            ?.uiState
            ?.value
            ?.visibilityMode
            ?: readMirroredVisibilityFromPrefs(applicationContext)
            ?: "Hidden"

        val currentlyEveryone = currentMode.equals("Everyone", ignoreCase = true)
        val optimisticNextMode = if (currentlyEveryone) "Hidden" else "Everyone"
        applyTileVisual(optimisticNextMode)

        tileScope.launch {
            val startedService = withContext(Dispatchers.IO) {
                val bridge = NexSendAppHolder.getOrCreate(applicationContext)
                bridge.awaitNativeReady()
                if (currentlyEveryone) {
                    bridge.dispatchCommandSuspend(
                        """{"command":"set_visibility_mode","mode":"Hidden"}""",
                        "Hidden from other devices"
                    )
                    mirrorVisibilityState(applicationContext, "Hidden", null, requestRefresh = false)
                    true
                } else {
                    val started = NexSendAppHolder.startBackgroundService(applicationContext)
                    bridge.dispatchCommandSuspend(
                        """{"command":"enable_everyone_for_ten_minutes"}""",
                        "Visible to everyone for 10 minutes"
                    )
                    mirrorVisibilityState(applicationContext, "Everyone", 600, requestRefresh = false)
                    started
                }
            }

            val updatedBridge = NexSendAppHolder.getIfAlive()
            if (updatedBridge != null) {
                applyTileVisual(updatedBridge.uiState.value.visibilityMode)
                observeLiveBridge(updatedBridge)
            }

            if (!currentlyEveryone && !startedService) {
                val openMain = Intent(this@NexSendQuickTileService, NexSendActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val pi = PendingIntent.getActivity(
                        this@NexSendQuickTileService,
                        11,
                        openMain,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    safeCatching("QuickTile", "startActivityAndCollapse(PendingIntent)") {
                        startActivityAndCollapse(pi)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    safeCatching("QuickTile", "startActivityAndCollapse(Intent)") {
                        startActivityAndCollapse(openMain)
                    }
                }
            }
        }
    }

    private fun applyTileVisual(visibilityMode: String) {
        val tile = qsTile ?: return
        val isEveryone = visibilityMode.equals("Everyone", ignoreCase = true)
        val isContactsOnly = visibilityMode.equals("ContactsOnly", ignoreCase = true)
        tile.state = if (isEveryone || isContactsOnly) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "NexSend"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                isEveryone -> "Everyone"
                isContactsOnly -> "Paired devices"
                else -> "Hidden"
            }
        }
        tile.updateTile()
    }

    companion object {
        const val TILE_PREFS_NAME = "nexsend_tile_state"
        private const val KEY_VISIBILITY_MODE = "visibility_mode"
        private const val KEY_TIMER_EXPIRES_AT_MS = "timer_expires_at_ms"

        fun mirrorVisibilityState(
            context: Context,
            effectiveVisibility: String,
            timerRemainingSecs: Int?,
            requestRefresh: Boolean = true
        ) {
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences(TILE_PREFS_NAME, Context.MODE_PRIVATE)
            val prevMode = prefs.getString(KEY_VISIBILITY_MODE, null)
            val expiresAt = if (timerRemainingSecs != null && timerRemainingSecs > 0) {
                System.currentTimeMillis() + (timerRemainingSecs * 1_000L)
            } else {
                0L
            }
            prefs.edit()
                .putString(KEY_VISIBILITY_MODE, effectiveVisibility)
                .putLong(KEY_TIMER_EXPIRES_AT_MS, expiresAt)
                .apply()

            if (requestRefresh && prevMode != effectiveVisibility) {
                try {
                    requestListeningState(
                        appCtx,
                        ComponentName(appCtx, NexSendQuickTileService::class.java)
                    )
                } catch (e: Exception) {
                    NexSendDiagLog.warn("QuickTile", "requestListeningState failed", e)
                }
            }
        }

        fun readMirroredVisibilityFromPrefs(context: Context): String? {
            val prefs = context.applicationContext.getSharedPreferences(TILE_PREFS_NAME, Context.MODE_PRIVATE)
            val mode = prefs.getString(KEY_VISIBILITY_MODE, null) ?: return null
            val expiresAt = prefs.getLong(KEY_TIMER_EXPIRES_AT_MS, 0L)
            if (expiresAt > 0L && System.currentTimeMillis() > expiresAt) {
                return "ContactsOnly"
            }
            return mode
        }

        fun readVisibilityFallbackFromStateFile(context: Context): String? {
            return safeCatching("QuickTile", "readVisibilityFallbackFromStateFile") {
                val stateFile = File(context.filesDir, "nexsend-state.json")
                if (!stateFile.isFile || stateFile.length() <= 0L) return@safeCatching null
                val root = JSONObject(stateFile.readText())
                root.optJSONObject("settings")?.optString("visibility_mode")?.takeIf { it.isNotBlank() }
            }
        }
    }
}
