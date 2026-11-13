package app.nexsend.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Android Jetpack Compose Material 3 UI Shell for NexSend.
 *
 * Follows "The UI never makes decisions" — renders the snapshot from `nexsend-core`
 * and dispatches user actions (`onSendCommandJson`) back to the Rust brain.
 */
@Composable
fun NexSendComposeRoot(
    deviceName: String,
    visibilityLabel: String,
    browserShareUrl: String,
    browserShareCode: String,
    nearbyDeviceNames: List<Pair<String, String>>,
    onSendCommandJson: (String) -> Unit
) {
    var selectedTab by remember { mutableStateOf(0) }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = {},
                    label = { Text("Nearby") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = {},
                    label = { Text("Browser Share") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = {},
                    label = { Text("Transfers") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = {},
                    label = { Text("Settings") }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header Card with 10-minute Quick Visibility button
            Card(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(deviceName, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text("Visibility: $visibilityLabel", fontSize = 13.sp)
                    }
                    Button(onClick = {
                        onSendCommandJson("""{"command":"enable_everyone_for_ten_minutes"}""")
                    }) {
                        Text("Everyone • 10m")
                    }
                }
            }

            // Always-on Browser Share Card
            Card(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Browser Share Active", fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "$browserShareUrl  (Code: $browserShareCode)",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp
                    )
                }
            }

            Text("Nearby NexSend Devices", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)

            nearbyDeviceNames.forEach { (peerName, qualityLabel) ->
                Card(
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(peerName, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(qualityLabel, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

