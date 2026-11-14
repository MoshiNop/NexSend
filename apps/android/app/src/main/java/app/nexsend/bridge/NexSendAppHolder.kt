package app.nexsend.bridge

import android.content.Context
import android.content.Intent
import android.os.Build
import app.nexsend.service.NexSendTransferService
import app.nexsend.service.RealAndroidHardwareAdapter

/**
 * Process-scoped holder ensuring MainActivity, ShareReceiverActivity, NexSendTransferService,
 * and NexSendQuickTileService share one live Rust core instance without leaking or dropping intents.
 */
object NexSendAppHolder {
    @Volatile
    private var bridgeInstance: NexSendAndroidBridge? = null

    fun getOrCreate(context: Context): NexSendAndroidBridge {
        bridgeInstance?.let { return it }
        synchronized(this) {
            bridgeInstance?.let { return it }
            val appCtx = context.applicationContext
            val isTablet = appCtx.resources.configuration.smallestScreenWidthDp >= 600
            val created = NexSendAndroidBridge(
                context = appCtx,
                hardwareCallbacks = RealAndroidHardwareAdapter(appCtx),
                isTablet = isTablet
            )
            bridgeInstance = created
            return created
        }
    }

    fun getIfAlive(): NexSendAndroidBridge? = bridgeInstance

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
        } catch (_: Throwable) {
            false
        }
    }

    fun shutdown() {
        synchronized(this) {
            bridgeInstance?.close()
            bridgeInstance = null
        }
    }
}
