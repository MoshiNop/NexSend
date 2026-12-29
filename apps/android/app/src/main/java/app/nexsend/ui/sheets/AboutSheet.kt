package app.nexsend.ui.sheets

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.nexsend.R
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.ui.art.ArrivalScene
import app.nexsend.ui.art.landing
import app.nexsend.ui.art.rememberSceneClock
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonRow
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftGroupHeader
import app.nexsend.ui.soft.SoftIconBox
import app.nexsend.ui.soft.SoftLabel
import app.nexsend.ui.soft.SoftSettingDivider
import app.nexsend.ui.soft.SoftSettingGroup
import app.nexsend.ui.soft.SoftSettingRow
import app.nexsend.ui.soft.SoftSheetContainer
import app.nexsend.ui.soft.softSurface
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft

private const val SOURCE_URL = "https://github.com/MoshiNop/NexSend"

/** The version this app was built as. */
fun appVersion(context: Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }
        ?: "0.1.1"

/** The app itself: what it is, how it protects files, who may use its code, and where that code is. */
@Composable
fun AppInfoDialog(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onEditDeviceProfile: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = soft
    val context = LocalContext.current
    val open: (String) -> Unit = { url ->
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure {
                bridge.copyTextToClipboard("Address", url)
            }
    }
    var showsLicense by rememberSaveable { mutableStateOf(false) }
    var showsParts by rememberSaveable { mutableStateOf(false) }

    SoftSheetContainer(
        onDismiss = onDismiss,
        banner = { AboutScene() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp, bottom = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "NexSend",
                style = SoftType.headline,
                color = s.ink,
                modifier = Modifier.semantics { heading() },
            )
            SoftLabel("Version ${appVersion(context)} · Free and open source", caps = false, textAlign = TextAlign.Center)
            Text(
                text = "Your files go straight from device to device.\nNo account, no cloud.",
                style = SoftType.body,
                color = s.ink2,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 2.dp),
            )
        }

        val facts = listOf(
            Triple("Encrypted", "ChaCha20-\u200BPoly1305", LucideIcons.Lock),
            Triple("Checked", "BLAKE3 on every file", LucideIcons.ShieldCheck),
            Triple("Recognized", "Ed25519 device keys", LucideIcons.Key),
        )
        val tones = listOf(s.lavender to s.lavenderInk, s.mint to s.mintInk, s.butter to s.butterInk)
        BoxWithConstraints {
            // Three tiles side by side need room for a whole word each; else they are rows.
            if (maxWidth / LocalDensity.current.fontScale >= 300.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    facts.forEachIndexed { i, (title, text, icon) ->
                        Fact(
                            icon, tones[i].first, tones[i].second, title, text,
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .landing(i),
                        )
                    }
                }
            } else {
                SoftSettingGroup {
                    facts.forEachIndexed { i, (title, text, icon) ->
                        if (i > 0) SoftSettingDivider()
                        SoftSettingRow(icon = icon, iconBg = tones[i].first, iconTint = tones[i].second, title = title, subtitle = text, trailing = {})
                    }
                }
            }
        }

        SoftSettingGroup {
            SoftSettingRow(
                icon = LucideIcons.Github,
                iconBg = s.inverse,
                iconTint = s.onInverse,
                title = "Source code on GitHub",
                subtitle = "github.com/MoshiNop/NexSend",
                onClick = { open(SOURCE_URL) },
                trailing = { LeavesApp() },
                modifier = Modifier.testTag("about_github"),
            )
            SoftSettingDivider()
            SoftSettingRow(
                icon = LucideIcons.Sparkles,
                iconBg = s.peach,
                iconTint = s.peachInk,
                title = "What is new",
                subtitle = "Every version, with its installers",
                onClick = { open("$SOURCE_URL/releases") },
                trailing = { LeavesApp() },
            )
            SoftSettingDivider()
            SoftSettingRow(
                icon = LucideIcons.TriangleAlert,
                iconBg = s.sky,
                iconTint = s.skyInk,
                title = "Report a problem",
                subtitle = "Or suggest something",
                onClick = { open("$SOURCE_URL/issues") },
                trailing = { LeavesApp() },
            )
        }

        SoftSettingGroup {
            SoftSettingRow(
                icon = LucideIcons.Scale,
                iconBg = s.accentSoft,
                iconTint = s.accentText,
                title = "MIT License",
                subtitle = "Copyright (c) 2026 MoshiNop and NexSend Contributors. Use it, change it and share it, also in your own work.",
                onClick = { showsLicense = !showsLicense },
                trailing = { Unfolds(showsLicense) },
                modifier = Modifier.testTag("about_license"),
            )
            AnimatedVisibility(visible = showsLicense) { FinePrint(MIT_LICENSE) }
            SoftSettingDivider()
            SoftSettingRow(
                icon = LucideIcons.Files,
                iconBg = s.mint,
                iconTint = s.mintInk,
                title = "Made with",
                subtitle = "Typeface, icons and libraries of others",
                onClick = { showsParts = !showsParts },
                trailing = { Unfolds(showsParts) },
            )
            AnimatedVisibility(visible = showsParts) { FinePrint(MADE_WITH) }
        }

        SoftGroupHeader("This phone")
        SoftCard(contentPadding = PaddingValues(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Detail("Name", state.alias)
                Detail("Address", state.localIps.joinToString(", ").ifBlank { "Not on a network" }, mono = true)
                Detail("Files are saved to", state.downloadDir)
                Detail("Fingerprint", state.fingerprintHex.take(24) + "…", mono = true)
                SoftButtonRow(modifier = Modifier.fillMaxWidth(), spacing = 8.dp) {
                    SoftButton(
                        label = "Copy fingerprint",
                        leadingIcon = LucideIcons.Copy,
                        onClick = { bridge.copyTextToClipboard("Device Fingerprint", state.fingerprintHex) },
                        variant = SoftButtonVariant.Soft,
                    )
                    SoftButton(
                        label = "Change name",
                        leadingIcon = LucideIcons.Pencil,
                        onClick = {
                            onDismiss()
                            onEditDeviceProfile()
                        },
                        variant = SoftButtonVariant.Soft,
                    )
                }
            }
        }

        SoftButton(
            label = "Close",
            onClick = onDismiss,
            variant = SoftButtonVariant.Primary,
            large = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** The app's icon floats before the sun of the landscape. */
@Composable
private fun AboutScene() {
    val clock = rememberSceneClock()
    val shape = RoundedCornerShape(23.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(196.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        ArrivalScene(Modifier.fillMaxSize())
        Image(
            painter = painterResource(R.drawable.ic_nexsend_brand),
            contentDescription = null,
            modifier = Modifier
                .padding(top = 58.dp)
                .graphicsLayer {
                    translationY = 3.dp.toPx() * clock.swing(5.2f)
                    rotationZ = 1.6f * clock.swing(7.4f, 0.2f)
                }
                .landing()
                .size(84.dp)
                .shadow(12.dp, shape, ambientColor = Color.Black.copy(alpha = 0.35f), spotColor = Color.Black.copy(alpha = 0.35f))
                .clip(shape),
        )
    }
}

@Composable
private fun Fact(icon: ImageVector, ground: Color, ink: Color, title: String, text: String, modifier: Modifier) {
    val s = soft
    Column(
        modifier = modifier
            .softSurface(s.card, RoundedCornerShape(20.dp), s.line)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        SoftIconBox(icon = icon, background = ground, tint = ink, size = 34.dp, modifier = Modifier.padding(bottom = 6.dp))
        Text(title, style = SoftType.itemTitle, color = s.ink)
        Text(text, style = SoftType.meta, color = s.ink2)
    }
}

@Composable
private fun Detail(name: String, value: String, mono: Boolean = false) {
    val s = soft
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        SoftLabel(name)
        Text(value, style = if (mono) SoftType.mono else SoftType.body, color = s.ink)
    }
}

@Composable
private fun FinePrint(text: String) = Text(
    text = text,
    style = SoftType.mono.copy(fontSize = SoftType.meta.fontSize * 0.88f, lineHeight = SoftType.meta.lineHeight),
    color = soft.ink2,
    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
)

/** Marks a row that opens the browser. */
@Composable
private fun LeavesApp() = Icon(LucideIcons.ArrowUpRight, contentDescription = null, tint = soft.ink3, modifier = Modifier.size(18.dp))

@Composable
private fun Unfolds(open: Boolean) = Icon(
    imageVector = if (open) LucideIcons.ChevronUp else LucideIcons.ChevronDown,
    contentDescription = if (open) "Hide" else "Show",
    tint = soft.ink3,
    modifier = Modifier.size(18.dp),
)

private const val MADE_WITH = "Geist and Geist Mono, SIL Open Font License 1.1\n" +
    "Lucide icons, ISC License\n" +
    "Jetpack Compose, CameraX and other AndroidX libraries, Apache License 2.0\n" +
    "ZXing, Apache License 2.0\n" +
    "Rust and the crates listed in Cargo.lock, under their own licenses"

private const val MIT_LICENSE = "MIT License\n\n" +
    "Copyright (c) 2026 MoshiNop and NexSend Contributors\n\n" +
    "Permission is hereby granted, free of charge, to any person obtaining a copy of this software and " +
    "associated documentation files (the \"Software\"), to deal in the Software without restriction, including " +
    "without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell " +
    "copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the " +
    "following conditions:\n\n" +
    "The above copyright notice and this permission notice shall be included in all copies or substantial " +
    "portions of the Software.\n\n" +
    "THE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT " +
    "LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO " +
    "EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER " +
    "IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR " +
    "THE USE OR OTHER DEALINGS IN THE SOFTWARE."
