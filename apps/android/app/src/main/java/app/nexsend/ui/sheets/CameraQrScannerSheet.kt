package app.nexsend.ui.sheets

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Size
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.components.RealQrCodeView
import app.nexsend.ui.design.LocalNexSendSnackbarHostState
import app.nexsend.ui.design.NexSendSnackbarHost
import app.nexsend.ui.design.QrScannerReticleOverlay
import app.nexsend.ui.design.SegmentedCodeStrip
import app.nexsend.ui.glass.GlassChip
import app.nexsend.ui.glass.GlassPill
import app.nexsend.ui.glass.GlassSheet
import app.nexsend.ui.glass.SheetHeader
import app.nexsend.ui.glass.WashPanel
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.ClearType
import app.nexsend.ui.theme.clear
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

@Composable
fun CameraQrScannerSheet(
    localQrPayload: String,
    localShortCode: String,
    onQrDetected: (String) -> Unit,
    onCopyUrl: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val c = clear
    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var showMyQrTab by remember { mutableStateOf(false) }
    var torchEnabled by remember { mutableStateOf(false) }
    var useFrontCamera by remember { mutableStateOf(false) }
    var cameraHasFlash by remember { mutableStateOf(false) }
    var scannerError by remember { mutableStateOf<String?>(null) }

    val imageScanner = remember {
        val opts = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        BarcodeScanning.getClient(opts)
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { imageScanner.close() }
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
        scannerError = if (granted) {
            null
        } else {
            "Camera permission denied — pick a saved QR image below or enter a pairing code on Connect."
        }
    }

    val photoQrPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scannerError = null
        runCatching {
            val inputImage = InputImage.fromFilePath(context, uri)
            imageScanner.process(inputImage)
                .addOnSuccessListener { barcodes ->
                    val payload = barcodes.firstNotNullOfOrNull { extractBarcodePayload(it) }
                    when {
                        payload == null -> {
                            scannerError = "No readable QR code found in the selected image."
                        }
                        NexSendAndroidBridge.isSupportedQrPayload(payload) -> {
                            onQrDetected(payload)
                        }
                        else -> {
                            scannerError = "Image QR is not a supported NexSend, Web, or Wi-Fi link."
                        }
                    }
                }
                .addOnFailureListener { err ->
                    scannerError = "Failed to scan image: ${err.message ?: "unknown error"}"
                }
        }.onFailure { err ->
            scannerError = "Could not open selected image: ${err.message ?: "unknown error"}"
        }
    }

    GlassSheet(
        onDismiss = onDismiss,
        footerOverlay = {
            LocalNexSendSnackbarHostState.current?.let { hostState ->
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                ) {
                    NexSendSnackbarHost(hostState = hostState)
                }
            }
        }
    ) {
        SheetHeader(
            title = if (showMyQrTab) "My Device Pairing QR" else "Scan QR Code",
            subtitle = if (showMyQrTab) "Show to another NexSend device" else "Pair instantly with camera or photo",
            onClose = onDismiss,
        )

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth(),
        ) {
            val isCompactLandscape = maxWidth > maxHeight || maxHeight < 460.dp
            val previewMaxHeight = if (isCompactLandscape) 184.dp else 220.dp

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlassChip(
                        label = "Camera Scan",
                        selected = !showMyQrTab,
                        onClick = {
                            scannerError = null
                            showMyQrTab = false
                        },
                        accent = Candy.Sky,
                        modifier = Modifier.weight(1f),
                    )
                    GlassChip(
                        label = "Show My QR",
                        selected = showMyQrTab,
                        onClick = {
                            scannerError = null
                            showMyQrTab = true
                        },
                        accent = Candy.Grape,
                        modifier = Modifier.weight(1f),
                    )
                }

                if (showMyQrTab) {
                    if (isCompactLandscape) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(Color.White)
                                    .border(1.5.dp, Candy.Sky.copy(alpha = 0.4f), RoundedCornerShape(22.dp))
                                    .padding(12.dp)
                            ) {
                                RealQrCodeView(
                                    payload = localQrPayload,
                                    modifier = Modifier.size(148.dp)
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "Peer Pairing Code (App-to-App)",
                                    style = ClearType.label,
                                    color = c.muted
                                )
                                SegmentedCodeStrip(code = localShortCode)
                                Text(
                                    text = localQrPayload,
                                    style = ClearType.hint,
                                    color = Candy.Sky,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                                GlassPill(
                                    label = "Copy Pairing Link",
                                    leading = { Icon(LucideIcons.Copy, null, modifier = Modifier.size(16.dp)) },
                                    onClick = onCopyUrl,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(24.dp))
                                    .background(Color.White)
                                    .border(1.5.dp, Candy.Sky.copy(alpha = 0.4f), RoundedCornerShape(24.dp))
                                    .padding(14.dp)
                            ) {
                                RealQrCodeView(
                                    payload = localQrPayload,
                                    modifier = Modifier.size(192.dp)
                                )
                            }
                            Text(
                                text = "Peer Pairing Code (App-to-App)",
                                style = ClearType.label,
                                color = c.muted
                            )
                            SegmentedCodeStrip(code = localShortCode)
                            Text(
                                text = localQrPayload,
                                style = ClearType.hint,
                                color = Candy.Sky,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                            GlassPill(
                                label = "Copy Pairing Link",
                                leading = { Icon(LucideIcons.Copy, null, modifier = Modifier.size(16.dp)) },
                                onClick = onCopyUrl,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                } else {
                    val controlsBlock: @Composable () -> Unit = {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (hasCameraPerm) {
                                Text(
                                    text = "Point camera at a NexSend Web QR, Pairing QR, or Wi-Fi Hotspot QR (tap preview to refocus).",
                                    style = ClearType.sub,
                                    color = c.muted
                                )
                                val flashSupported = cameraHasFlash && !useFrontCamera
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    GlassPill(
                                        label = when {
                                            !flashSupported -> "No Flash"
                                            torchEnabled -> "Flash On"
                                            else -> "Flash"
                                        },
                                        enabled = flashSupported,
                                        accent = if (torchEnabled) Candy.Tangerine else null,
                                        leading = { Icon(LucideIcons.Zap, null, modifier = Modifier.size(16.dp)) },
                                        onClick = { torchEnabled = !torchEnabled },
                                        modifier = Modifier.weight(1f),
                                    )
                                    GlassPill(
                                        label = if (useFrontCamera) "Back Camera" else "Front Camera",
                                        leading = { Icon(LucideIcons.Camera, null, modifier = Modifier.size(16.dp)) },
                                        onClick = {
                                            torchEnabled = false
                                            useFrontCamera = !useFrontCamera
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            scannerError?.let { err ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Candy.Tomato.copy(alpha = if (c.isDark) 0.24f else 0.14f))
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                ) {
                                    Text(text = err, style = ClearType.sub, color = Candy.Tomato)
                                }
                            }

                            GlassPill(
                                label = "Pick QR Image from Gallery",
                                leading = { Icon(LucideIcons.Image, null, modifier = Modifier.size(16.dp)) },
                                onClick = {
                                    photoQrPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    if (hasCameraPerm && isCompactLandscape) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            CameraQrPreviewBox(
                                torchEnabled = torchEnabled,
                                useFrontCamera = useFrontCamera,
                                maxPreviewHeight = previewMaxHeight,
                                onFlashAvailabilityChanged = { hasFlash ->
                                    cameraHasFlash = hasFlash
                                    if (!hasFlash) torchEnabled = false
                                },
                                onError = { scannerError = it },
                                onQrDecoded = { value ->
                                    scannerError = null
                                    onQrDetected(value)
                                },
                                modifier = Modifier.weight(1f)
                            )
                            Box(modifier = Modifier.weight(1f)) {
                                controlsBlock()
                            }
                        }
                    } else {
                        if (hasCameraPerm) {
                            CameraQrPreviewBox(
                                torchEnabled = torchEnabled,
                                useFrontCamera = useFrontCamera,
                                maxPreviewHeight = previewMaxHeight,
                                onFlashAvailabilityChanged = { hasFlash ->
                                    cameraHasFlash = hasFlash
                                    if (!hasFlash) torchEnabled = false
                                },
                                onError = { scannerError = it },
                                onQrDecoded = { value ->
                                    scannerError = null
                                    onQrDetected(value)
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            WashPanel(shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Icon(
                                        imageVector = LucideIcons.QrCode,
                                        contentDescription = null,
                                        tint = Candy.Sky,
                                        modifier = Modifier.size(36.dp)
                                    )
                                    Text(
                                        text = "Grant camera access to scan QR codes directly.",
                                        style = ClearType.body,
                                        color = c.ink,
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        GlassPill(
                                            label = "Enable Camera",
                                            accent = Candy.Sky,
                                            onClick = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
                                            modifier = Modifier.weight(1f),
                                        )
                                        GlassPill(
                                            label = "App Settings",
                                            onClick = {
                                                runCatching {
                                                    context.startActivity(
                                                        Intent(
                                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                            Uri.parse("package:${context.packageName}")
                                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    )
                                                }
                                            },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }
                        controlsBlock()
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    GlassPill(label = "Close", onClick = onDismiss)
                }
            }
        }
    }
}

@OptIn(ExperimentalGetImage::class)
@Composable
private fun CameraQrPreviewBox(
    torchEnabled: Boolean,
    useFrontCamera: Boolean,
    maxPreviewHeight: Dp,
    onFlashAvailabilityChanged: (Boolean) -> Unit,
    onError: (String) -> Unit,
    onQrDecoded: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val composeLifecycleOwner = LocalLifecycleOwner.current
    val lifecycleOwner: LifecycleOwner = remember(context, composeLifecycleOwner) {
        context.findComponentActivity() ?: composeLifecycleOwner
    }
    val detectedOnce = remember { AtomicBoolean(false) }
    val lastRejectedAtMs = remember { AtomicLong(0L) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val scanner = remember {
        val opts = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        BarcodeScanning.getClient(opts)
    }

    var cameraRef by remember { mutableStateOf<Camera?>(null) }
    val previewView = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    DisposableEffect(cameraRef, previewView) {
        val listener = android.view.View.OnTouchListener { view, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                val camera = cameraRef ?: return@OnTouchListener false
                val point = previewView.meteringPointFactory.createPoint(event.x, event.y)
                val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                    .setAutoCancelDuration(3, TimeUnit.SECONDS)
                    .build()
                runCatching { camera.cameraControl.startFocusAndMetering(action) }
                view.performClick()
            }
            true
        }
        previewView.setOnTouchListener(listener)
        onDispose {
            previewView.setOnTouchListener(null)
        }
    }

    DisposableEffect(torchEnabled, cameraRef) {
        val cam = cameraRef
        if (cam != null && runCatching { cam.cameraInfo.hasFlashUnit() }.getOrDefault(false)) {
            runCatching { cam.cameraControl.enableTorch(torchEnabled) }
        }
        onDispose {}
    }

    DisposableEffect(lifecycleOwner, previewView, useFrontCamera) {
        var boundProvider: ProcessCameraProvider? = null
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                boundProvider = provider

                val selector = resolveCameraSelector(provider, useFrontCamera)
                if (selector == null) {
                    onFlashAvailabilityChanged(false)
                    onError("No usable camera detected on this device. Pick a QR image from Gallery or enter a code on Connect.")
                    return@addListener
                }

                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(1280, 720),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val preview = Preview.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .build()
                    .apply {
                        setSurfaceProvider(previewView.surfaceProvider)
                    }

                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .apply {
                        setAnalyzer(executor) { imageProxy ->
                            val mediaImage = imageProxy.image
                            if (mediaImage == null || detectedOnce.get()) {
                                imageProxy.close()
                                return@setAnalyzer
                            }
                            val input = InputImage.fromMediaImage(
                                mediaImage,
                                imageProxy.imageInfo.rotationDegrees
                            )
                            scanner.process(input)
                                .addOnSuccessListener { barcodes ->
                                    val firstVal = barcodes.firstNotNullOfOrNull { extractBarcodePayload(it) }
                                    if (!firstVal.isNullOrBlank()) {
                                        if (NexSendAndroidBridge.isSupportedQrPayload(firstVal)) {
                                            if (detectedOnce.compareAndSet(false, true)) {
                                                ContextCompat.getMainExecutor(context).execute {
                                                    onQrDecoded(firstVal)
                                                }
                                            }
                                        } else {
                                            val nowMs = System.currentTimeMillis()
                                            val prevMs = lastRejectedAtMs.get()
                                            if (nowMs - prevMs > 1800L && lastRejectedAtMs.compareAndSet(prevMs, nowMs)) {
                                                ContextCompat.getMainExecutor(context).execute {
                                                    onError("Scanned unsupported QR content — point at a NexSend, Web, or Wi-Fi QR")
                                                }
                                            }
                                        }
                                    }
                                }
                                .addOnFailureListener { err ->
                                    val nowMs = System.currentTimeMillis()
                                    val prevMs = lastRejectedAtMs.get()
                                    if (nowMs - prevMs > 2500L && lastRejectedAtMs.compareAndSet(prevMs, nowMs)) {
                                        ContextCompat.getMainExecutor(context).execute {
                                            onError("QR scanner error: ${err.message ?: "use Pick QR Image from Gallery"}")
                                        }
                                    }
                                }
                                .addOnCompleteListener {
                                    imageProxy.close()
                                }
                        }
                    }

                provider.unbindAll()
                val camera = provider.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    preview,
                    analysis
                )
                cameraRef = camera
                onFlashAvailabilityChanged(runCatching { camera.cameraInfo.hasFlashUnit() }.getOrDefault(false))
                runCatching {
                    val centerPoint = previewView.meteringPointFactory.createPoint(
                        (previewView.width.coerceAtLeast(1)) / 2f,
                        (previewView.height.coerceAtLeast(1)) / 2f
                    )
                    val focusAction = FocusMeteringAction.Builder(centerPoint, FocusMeteringAction.FLAG_AF)
                        .setAutoCancelDuration(4, TimeUnit.SECONDS)
                        .build()
                    camera.cameraControl.startFocusAndMetering(focusAction)
                }
            } catch (e: Exception) {
                onFlashAvailabilityChanged(false)
                app.nexsend.bridge.NexSendDiagLog.warn("CameraQrScanner", "Camera initialization failed", e)
                onError("Camera unavailable: ${e.message ?: "use Pick QR Image from Gallery or manual pairing code"}")
            }
        }, ContextCompat.getMainExecutor(context))

        onDispose {
            cameraRef = null
            runCatching { boundProvider?.unbindAll() }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { scanner.close() }
            runCatching { executor.shutdown() }
        }
    }

    Box(
        modifier = modifier
            .heightIn(min = 164.dp, max = maxPreviewHeight)
            .clip(RoundedCornerShape(22.dp))
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { previewView }
        )
        QrScannerReticleOverlay()
    }
}

private fun resolveCameraSelector(
    provider: ProcessCameraProvider,
    preferFront: Boolean
): CameraSelector? {
    val preferred = if (preferFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
    val fallback = if (preferFront) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
    if (runCatching { provider.hasCamera(preferred) }.getOrDefault(false)) return preferred
    if (runCatching { provider.hasCamera(fallback) }.getOrDefault(false)) return fallback
    return runCatching {
        val any = CameraSelector.Builder().build()
        if (provider.hasCamera(any)) any else null
    }.getOrNull()
}

private fun extractBarcodePayload(barcode: Barcode): String? {
    val candidates = listOf(
        barcode.rawValue,
        barcode.displayValue,
        barcode.url?.url,
        barcode.rawBytes?.let { String(it, Charsets.UTF_8) }
    )
    return candidates.firstOrNull { !it.isNullOrBlank() }?.trim()
}

private tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}
