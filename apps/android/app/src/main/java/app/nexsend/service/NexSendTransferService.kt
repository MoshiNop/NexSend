package app.nexsend.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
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
 * Foreground service keeping LAN discovery sockets, TCP receiver, and Web Share portal
 * alive reliably while showing live transfer progress and notification playback controls.
 */
class NexSendTransferService : Service() {

    companion object {
        const val CHANNEL_ID = "nexsend_transfer_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "app.nexsend.action.STOP_SERVICE"
        const val ACTION_TOGGLE_PAUSE = "app.nexsend.action.TOGGLE_PAUSE"
        const val ACTION_CANCEL_ACTIVE = "app.nexsend.action.CANCEL_ACTIVE"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null
    private var lastNotificationSignature: String = ""
    private var lastNotifyAtMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                observerJob?.cancel()
                NexSendAppHolder.shutdown()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                NexSendAppHolder.getIfAlive()?.togglePauseAllTransfers()
            }
            ACTION_CANCEL_ACTIVE -> {
                NexSendAppHolder.getIfAlive()?.cancelAllActiveTransfers()
            }
        }

        val bridge = NexSendAppHolder.getOrCreate(applicationContext)
        ensureChannel()
        val initialNotification = buildNotification(bridge.uiState.value)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }

        startObservingBridge(bridge)
        return START_STICKY
    }

    override fun onDestroy() {
        observerJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startObservingBridge(bridge: NexSendAndroidBridge) {
        if (observerJob?.isActive == true) return
        observerJob = serviceScope.launch {
            bridge.uiState.collectLatest { state ->
                val active = state.activeTransfers.firstOrNull()
                val transferring = state.isTransferringNow || active != null
                val pct = ((active?.percentComplete ?: state.activeTransferProgress) * 100f)
                    .toInt()
                    .coerceIn(0, 100)
                val sig = "$transferring|$pct|${state.isAllPaused}|${state.alias}|${state.visibilityMode}|${state.browserShareUrl}"
                val now = System.currentTimeMillis()
                if (sig != lastNotificationSignature && (!transferring || now - lastNotifyAtMs >= 400L || pct == 100)) {
                    lastNotificationSignature = sig
                    lastNotifyAtMs = now
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    nm?.notify(NOTIFICATION_ID, buildNotification(state))
                }
            }
        }
    }

    private fun buildNotification(state: AndroidUiState): Notification {
        val active = state.activeTransfers.firstOrNull()
        val transferring = state.isTransferringNow || active != null

        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            if (transferring) putExtra("nexsend_open_tab", "TRANSFER")
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPending = PendingIntent.getService(
            this,
            1,
            Intent(this, NexSendTransferService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)

        if (transferring) {
            val pct = ((active?.percentComplete ?: state.activeTransferProgress) * 100f)
                .toInt()
                .coerceIn(0, 100)
            val paused = active?.isPaused ?: state.isAllPaused
            val speed = active?.speedMbPerSec ?: state.activeTransferSpeedMbPerSec
            val title = if (paused) {
                "Transfer Paused ($pct%)"
            } else {
                val peer = active?.peerName ?: "Nearby Peer"
                "Transferring with $peer ($pct%)"
            }
            val subText = buildString {
                append(state.activeTransferRemainingText)
                if (speed > 0) append(" • $speed MB/s")
            }

            val pausePending = PendingIntent.getService(
                this,
                2,
                Intent(this, NexSendTransferService::class.java).apply { action = ACTION_TOGGLE_PAUSE },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val cancelPending = PendingIntent.getService(
                this,
                3,
                Intent(this, NexSendTransferService::class.java).apply { action = ACTION_CANCEL_ACTIVE },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            builder
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(title)
                .setContentText(subText)
                .setProgress(100, pct, pct == 0 && !paused)
                .addAction(
                    Notification.Action.Builder(
                        null,
                        if (paused) "Resume" else "Pause",
                        pausePending
                    ).build()
                )
                .addAction(
                    Notification.Action.Builder(null, "Cancel", cancelPending).build()
                )
                .addAction(
                    Notification.Action.Builder(null, "Stop", stopPending).build()
                )
        } else {
            builder
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentTitle("NexSend Ready (${state.alias})")
                .setContentText("Web Share: ${state.browserShareUrl} • Visibility: ${state.visibilityMode}")
                .addAction(
                    Notification.Action.Builder(null, "Stop", stopPending).build()
                )
        }

        return builder.build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "NexSend Transfers & Local Portal",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Keeps local Wi-Fi discovery and active file transfers running smoothly."
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }
}
