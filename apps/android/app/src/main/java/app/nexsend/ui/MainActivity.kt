package app.nexsend.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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

        val samplePeers = listOf(
            "Workstation PC (Windows)" to "Same Wi-Fi • Instant",
            "ThinkPad X1 Carbon (Linux)" to "Same Wi-Fi • Fast",
            "Galaxy Tab S9 Ultra" to "Direct Wi-Fi • High Speed"
        )

        setContent {
            NexSendComposeRoot(
                deviceName = android.os.Build.MODEL ?: "Android Device",
                visibilityLabel = "Everyone",
                browserShareUrl = "http://192.168.1.50:53320",
                browserShareCode = "482-910",
                nearbyDeviceNames = samplePeers,
                onSendCommandJson = { cmdJson ->
                    if (cmdJson.contains("enable_everyone_for_ten_minutes")) {
                        bridge.enableTenMinuteVisibility()
                    } else if (cmdJson.contains("\"Dark\"")) {
                        bridge.setThemeMode(1)
                    } else if (cmdJson.contains("\"Light\"")) {
                        bridge.setThemeMode(2)
                    } else if (cmdJson.contains("\"System\"")) {
                        bridge.setThemeMode(0)
                    }
                }
            )
        }
    }

    override fun onDestroy() {
        if (::bridge.isInitialized) {
            bridge.close()
        }
        super.onDestroy()
    }
}
