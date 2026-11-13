package app.nexsend.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.service.RealAndroidHardwareAdapter

class MainActivity : ComponentActivity() {
    private lateinit var bridge: NexSendAndroidBridge

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val hardware = RealAndroidHardwareAdapter(applicationContext)
        hardware.setMulticastLock(true)
        bridge = NexSendAndroidBridge(hardware)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                NexSendComposeRoot(
                    deviceName = android.os.Build.MODEL ?: "Android Device",
                    visibilityLabel = "Everyone",
                    browserShareUrl = "https://192.168.1.50:53320",
                    browserShareCode = "100-200",
                    nearbyDeviceNames = emptyList(),
                    onSendCommandJson = { _ -> }
                )
            }
        }
    }
}

