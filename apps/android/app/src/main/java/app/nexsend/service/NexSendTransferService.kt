package app.nexsend.service

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Foreground service (`connectedDevice|dataSync`) that keeps `NexSendRuntime` and the
 * Wi-Fi multicast lock alive while transfers are in progress or the screen is off.
 */
class NexSendTransferService : Service() {
    private var hardwareAdapter: RealAndroidHardwareAdapter? = null

    override fun onCreate() {
        super.onCreate()
        hardwareAdapter = RealAndroidHardwareAdapter(applicationContext).also {
            it.setMulticastLock(true)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        hardwareAdapter?.setMulticastLock(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

