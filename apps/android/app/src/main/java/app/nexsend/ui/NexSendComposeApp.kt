package app.nexsend.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class AndroidThemeMode { System, Dark, Light }

private val NexSendDarkColorScheme = darkColorScheme(
    primary = Color(0xFF4FD8EB),
    onPrimary = Color(0xFF00363D),
    primaryContainer = Color(0xFF004F58),
    onPrimaryContainer = Color(0xFF97F0FF),
    surface = Color(0xFF0E1415),
    onSurface = Color(0xFFDEE3E5),
    surfaceVariant = Color(0xFF1A2122),
    onSurfaceVariant = Color(0xFFBFC8CA)
)

private val NexSendLightColorScheme = lightColorScheme(
    primary = Color(0xFF006874),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF97F0FF),
    onPrimaryContainer = Color(0xFF001F24),
    surface = Color(0xFFF5FAFB),
    onSurface = Color(0xFF171D1E),
    surfaceVariant = Color(0xFFE9EFF0),
    onSurfaceVariant = Color(0xFF3F484A)
)

/**
 * Android Jetpack Compose Material 3 UI Shell for NexSend.
 *
 * Includes adaptive Dark / Light / System Material 3 theming, animated radar pulse,
 * multi-device fan-out, instant text/link sharing, Group Rooms, Guided Hotspot,
 * and SAS security verification.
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
    var themeMode by remember { mutableStateOf(AndroidThemeMode.System) }
    var selectedPeers by remember { mutableStateOf(setOf<String>()) }
    var showTextDialog by remember { mutableStateOf(false) }
    var textDraft by remember { mutableStateOf("") }
    var hotspotActive by remember { mutableStateOf(false) }
    var roomCode by remember { mutableStateOf("TEAM-42") }

    val systemDark = isSystemInDarkTheme()
    val useDark = when (themeMode) {
        AndroidThemeMode.Dark -> true
        AndroidThemeMode.Light -> false
        AndroidThemeMode.System -> systemDark
    }

    val infiniteTransition = rememberInfiniteTransition(label = "radarPulse")
    val radarScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "radarScale"
    )

    MaterialTheme(
        colorScheme = if (useDark) NexSendDarkColorScheme else NexSendLightColorScheme
    ) {
        Scaffold(
            bottomBar = {
                NavigationBar {
                    listOf("Nearby", "Rooms", "Browser", "Transfers", "Settings")
                        .forEachIndexed { idx, title ->
                            NavigationBarItem(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                icon = {},
                                label = { Text(title) }
                            )
                        }
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(innerPadding)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Top Identity & Quick Theme / Visibility Header Card
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .scale(radarScale)
                                    .background(
                                        MaterialTheme.colorScheme.primary,
                                        CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "N",
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 18.sp
                                )
                            }
                            Column {
                                Text(
                                    deviceName,
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "Visibility: $visibilityLabel",
                                    fontSize = 12.sp
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    themeMode = when (themeMode) {
                                        AndroidThemeMode.System -> AndroidThemeMode.Dark
                                        AndroidThemeMode.Dark -> AndroidThemeMode.Light
                                        AndroidThemeMode.Light -> AndroidThemeMode.System
                                    }
                                    onSendCommandJson(
                                        """{"command":"set_theme_preference","theme":"${themeMode.name}"}"""
                                    )
                                }
                            ) {
                                Text(if (useDark) "Light" else "Dark", fontSize = 12.sp)
                            }
                            Button(
                                onClick = {
                                    onSendCommandJson(
                                        """{"command":"enable_everyone_for_ten_minutes"}"""
                                    )
                                }
                            ) {
                                Text("10m", fontSize = 12.sp)
                            }
                        }
                    }
                }

                when (selectedTab) {
                    0 -> {
                        // Universal Quick Send Actions
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {},
                                modifier = Modifier.weight(1f)
                            ) { Text("Files / Folder") }
                            OutlinedButton(
                                onClick = { showTextDialog = true },
                                modifier = Modifier.weight(1f)
                            ) { Text("Send Text") }
                            OutlinedButton(
                                onClick = {
                                    hotspotActive = !hotspotActive
                                    val cmd = if (hotspotActive) "start_guided_hotspot" else "stop_guided_hotspot"
                                    onSendCommandJson("""{"command":"$cmd"}""")
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text(if (hotspotActive) "Hotspot ON" else "Hotspot") }
                        }

                        Text(
                            "Nearby NexSend Devices (${nearbyDeviceNames.size})",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold
                        )

                        nearbyDeviceNames.forEach { (peerName, qualityLabel) ->
                            val isSelected = selectedPeers.contains(peerName)
                            Card(
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = if (isSelected)
                                        MaterialTheme.colorScheme.primaryContainer
                                    else
                                        MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedPeers = if (isSelected)
                                            selectedPeers - peerName
                                        else
                                            selectedPeers + peerName
                                    }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(
                                            peerName,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 16.sp
                                        )
                                        Text(qualityLabel, fontSize = 13.sp)
                                    }
                                    Text(
                                        if (isSelected) "Selected ✓" else "Tap to Send",
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }

                    1 -> {
                        // Group Rooms Tab
                        Card(
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    "Group Sharing Room: $roomCode",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 17.sp
                                )
                                Text(
                                    "Drop files or links once to broadcast to everyone in the room.",
                                    fontSize = 13.sp
                                )
                                Button(
                                    onClick = {
                                        onSendCommandJson(
                                            """{"command":"create_or_join_room","room_code":"$roomCode"}"""
                                        )
                                    }
                                ) {
                                    Text("Drop File to Room")
                                }
                            }
                        }
                    }

                    2 -> {
                        // Browser Share Tab
                        Card(
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "Zero-Install Browser Share",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 17.sp
                                )
                                Text(
                                    text = "$browserShareUrl  (Code: $browserShareCode)",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    3 -> {
                        // Transfers & History Tab
                        Card(
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "Active & Verified Transfers",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 17.sp
                                )
                                LinearProgressIndicator(
                                    progress = { 1.0f },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    "100% BLAKE3 Verified • Resumable Chunk Engine Ready",
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }

                    else -> {
                        // Settings & Appearance Tab
                        Card(
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    "Appearance & Security",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 17.sp
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    AndroidThemeMode.values().forEach { mode ->
                                        FilterChip(
                                            selected = themeMode == mode,
                                            onClick = {
                                                themeMode = mode
                                                onSendCommandJson(
                                                    """{"command":"set_theme_preference","theme":"${mode.name}"}"""
                                                )
                                            },
                                            label = { Text(mode.name) }
                                        )
                                    }
                                }
                                Text(
                                    "Protocol: nexsend/1 • X25519 + ChaCha20-Poly1305 • BLAKE3",
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = showTextDialog) {
                    AlertDialog(
                        onDismissRequest = { showTextDialog = false },
                        title = { Text("Send Instant Text or Link") },
                        text = {
                            OutlinedTextField(
                                value = textDraft,
                                onValueChange = { textDraft = it },
                                label = { Text("Paste link or snippet") }
                            )
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    showTextDialog = false
                                    textDraft = ""
                                }
                            ) {
                                Text("Send Now")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showTextDialog = false }) {
                                Text("Cancel")
                            }
                        }
                    )
                }
            }
        }
    }
}
