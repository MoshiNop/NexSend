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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.components.RealQrCodeView
import app.nexsend.ui.design.QrScannerReticleOverlay
import app.nexsend.ui.design.SegmentedCodeStrip
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraQrScannerSheet(
    localQrPayload: String,
    localShortCode: String,
    onQrDetected: (String) -> Unit,
    onCopyUrl: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var showMyQrTab by remember { mutableStateOf(false) }
    var torchEnabled by remember { mutableStateOf(false) }
    var useFrontCamera by remember { mutableStateOf(false) }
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
            "Camera permission denied — scan a saved QR image below or enter a pairing code on the Connect screen."
        }
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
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

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (showMyQrTab) "My Device Pairing QR" else "Scan QR Code",
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = {
                        scannerError = null
                        showMyQrTab = !showMyQrTab
                    }
                ) {
                    Text(
                        text = if (showMyQrTab) "Camera Scan" else "Show My QR",
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            if (showMyQrTab) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color(0xFF0B1224))
                            .border(1.5.dp, Color(0xFF38BDF8).copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                            .padding(14.dp)
                    ) {
                        RealQrCodeView(
                            payload = localQrPayload,
                            modifier = Modifier.size(196.dp)
                        )
                    }
                    Text(
                        text = "Peer Pairing Code (App-to-App)",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SegmentedCodeStrip(code = localShortCode)
                    Text(
                        text = localQrPayload,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    OutlinedButton(
                        onClick = onCopyUrl,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Copy Pairing Link", maxLines = 1, softWrap = false)
                    }
                }
            } else {
                if (hasCameraPerm) {
                    CameraQrPreviewBox(
                        torchEnabled = torchEnabled,
                        useFrontCamera = useFrontCamera,
                        onError = { scannerError = it },
                        onQrDecoded = { value ->
                            scannerError = null
                            onQrDetected(value)
                        }
                    )
                    Text(
                        text = "Point camera at a NexSend Web Link or Pairing QR (tap preview to refocus)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { torchEnabled = !torchEnabled },
                            enabled = !useFrontCamera,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(
                                imageVector = NexSendIcons.Flash,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = if (torchEnabled) " Flash On" else " Flash",
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        FilledTonalButton(
                            onClick = {
                                torchEnabled = false
                                useFrontCamera = !useFrontCamera
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(
                                text = if (useFrontCamera) "Back Camera" else "Front Camera",
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                } else {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = NexSendIcons.QrScanner,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(36.dp)
                            )
                            Text(
                                text = "Grant camera access to scan QR codes directly.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text("Enable Camera", maxLines = 1, softWrap = false)
                                }
                                OutlinedButton(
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
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text("App Settings", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }

                scannerError?.let { err ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                }

                OutlinedButton(
                    onClick = { imagePickerLauncher.launch("image/*") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Scan QR from Gallery Image", maxLines = 1, softWrap = false)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Close", maxLines = 1, softWrap = false)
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
    onError: (String) -> Unit,
    onQrDecoded: (String) -> Unit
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
        runCatching { cameraRef?.cameraControl?.enableTorch(torchEnabled) }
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
                    onError("No usable camera detected on this device. Use Scan from Gallery or enter a code on Connect.")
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
            } catch (t: Throwable) {
                onError("Camera unavailable: ${t.message ?: "use Scan from Gallery or manual pairing code"}")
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
        modifier = Modifier
            .fillMaxWidth()
            .height(256.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xFF0B1224)),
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
