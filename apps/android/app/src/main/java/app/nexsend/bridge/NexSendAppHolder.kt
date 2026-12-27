package app.nexsend.bridge

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import app.nexsend.service.NexSendTransferService
import app.nexsend.service.RealAndroidHardwareAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bounded in-memory diagnostic ring buffer (`ArrayDeque<String>(100)`) paired with `android.util.Log`
 * so recoverable runtime exceptions are observable without leaking personal file paths.
 */
object NexSendDiagLog {
    const val MAX_ENTRIES = 100
    private val buffer = ArrayDeque<String>(MAX_ENTRIES)
    private val lock = Any()

    fun warn(tag: String, message: String, err: Throwable? = null) {
        record("WARN", tag, message, err)
        try {
            if (err != null) Log.w("NexSend/$tag", message, err) else Log.w("NexSend/$tag", message)
        } catch (_: RuntimeException) {
            // Host JVM unit-test stub compatibility
        }
    }

    fun error(tag: String, message: String, err: Throwable? = null) {
        record("ERROR", tag, message, err)
        try {
            if (err != null) Log.e("NexSend/$tag", message, err) else Log.e("NexSend/$tag", message)
        } catch (_: RuntimeException) {
            // Host JVM unit-test stub compatibility
        }
    }

    private fun record(level: String, tag: String, message: String, err: Throwable?) {
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val errSuffix = err?.let { " [${it::class.java.simpleName}: ${scrubSensitivePaths(it.message.orEmpty())}]" }.orEmpty()
        val line = "[$ts] $level $tag: ${scrubSensitivePaths(message)}$errSuffix"
        synchronized(lock) {
            if (buffer.size >= MAX_ENTRIES) {
                buffer.removeFirst()
            }
            buffer.addLast(line)
        }
    }

    private fun scrubSensitivePaths(raw: String): String {
        if (raw.isEmpty()) return raw
        return raw
            .replace(Regex("""/storage/[^\s"']+"""), "<storage-path>")
            .replace(Regex("""/data/[^\s"']+"""), "<app-data-path>")
            .take(240)
    }

    fun snapshotLines(): List<String> = synchronized(lock) {
        buffer.toList()
    }

    fun clearForTest() {
        synchronized(lock) {
            buffer.clear()
        }
    }
}

/**
 * Executes [block], NEVER catching [CancellationException] or [VirtualMachineError]/[Error],
 * while logging recoverable [Exception]s into [NexSendDiagLog].
 */
inline fun <T> safeCatching(tag: String, contextMessage: String = "", block: () -> T): T? {
    return try {
        block()
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        NexSendDiagLog.warn(tag, contextMessage.ifEmpty { e.message ?: e::class.java.simpleName }, e)
        null
    }
}

/**
 * Process-scoped holder ensuring NexSendActivity, ShareReceiverActivity, NexSendTransferService,
 * and NexSendQuickTileService share one live Rust core instance and recover cleanly if `ACTION_STOP`
 * shuts down the background service while or before the UI is reopened.
 */
object NexSendAppHolder {
    private val holderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val uiVisibilityCount = AtomicInteger(0)

    @Volatile
    private var bridgeInstance: NexSendAndroidBridge? = null

    private val _bridgeFlow = MutableStateFlow<NexSendAndroidBridge?>(null)
    val bridgeFlow: StateFlow<NexSendAndroidBridge?> = _bridgeFlow.asStateFlow()

    fun onUiStarted() {
        uiVisibilityCount.incrementAndGet()
    }

    fun onUiStopped() {
        uiVisibilityCount.updateAndGet { prev -> (prev - 1).coerceAtLeast(0) }
    }

    fun isUiVisible(): Boolean = uiVisibilityCount.get() > 0

    fun getOrCreate(context: Context): NexSendAndroidBridge {
        bridgeInstance?.takeIf { !it.isClosedInstance }?.let { return it }
        synchronized(this) {
            bridgeInstance?.takeIf { !it.isClosedInstance }?.let { return it }
            val appCtx = context.applicationContext
            val isTablet = appCtx.resources.configuration.smallestScreenWidthDp >= 600
            val created = NexSendAndroidBridge(
                context = appCtx,
                hardwareCallbacks = RealAndroidHardwareAdapter(appCtx),
                isTablet = isTablet
            )
            bridgeInstance = created
            _bridgeFlow.value = created
            // An app that is already open does not report itself again.
            if (isUiVisible()) created.setAppOnScreen(true)
            return created
        }
    }

    fun getIfAlive(): NexSendAndroidBridge? = bridgeInstance?.takeIf { !it.isClosedInstance }

    /**
     * Warms up the singleton bridge off the main thread.
     */
    fun warmUpAsync(context: Context) {
        val appCtx = context.applicationContext
        holderScope.launch {
            val bridge = getOrCreate(appCtx)
            bridge.awaitNativeReady()
            ensureServiceForState(appCtx, bridge.uiState.value)
        }
    }

    fun shouldRunForeground(state: AndroidUiState): Boolean {
        val hasActiveTransfer = state.activeTransfers.any { !it.isTerminal } || state.isTransferringNow
        val isReceivingVisible = !state.visibilityMode.equals("Hidden", ignoreCase = true) && state.serverRunning
        val hasPendingPrompts = state.incomingPrompts.isNotEmpty() ||
            state.browserVisitorApprovals.isNotEmpty() ||
            state.browserUploadApprovals.isNotEmpty()
        return isReceivingVisible || hasActiveTransfer || state.browserShareRunning || hasPendingPrompts
    }

    fun ensureServiceForState(context: Context, state: AndroidUiState): Boolean {
        if (!shouldRunForeground(state)) {
            return false
        }
        return startBackgroundService(context)
    }

    fun startBackgroundService(context: Context): Boolean {
        val appCtx = context.applicationContext
        val svcIntent = Intent(appCtx, NexSendTransferService::class.java)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appCtx.startForegroundService(svcIntent)
            } else {
                appCtx.startService(svcIntent)
            }
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            NexSendDiagLog.warn("NexSendAppHolder", "Could not start foreground service", e)
            false
        }
    }

    fun shutdown() {
        synchronized(this) {
            val prev = bridgeInstance
            bridgeInstance = null
            _bridgeFlow.value = null
            prev?.close()
        }
    }
}
