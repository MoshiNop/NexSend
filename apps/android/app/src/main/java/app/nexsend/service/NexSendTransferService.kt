package app.nexsend.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import app.nexsend.R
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

    private val brandLargeIcon: Bitmap? by lazy {
        runCatching { BitmapFactory.decodeResource(resources, R.drawable.ic_nexsend_brand) }.getOrNull()
    }

    companion object {
        const val CHANNEL_ID = "nexsend_transfer_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "app.nexsend.action.STOP_SERVICE"
        const val ACTION_STOP_WEB_SHARE = "app.nexsend.action.STOP_WEB_SHARE"
        const val ACTION_TOGGLE_PAUSE = "app.nexsend.action.TOGGLE_PAUSE"
        const val ACTION_CANCEL_ACTIVE = "app.nexsend.action.CANCEL_ACTIVE"
        const val ACTION_ACCEPT_INCOMING = "app.nexsend.action.ACCEPT_INCOMING"
        const val ACTION_DECLINE_INCOMING = "app.nexsend.action.DECLINE_INCOMING"
        const val EXTRA_TRANSFER_ID = "transfer_id"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null
    private var lastNotificationSignature: String = ""
    private var lastNotifyAtMs: Long = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var currentNetworkSummary: String = "Active LAN"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()

        when (intent?.action) {
            ACTION_STOP -> {
                observerJob?.cancel()
                releaseTransferLocks()
                unregisterNetworkMonitor()
                CoroutineScope(Dispatchers.IO).launch {
                    NexSendAppHolder.shutdown()
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP_WEB_SHARE -> {
                NexSendAppHolder.getIfAlive()?.setBrowserShareStatus(false)
            }
            ACTION_TOGGLE_PAUSE -> {
                NexSendAppHolder.getIfAlive()?.togglePauseAllTransfers()
            }
            ACTION_CANCEL_ACTIVE -> {
                NexSendAppHolder.getIfAlive()?.cancelAllActiveTransfers()
            }
            ACTION_ACCEPT_INCOMING -> {
                val tid = intent.getStringExtra(EXTRA_TRANSFER_ID)
                if (!tid.isNullOrBlank()) {
                    NexSendAppHolder.getIfAlive()?.respondToIncomingTransfer(tid, "Accept")
                }
            }
            ACTION_DECLINE_INCOMING -> {
                val tid = intent.getStringExtra(EXTRA_TRANSFER_ID)
                if (!tid.isNullOrBlank()) {
                    NexSendAppHolder.getIfAlive()?.respondToIncomingTransfer(tid, "Decline")
                }
            }
        }

        registerNetworkMonitor()

        val initialState = NexSendAppHolder.getIfAlive()?.uiState?.value ?: AndroidUiState()
        val initialNotification = buildNotification(initialState)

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

        val existing = NexSendAppHolder.getIfAlive()
        if (existing != null) {
            startObservingBridge(existing)
        } else {
            serviceScope.launch(Dispatchers.IO) {
                val bridge = NexSendAppHolder.getOrCreate(applicationContext)
                launch(Dispatchers.Main.immediate) {
                    startObservingBridge(bridge)
                }
            }
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        observerJob?.cancel()
        releaseTransferLocks()
        unregisterNetworkMonitor()
        CoroutineScope(Dispatchers.IO).launch {
            NexSendAppHolder.shutdown()
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        observerJob?.cancel()
        releaseTransferLocks()
        unregisterNetworkMonitor()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startObservingBridge(bridge: NexSendAndroidBridge) {
        if (observerJob?.isActive == true) return
        observerJob = serviceScope.launch {
            bridge.uiState.collectLatest { state ->
                val active = state.activeTransfers.firstOrNull()
                val transferring = state.isTransferringNow || active != null
                val webServerAwake = state.browserShareRunning && state.browserShareHasApprovedVisitor
                syncTransferLocks(transferring || webServerAwake, bridge)
                val pct = ((active?.percentComplete ?: state.activeTransferProgress) * 100f)
                    .toInt()
                    .coerceIn(0, 100)
                val promptId = state.incomingPrompts.firstOrNull()?.transferId.orEmpty()
                val visitorId = state.browserVisitorApprovals.firstOrNull()?.requestId.orEmpty()
                val sig = "$transferring|$webServerAwake|${state.browserShareRunning}|$pct|${state.isAllPaused}|${state.alias}|${state.visibilityMode}|${state.browserShareUrl}|$promptId|$visitorId"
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

    @Synchronized
    private fun syncTransferLocks(shouldHold: Boolean, bridge: NexSendAndroidBridge? = NexSendAppHolder.getIfAlive()) {
        if (shouldHold) {
            if (wakeLock == null) {
                val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NexSend:TransferWakeLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                runCatching { wakeLock?.acquire() }
            }
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(lockMode, "NexSend:TransferWifiLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                runCatching { wifiLock?.acquire() }
            }
            val held = (wakeLock?.isHeld == true) || (wifiLock?.isHeld == true)
            bridge?.updatePowerLockStatus(held, currentNetworkSummary)
        } else {
            val wasHeld = (wakeLock?.isHeld == true) || (wifiLock?.isHeld == true)
            releaseTransferLocks()
            if (wasHeld) {
                bridge?.updatePowerLockStatus(false, currentNetworkSummary)
            }
        }
    }

    @Synchronized
    private fun releaseTransferLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
    }

    @Synchronized
    private fun registerNetworkMonitor() {
        if (networkCallback != null) return
        val cm = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                updateNetworkFromCapabilities(cm.getNetworkCapabilities(network))
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                updateNetworkFromCapabilities(caps)
            }

            override fun onLost(network: Network) {
                val activeCaps = cm.getNetworkCapabilities(cm.activeNetwork)
                if (activeCaps == null) {
                    currentNetworkSummary = "Offline / No active route"
                    NexSendAppHolder.getIfAlive()?.notifyOsNetworkChanged(currentNetworkSummary)
                } else {
                    updateNetworkFromCapabilities(activeCaps)
                }
            }
        }
        runCatching {
            cm.registerDefaultNetworkCallback(callback)
            networkCallback = callback
            cm.getNetworkCapabilities(cm.activeNetwork)?.let { caps ->
                currentNetworkSummary = describeCapabilities(caps)
                NexSendAppHolder.getIfAlive()?.updatePowerLockStatus(
                    (wakeLock?.isHeld == true) || (wifiLock?.isHeld == true),
                    currentNetworkSummary
                )
            }
        }
    }

    @Synchronized
    private fun unregisterNetworkMonitor() {
        val cb = networkCallback ?: return
        val cm = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        runCatching { cm?.unregisterNetworkCallback(cb) }
        networkCallback = null
    }

    private fun describeCapabilities(caps: NetworkCapabilities): String {
        val transport = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "Network"
        }
        val metered = if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
            "Unmetered"
        } else {
            "Metered"
        }
        return "$transport • $metered"
    }

    private fun updateNetworkFromCapabilities(caps: NetworkCapabilities?) {
        val summary = if (caps == null) "Offline" else describeCapabilities(caps)
        currentNetworkSummary = summary
        NexSendAppHolder.getIfAlive()?.notifyOsNetworkChanged(summary)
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
            .setColor(0xFF1663FF.toInt())
            .setSmallIcon(R.drawable.ic_stat_nexsend)
            .apply { brandLargeIcon?.let { setLargeIcon(it) } }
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
        } else if (state.incomingPrompts.isNotEmpty()) {
            val prompt = state.incomingPrompts.first()
            val acceptPending = PendingIntent.getService(
                this,
                4,
                Intent(this, NexSendTransferService::class.java).apply {
                    action = ACTION_ACCEPT_INCOMING
                    putExtra(EXTRA_TRANSFER_ID, prompt.transferId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val declinePending = PendingIntent.getService(
                this,
                5,
                Intent(this, NexSendTransferService::class.java).apply {
                    action = ACTION_DECLINE_INCOMING
                    putExtra(EXTRA_TRANSFER_ID, prompt.transferId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder
                .setContentTitle("Incoming from ${prompt.senderName}")
                .setContentText("${prompt.itemCount} item(s) • ${NexSendAndroidBridge.formatShortSize(prompt.totalBytes)}")
                .addAction(
                    Notification.Action.Builder(null, "Accept", acceptPending).build()
                )
                .addAction(
                    Notification.Action.Builder(null, "Decline", declinePending).build()
                )
                .addAction(
                    Notification.Action.Builder(null, "Stop", stopPending).build()
                )
        } else if (state.browserVisitorApprovals.isNotEmpty()) {
            val visitor = state.browserVisitorApprovals.first()
            builder
                .setContentTitle("Browser Portal Request")
                .setContentText("${visitor.visitorLabel} wants to open ${state.browserShareUrl}")
                .addAction(
                    Notification.Action.Builder(null, "Stop", stopPending).build()
                )
        } else if (state.browserShareRunning && state.browserShareHasApprovedVisitor) {
            val stopWebPending = PendingIntent.getService(
                this,
                6,
                Intent(this, NexSendTransferService::class.java).apply { action = ACTION_STOP_WEB_SHARE },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder
                .setContentTitle("Web Share Active • Device Kept Awake")
                .setContentText("Serving ${state.browserShareUrl} until you stop the server")
                .addAction(
                    Notification.Action.Builder(null, "Stop Server", stopWebPending).build()
                )
                .addAction(
                    Notification.Action.Builder(null, "Exit App", stopPending).build()
                )
        } else {
            val webLabel = if (state.browserShareRunning) {
                "Web Share: ${state.browserShareUrl}"
            } else {
                "Web Share: Stopped"
            }
            builder
                .setContentTitle("NexSend Ready (${state.alias})")
                .setContentText("$webLabel • Visibility: ${state.visibilityMode}")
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
