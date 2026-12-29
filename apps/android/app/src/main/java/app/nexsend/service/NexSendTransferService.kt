package app.nexsend.service

import app.nexsend.ui.components.countOf
import app.nexsend.ui.components.visibilitySummary
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.nexsend.R
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.NexSendAppHolder
import app.nexsend.bridge.NexSendDiagLog
import app.nexsend.bridge.safeCatching
import app.nexsend.ui.NexSendActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground service keeping LAN discovery sockets, TCP receiver, and Web Share portal
 * alive while enforcing bounded `WakeLock`/`WifiLock` lifecycles, Android 15
 * `DATA_SYNC` timeout safety, and `IMPORTANCE_HIGH` heads-up approval notifications.
 */
class NexSendTransferService : Service() {

    private val brandLargeIcon: Bitmap? by lazy {
        safeCatching("TransferService", "decode downscaled 64dp brand icon") {
            val targetPx = (64f * resources.displayMetrics.density).toInt().coerceIn(64, 192)
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeResource(resources, R.drawable.ic_nexsend_brand, boundsOpts)
            var sampleSize = 1
            while ((boundsOpts.outWidth / (sampleSize * 2)) >= targetPx &&
                (boundsOpts.outHeight / (sampleSize * 2)) >= targetPx
            ) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = BitmapFactory.decodeResource(resources, R.drawable.ic_nexsend_brand, decodeOpts)
                ?: return@safeCatching null
            if (decoded.width > targetPx || decoded.height > targetPx) {
                val scaled = Bitmap.createScaledBitmap(decoded, targetPx, targetPx, true)
                if (scaled !== decoded) decoded.recycle()
                scaled
            } else {
                decoded
            }
        }
    }

    companion object {
        const val CHANNEL_ID = "nexsend_transfer_channel"
        const val REQUESTS_CHANNEL_ID = "nexsend_requests"
        const val NOTIFICATION_ID = 1001

        /** Claret of the app icon; Android tints the small icon with it. */
        private const val BRAND_COLOR = 0xFFA3423F.toInt()

        /** Android drops updates above about five per second, so stay well below that. */
        private const val PROGRESS_NOTIFY_INTERVAL_MS = 500L

        /** Whether the service currently shows its notification. */
        @Volatile
        var isForeground: Boolean = false
            private set

        private const val WAKE_LOCK_TIMEOUT_MS = 30L * 60L * 1000L
        private const val WAKE_LOCK_RENEW_INTERVAL_MS = 60_000L

        const val ACTION_STOP = "app.nexsend.action.STOP_SERVICE"
        const val ACTION_STOP_WEB_SHARE = "app.nexsend.action.STOP_WEB_SHARE"
        const val ACTION_TOGGLE_PAUSE = "app.nexsend.action.TOGGLE_PAUSE"
        const val ACTION_CANCEL_ACTIVE = "app.nexsend.action.CANCEL_ACTIVE"
        const val ACTION_ACCEPT_INCOMING = "app.nexsend.action.ACCEPT_INCOMING"
        const val ACTION_DECLINE_INCOMING = "app.nexsend.action.DECLINE_INCOMING"
        const val ACTION_APPROVE_VISITOR = "app.nexsend.action.APPROVE_VISITOR"
        const val ACTION_DECLINE_VISITOR = "app.nexsend.action.DECLINE_VISITOR"
        const val ACTION_APPROVE_UPLOAD = "app.nexsend.action.APPROVE_UPLOAD"
        const val ACTION_DECLINE_UPLOAD = "app.nexsend.action.DECLINE_UPLOAD"

        const val EXTRA_TRANSFER_ID = "transfer_id"
        const val EXTRA_REQUEST_ID = "request_id"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null
    private var observedBridge: NexSendAndroidBridge? = null
    private var lastNotificationSignature: String = ""
    private var lastNotifyAtMs: Long = 0L
    private var lastWakeLockRenewMs: Long = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lanCallback: ConnectivityManager.NetworkCallback? = null
    private val networkChanges = NetworkChangeTracker()
    private val postedRequestNotifIds = HashMap<String, Int>()

    @Volatile
    private var currentNetworkSummary: String = "Active LAN"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels()

        when (intent?.action) {
            ACTION_STOP -> {
                observerJob?.cancel()
                observedBridge = null
                cancelAllRequestNotifications()
                releaseTransferLocks()
                unregisterNetworkMonitor()
                CoroutineScope(Dispatchers.IO).launch {
                    NexSendAppHolder.shutdown()
                }
                leaveForeground()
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
                    cancelRequestNotification("tx:$tid")
                    NexSendAppHolder.getOrCreate(applicationContext).respondToIncomingTransfer(tid, "Accept")
                }
            }

            ACTION_DECLINE_INCOMING -> {
                val tid = intent.getStringExtra(EXTRA_TRANSFER_ID)
                if (!tid.isNullOrBlank()) {
                    cancelRequestNotification("tx:$tid")
                    NexSendAppHolder.getOrCreate(applicationContext).respondToIncomingTransfer(tid, "Decline")
                }
            }

            ACTION_APPROVE_VISITOR -> {
                val reqId = intent.getStringExtra(EXTRA_REQUEST_ID)
                if (!reqId.isNullOrBlank()) {
                    cancelRequestNotification("vis:$reqId")
                    NexSendAppHolder.getOrCreate(applicationContext)
                        .respondToBrowserVisitorAccess(reqId, allow = true, trustSession = true)
                }
            }

            ACTION_DECLINE_VISITOR -> {
                val reqId = intent.getStringExtra(EXTRA_REQUEST_ID)
                if (!reqId.isNullOrBlank()) {
                    cancelRequestNotification("vis:$reqId")
                    NexSendAppHolder.getOrCreate(applicationContext)
                        .respondToBrowserVisitorAccess(reqId, allow = false, trustSession = false)
                }
            }

            ACTION_APPROVE_UPLOAD -> {
                val reqId = intent.getStringExtra(EXTRA_REQUEST_ID)
                if (!reqId.isNullOrBlank()) {
                    cancelRequestNotification("upl:$reqId")
                    NexSendAppHolder.getOrCreate(applicationContext)
                        .respondToBrowserUpload(reqId, allow = true, trustSession = true)
                }
            }

            ACTION_DECLINE_UPLOAD -> {
                val reqId = intent.getStringExtra(EXTRA_REQUEST_ID)
                if (!reqId.isNullOrBlank()) {
                    cancelRequestNotification("upl:$reqId")
                    NexSendAppHolder.getOrCreate(applicationContext)
                        .respondToBrowserUpload(reqId, allow = false, trustSession = false)
                }
            }
        }

        registerNetworkMonitor()

        val initialState = NexSendAppHolder.getIfAlive()?.uiState?.value ?: AndroidUiState()
        promoteToForeground(initialState)

        val existing = NexSendAppHolder.getIfAlive()
        if (existing != null) {
            startObservingBridge(existing)
        } else {
            serviceScope.launch(Dispatchers.IO) {
                val bridge = NexSendAppHolder.getOrCreate(applicationContext)
                bridge.awaitNativeReady()
                launch(Dispatchers.Main.immediate) {
                    startObservingBridge(bridge)
                }
            }
        }
        return START_STICKY
    }

    /**
     * A notification action that lets something in (an incoming transfer, a Web Share visitor,
     * a browser upload). On Android 12+ it requires the device to be unlocked first, so a
     * person holding the locked phone cannot approve from the lock screen.
     */
    private fun buildApprovingAction(title: String, intent: PendingIntent): Notification.Action {
        val builder = Notification.Action.Builder(null, title, intent)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAuthenticationRequired(true)
        }
        return builder.build()
    }

    private fun promoteToForeground(state: AndroidUiState) {
        val notification = buildNotification(state)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val activeNonTerminal = state.activeTransfers.filter { !it.isTerminal }
            val needDataSync = activeNonTerminal.isNotEmpty() || state.browserShareRunning
            val hasConnectedDevicePerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.NEARBY_WIFI_DEVICES
                ) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.BLUETOOTH_CONNECT
                    ) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.BLUETOOTH_ADVERTISE
                    ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
            val fgsTypes = when {
                hasConnectedDevicePerm && needDataSync ->
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                hasConnectedDevicePerm ->
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                else ->
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
            try {
                startForeground(NOTIFICATION_ID, notification, fgsTypes)
                isForeground = true
            } catch (se: SecurityException) {
                NexSendDiagLog.warn("TransferService", "Fallback to DATA_SYNC foreground type", se)
                safeCatching("TransferService", "startForeground DATA_SYNC fallback") {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                    isForeground = true
                }
            } catch (notAllowed: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException (Android 12+): the system refused a
                // background start, e.g. on a sticky restart. Stop instead of crashing the process.
                NexSendDiagLog.warn("TransferService", "Foreground start not allowed; stopping service", notAllowed)
                stopSelf()
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
            isForeground = true
        }
    }

    private fun leaveForeground() {
        isForeground = false
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        observerJob?.cancel()
        observedBridge = null
        releaseTransferLocks()
        unregisterNetworkMonitor()
        cancelAllRequestNotifications()
        // Android 15 DATA_SYNC FGS timeout: NEVER destroy the live bridge if the Activity is open.
        if (NexSendAppHolder.isUiVisible()) {
            NexSendAppHolder.getIfAlive()?.showToast(
                "Background service time limit reached — keep NexSend open to continue active transfers"
            )
        } else {
            CoroutineScope(Dispatchers.IO).launch {
                NexSendAppHolder.shutdown()
            }
        }
        leaveForeground()
        stopSelf(startId)
    }

    override fun onDestroy() {
        isForeground = false
        observerJob?.cancel()
        observedBridge = null
        cancelAllRequestNotifications()
        releaseTransferLocks()
        unregisterNetworkMonitor()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startObservingBridge(bridge: NexSendAndroidBridge) {
        if (observerJob?.isActive == true && observedBridge === bridge) return
        observerJob?.cancel()
        observedBridge = bridge
        observerJob = serviceScope.launch {
            bridge.uiState.collectLatest { state ->
                updateForegroundAndLocks(bridge, state)
            }
        }
    }

    private suspend fun updateForegroundAndLocks(bridge: NexSendAndroidBridge, state: AndroidUiState) {
        val activeNonTerminal = state.activeTransfers.filter { !it.isTerminal }
        val hasUnpausedTransfer = activeNonTerminal.any { !it.isPaused }
        val webServerAwake = state.browserShareRunning && state.browserShareHasApprovedVisitor
        val shouldHoldLocks = hasUnpausedTransfer || webServerAwake

        syncTransferLocks(shouldHoldLocks, bridge)
        syncHeadsUpRequestNotifications(state)

        // Demote & stop foreground service automatically when hidden, idle, and Web Share is off.
        if (bridge.isNativeInitialized && !NexSendAppHolder.shouldRunForeground(state)) {
            releaseTransferLocks()
            leaveForeground()
            stopSelf()
            return
        }

        val progress = summarizeTransferProgress(state)
        val sig = "$progress|$shouldHoldLocks|${state.browserShareRunning}|${state.alias}|${state.visibilityMode}|${state.browserShareUrl}"
        if (sig == lastNotificationSignature) return
        if (progress != null) {
            // Wait instead of skipping, or the last change (a pause, for example) would never show.
            // A newer state cancels this wait and takes over.
            delay(lastNotifyAtMs + PROGRESS_NOTIFY_INTERVAL_MS - SystemClock.elapsedRealtime())
        }
        lastNotificationSignature = sig
        lastNotifyAtMs = SystemClock.elapsedRealtime()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(NOTIFICATION_ID, buildNotification(state, progress))
    }

    @Synchronized
    private fun syncTransferLocks(
        shouldHold: Boolean,
        bridge: NexSendAndroidBridge? = NexSendAppHolder.getIfAlive()
    ) {
        if (shouldHold) {
            val now = System.currentTimeMillis()
            if (wakeLock == null) {
                val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NexSend:TransferWakeLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            // Bounded 30-minute WakeLock renewed on active progress ( — never infinite!).
            if (wakeLock?.isHeld == false || now - lastWakeLockRenewMs >= WAKE_LOCK_RENEW_INTERVAL_MS) {
                safeCatching("TransferService", "acquire bounded WakeLock") {
                    wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
                    lastWakeLockRenewMs = now
                }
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
                safeCatching("TransferService", "acquire WifiLock") {
                    wifiLock?.acquire()
                }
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
        lastWakeLockRenewMs = 0L
        safeCatching("TransferService", "release WakeLock") {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        safeCatching("TransferService", "release WifiLock") {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
    }

    @Synchronized
    private fun syncHeadsUpRequestNotifications(state: AndroidUiState) {
        if (!state.enableNotifications) {
            cancelAllRequestNotifications()
            return
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val activeKeys = HashSet<String>()

        for (prompt in state.incomingPrompts) {
            if (prompt.transferId.isBlank()) continue
            val key = "tx:${prompt.transferId}"
            activeKeys.add(key)
            if (!postedRequestNotifIds.containsKey(key)) {
                val notifId = allocateRequestNotifId(key)
                postedRequestNotifIds[key] = notifId
                nm.notify(notifId, buildIncomingTransferHeadsUp(prompt, notifId))
            }
        }

        for (visitor in state.browserVisitorApprovals) {
            if (visitor.requestId.isBlank()) continue
            val key = "vis:${visitor.requestId}"
            activeKeys.add(key)
            if (!postedRequestNotifIds.containsKey(key)) {
                val notifId = allocateRequestNotifId(key)
                postedRequestNotifIds[key] = notifId
                nm.notify(notifId, buildVisitorApprovalHeadsUp(visitor.requestId, visitor.visitorLabel, notifId))
            }
        }

        for (upload in state.browserUploadApprovals) {
            if (upload.requestId.isBlank()) continue
            val key = "upl:${upload.requestId}"
            activeKeys.add(key)
            if (!postedRequestNotifIds.containsKey(key)) {
                val notifId = allocateRequestNotifId(key)
                postedRequestNotifIds[key] = notifId
                nm.notify(
                    notifId,
                    buildUploadApprovalHeadsUp(
                        upload.requestId,
                        upload.clientLabel,
                        upload.fileNames.size,
                        upload.totalBytes,
                        notifId
                    )
                )
            }
        }

        val staleKeys = postedRequestNotifIds.keys.filter { it !in activeKeys }
        for (stale in staleKeys) {
            postedRequestNotifIds.remove(stale)?.let { nm.cancel(it) }
        }
    }

    private fun allocateRequestNotifId(key: String): Int {
        var candidate = 2000 + (key.hashCode() and 0x3FFF)
        while (postedRequestNotifIds.containsValue(candidate)) {
            candidate++
        }
        return candidate
    }

    @Synchronized
    private fun cancelRequestNotification(key: String) {
        val id = postedRequestNotifIds.remove(key) ?: return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.cancel(id)
    }

    @Synchronized
    private fun cancelAllRequestNotifications() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        for (id in postedRequestNotifIds.values) {
            nm?.cancel(id)
        }
        postedRequestNotifIds.clear()
    }

    private fun buildIncomingTransferHeadsUp(
        prompt: app.nexsend.bridge.IncomingTransferPromptUiModel,
        notifId: Int
    ): Notification {
        val openIntent = Intent(this, NexSendActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("nexsend_open_tab", "TRANSFER")
        }
        val openPending = PendingIntent.getActivity(
            this,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val acceptPending = PendingIntent.getService(
            this,
            notifId + 10_000,
            Intent(this, NexSendTransferService::class.java).apply {
                action = ACTION_ACCEPT_INCOMING
                putExtra(EXTRA_TRANSFER_ID, prompt.transferId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val declinePending = PendingIntent.getService(
            this,
            notifId + 20_000,
            Intent(this, NexSendTransferService::class.java).apply {
                action = ACTION_DECLINE_INCOMING
                putExtra(EXTRA_TRANSFER_ID, prompt.transferId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val detailText = buildString {
            append("${countOf(prompt.itemCount, "file")} • ${NexSendAndroidBridge.formatShortSize(prompt.totalBytes)}")
            if (!prompt.sasDigits.isNullOrBlank()) {
                append(" • Code: ${prompt.sasDigits}")
            }
        }
        return Notification.Builder(this, REQUESTS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_nexsend)
            .setColor(BRAND_COLOR)
            .apply { brandLargeIcon?.let { setLargeIcon(it) } }
            .setCategory(Notification.CATEGORY_CALL)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .setContentTitle("Incoming from ${prompt.senderName}")
            .setContentText(detailText)
            .addAction(buildApprovingAction("Accept", acceptPending))
            .addAction(Notification.Action.Builder(null, "Decline", declinePending).build())
            .build()
    }

    private fun buildVisitorApprovalHeadsUp(
        requestId: String,
        visitorLabel: String,
        notifId: Int
    ): Notification {
        val openIntent = Intent(this, NexSendActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("nexsend_open_tab", "CONNECT")
        }
        val openPending = PendingIntent.getActivity(
            this,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val acceptPending = PendingIntent.getService(
            this,
            notifId + 10_000,
            Intent(this, NexSendTransferService::class.java).apply {
                action = ACTION_APPROVE_VISITOR
                putExtra(EXTRA_REQUEST_ID, requestId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val declinePending = PendingIntent.getService(
            this,
            notifId + 20_000,
            Intent(this, NexSendTransferService::class.java).apply {
                action = ACTION_DECLINE_VISITOR
                putExtra(EXTRA_REQUEST_ID, requestId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, REQUESTS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_nexsend)
            .setColor(BRAND_COLOR)
            .apply { brandLargeIcon?.let { setLargeIcon(it) } }
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .setContentTitle("Web Share Visitor Request")
            .setContentText("$visitorLabel wants to open your Web Share portal")
            .addAction(buildApprovingAction("Accept", acceptPending))
            .addAction(Notification.Action.Builder(null, "Decline", declinePending).build())
            .build()
    }

    private fun buildUploadApprovalHeadsUp(
        requestId: String,
        clientLabel: String,
        fileCount: Int,
        totalBytes: Long,
        notifId: Int
    ): Notification {
        val openIntent = Intent(this, NexSendActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("nexsend_open_tab", "CONNECT")
        }
        val openPending = PendingIntent.getActivity(
            this,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val acceptPending = PendingIntent.getService(
            this,
            notifId + 10_000,
            Intent(this, NexSendTransferService::class.java).apply {
                action = ACTION_APPROVE_UPLOAD
                putExtra(EXTRA_REQUEST_ID, requestId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val declinePending = PendingIntent.getService(
            this,
            notifId + 20_000,
            Intent(this, NexSendTransferService::class.java).apply {
                action = ACTION_DECLINE_UPLOAD
                putExtra(EXTRA_REQUEST_ID, requestId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, REQUESTS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_nexsend)
            .setColor(BRAND_COLOR)
            .apply { brandLargeIcon?.let { setLargeIcon(it) } }
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .setContentTitle("Browser Upload from $clientLabel")
            .setContentText("${countOf(fileCount, "file")} • ${NexSendAndroidBridge.formatShortSize(totalBytes)}")
            .addAction(buildApprovingAction("Accept", acceptPending))
            .addAction(Notification.Action.Builder(null, "Decline", declinePending).build())
            .build()
    }

    @Synchronized
    private fun registerNetworkMonitor() {
        if (networkCallback != null) return
        val cm = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        // Both callbacks get the kind of a new network and its addresses right after each other, and
        // from then on every change, including many that do not matter here.
        open class ChangeCallback : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (networkChanges.transportSeen(network.networkHandle, describeTransport(caps))) {
                    announceNetworkChange()
                }
            }

            override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
                val addresses = link.linkAddresses.mapNotNullTo(HashSet()) { it.address.hostAddress }
                if (networkChanges.addressesSeen(network.networkHandle, addresses)) {
                    announceNetworkChange()
                }
            }

            override fun onLost(network: Network) {
                if (networkChanges.lost(network.networkHandle)) {
                    updateNetworkSummary(cm.getNetworkCapabilities(cm.activeNetwork))
                    announceNetworkChange()
                }
            }
        }
        val callback = object : ChangeCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                updateNetworkSummary(caps)
                super.onCapabilitiesChanged(network, caps)
            }
        }
        safeCatching("TransferService", "registerDefaultNetworkCallback") {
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
        // A Wi-Fi without internet never becomes the default network, but devices are found on it.
        safeCatching("TransferService", "registerLanCallback") {
            val lanCb = ChangeCallback()
            cm.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                    .build(),
                lanCb
            )
            lanCallback = lanCb
        }
    }

    @Synchronized
    private fun unregisterNetworkMonitor() {
        val callbacks = listOfNotNull(networkCallback, lanCallback)
        val cm = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        for (cb in callbacks) {
            safeCatching("TransferService", "unregisterNetworkCallback") {
                cm?.unregisterNetworkCallback(cb)
            }
        }
        networkCallback = null
        lanCallback = null
        networkChanges.clear()
    }

    private fun describeTransport(caps: NetworkCapabilities): String = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        else -> "Network"
    }

    private fun describeCapabilities(caps: NetworkCapabilities): String {
        val transport = describeTransport(caps)
        val metered = if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
            "Unmetered"
        } else {
            "Metered"
        }
        return "$transport • $metered"
    }

    /** Keeps the connection label current. Costs nothing, so it may run for every update. */
    private fun updateNetworkSummary(caps: NetworkCapabilities?) {
        val summary = if (caps == null) "Offline / No active route" else describeCapabilities(caps)
        if (summary == currentNetworkSummary) return
        currentNetworkSummary = summary
        NexSendAppHolder.getIfAlive()?.updatePowerLockStatus(
            (wakeLock?.isHeld == true) || (wifiLock?.isHeld == true),
            summary
        )
    }

    /** Makes the engine look at the interfaces again and scan for devices. */
    private fun announceNetworkChange() {
        NexSendAppHolder.getIfAlive()?.notifyOsNetworkChanged(currentNetworkSummary)
    }

    internal fun buildNotification(
        state: AndroidUiState,
        progress: TransferProgressSummary? = summarizeTransferProgress(state)
    ): Notification {
        val openIntent = Intent(this, NexSendActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            if (progress != null) {
                putExtra("nexsend_open_tab", if (progress.canPauseAndCancel) "TRANSFER" else "CONNECT")
            }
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
            .setColor(BRAND_COLOR)
            .setSmallIcon(R.drawable.ic_stat_nexsend)
            .apply { brandLargeIcon?.let { setLargeIcon(it) } }
            .setContentIntent(openPending)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Android 12+ may otherwise hold the notification back for ten seconds.
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        if (progress != null) {
            builder
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setContentTitle(progress.title)
                .setContentText(progress.text)
                .setProgress(100, progress.percent, progress.isIndeterminate)
        }

        if (progress != null && progress.canPauseAndCancel) {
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
                .addAction(
                    Notification.Action.Builder(
                        null,
                        if (progress.isPaused) "Resume" else "Pause",
                        pausePending
                    ).build()
                )
                .addAction(
                    Notification.Action.Builder(null, "Cancel", cancelPending).build()
                )
                .addAction(
                    Notification.Action.Builder(null, "Stop", stopPending).build()
                )
        } else if (progress != null || (state.browserShareRunning && state.browserShareHasApprovedVisitor)) {
            val stopWebPending = PendingIntent.getService(
                this,
                6,
                Intent(this, NexSendTransferService::class.java).apply { action = ACTION_STOP_WEB_SHARE },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            if (progress == null) {
                builder
                    .setContentTitle("Web Share Active • Device Kept Awake")
                    .setContentText("Serving ${state.browserShareUrl} until you stop the server")
            }
            builder
                .addAction(
                    Notification.Action.Builder(null, "Stop Server", stopWebPending).build()
                )
                .addAction(
                    Notification.Action.Builder(null, "Exit App", stopPending).build()
                )
        } else {
            val webLabel = if (state.browserShareRunning) {
                "Web link: ${state.browserShareUrl}"
            } else {
                "Web link off"
            }
            builder
                .setContentTitle("NexSend is ready · ${state.alias}")
                .setContentText("${visibilitySummary(state.visibilityMode, null)} · $webLabel")
                .addAction(
                    Notification.Action.Builder(null, "Stop", stopPending).build()
                )
        }

        return builder.build()
    }

    private fun ensureChannels() {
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
            if (nm.getNotificationChannel(REQUESTS_CHANNEL_ID) == null) {
                val reqChannel = NotificationChannel(
                    REQUESTS_CHANNEL_ID,
                    "Incoming Transfers & Approvals",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Heads-up alerts when nearby peers or browsers request to send files."
                    enableVibration(true)
                    setShowBadge(true)
                }
                nm.createNotificationChannel(reqChannel)
            }
        }
    }
}
