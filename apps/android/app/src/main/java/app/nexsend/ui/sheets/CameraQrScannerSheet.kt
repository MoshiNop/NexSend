package app.nexsend.ui.sheets

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.components.RealQrCodeView
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftCodeBoxes
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftSegmentedControl
import app.nexsend.ui.soft.SoftSheetContainer
import app.nexsend.ui.soft.SoftTextField
import app.nexsend.ui.soft.softPressable
import app.nexsend.ui.theme.LocalSoftMotion
import app.nexsend.ui.theme.SoftPalette
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun CameraQrScannerSheet(
    localQrPayload: String,
    localShortCode: String,
    localAlias: String,
    initialTab: Int = 0,
    onScannedPayload: (String) -> Unit,
    onManualCodeConnect: (String) -> String?,
    onCopyCode: () -> Unit,
    onDismiss: () -> Unit
) {
    val s = soft
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    var activeTab by rememberSaveable { mutableIntStateOf(initialTab.coerceIn(0, 1)) }
    var manualCode by rememberSaveable { mutableStateOf("") }
    var manualError by remember { mutableStateOf<String?>(null) }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var permissionRequestedOnce by rememberSaveable { mutableStateOf(false) }
    var permanentlyDenied by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var galleryScanStatus by remember { mutableStateOf<String?>(null) }
    var isScanningGallery by remember { mutableStateOf(false) }
    var torchEnabled by remember { mutableStateOf(false) }
    var useFrontCamera by remember { mutableStateOf(false) }
    var detectedFeedback by remember { mutableStateOf<String?>(null) }
    var focusTapPoint by remember { mutableStateOf<Offset?>(null) }

    val latestOnScanned by rememberUpdatedState(onScannedPayload)

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (!granted) {
            val activity = context.findComponentActivity()
            val showRationale = activity != null &&
                ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
            permanentlyDenied = !showRationale
        } else {
            permanentlyDenied = false
            cameraError = null
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val nowGranted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
                hasCameraPermission = nowGranted
                if (nowGranted) {
                    permanentlyDenied = false
                    cameraError = null
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(activeTab, hasCameraPermission, permissionRequestedOnce) {
        if (activeTab == 0 && !hasCameraPermission && !permissionRequestedOnce) {
            permissionRequestedOnce = true
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val galleryPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        isScanningGallery = true
        galleryScanStatus = "Analyzing image for QR code…"
        coroutineScope.launch {
            val scanned = decodeQrFromUri(context, uri)
            isScanningGallery = false
            if (!scanned.isNullOrBlank()) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                galleryScanStatus = null
                latestOnScanned(scanned)
                onDismiss()
            } else {
                galleryScanStatus = "No QR code detected in that image. Try cropping closer or use the live camera."
            }
        }
    }

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = if (activeTab == 0) "Scan QR Code" else "My Pairing QR",
        subtitle = if (activeTab == 0) {
            "Point at another NexSend device to connect instantly over LAN."
        } else {
            "$localAlias • Share this code or QR with a nearby device."
        },
    ) {
        SoftSegmentedControl(
            options = listOf("Scan QR", "My QR Code"),
            selectedIndex = activeTab,
            onSelect = { activeTab = it },
            onCanvas = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("qr_mode_tabs"),
        )

        if (activeTab == 0) {
            if (hasCameraPermission) {
                LiveCameraQrViewfinder(
                    torchEnabled = torchEnabled,
                    useFrontCamera = useFrontCamera,
                    cameraError = cameraError,
                    detectedFeedback = detectedFeedback,
                    focusTapPoint = focusTapPoint,
                    onFocusTap = { focusTapPoint = it },
                    onCameraError = { cameraError = it },
                    onQrDetected = { raw ->
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        detectedFeedback = "QR code detected! Connecting…"
                        latestOnScanned(raw)
                        onDismiss()
                    },
                    onToggleTorch = { torchEnabled = !torchEnabled },
                    onSwitchCamera = {
                        useFrontCamera = !useFrontCamera
                        if (useFrontCamera) torchEnabled = false
                    },
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SoftButton(
                        label = if (isScanningGallery) "Scanning…" else "Scan Photo",
                        onClick = {
                            galleryScanStatus = null
                            galleryPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        enabled = !isScanningGallery,
                        variant = SoftButtonVariant.Soft,
                        leadingIcon = LucideIcons.Image,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("qr_scan_gallery_btn"),
                    )
                    SoftButton(
                        label = "Show My QR",
                        onClick = { activeTab = 1 },
                        variant = SoftButtonVariant.Soft,
                        leadingIcon = LucideIcons.QrCode,
                        modifier = Modifier.weight(1f),
                    )
                }

                galleryScanStatus?.let { statusMsg ->
                    SoftCard(
                        backgroundColor = if (isScanningGallery) s.canvas else s.badSoft,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (isScanningGallery) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = s.orange,
                                )
                            }
                            Text(
                                text = statusMsg,
                                style = SoftType.meta,
                                color = if (isScanningGallery) s.ink else s.bad,
                            )
                        }
                    }
                }
            } else {
                CameraPermissionRationaleCard(
                    permanentlyDenied = permanentlyDenied,
                    onRequestPermission = {
                        permissionRequestedOnce = true
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    onOpenSettings = {
                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.fromParts("package", context.packageName, null)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { context.startActivity(intent) }
                    },
                    onPickFromGallery = {
                        galleryScanStatus = null
                        galleryPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Or enter pairing code or IP",
                    style = SoftType.groupLabel,
                    color = s.ink2,
                )
                SoftTextField(
                    value = manualCode,
                    onValueChange = {
                        manualCode = it
                        manualError = null
                    },
                    placeholder = "482-910, 192.168.1.42:53319, or nexsend://",
                    backgroundColor = s.canvas,
                    modifier = Modifier.testTag("qr_manual_code_input"),
                )
                manualError?.let { err ->
                    Text(text = err, style = SoftType.meta, color = s.bad)
                }
                SoftButton(
                    label = "Connect",
                    onClick = {
                        val err = onManualCodeConnect(manualCode)
                        if (err == null) onDismiss() else manualError = err
                    },
                    enabled = manualCode.isNotBlank(),
                    variant = SoftButtonVariant.Primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("qr_manual_connect_btn"),
                )
            }
        } else {
            SoftCard(
                backgroundColor = SoftPalette.Lavender,
                shape = RoundedCornerShape(24.dp),
                contentPadding = PaddingValues(18.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RealQrCodeView(
                        payload = localQrPayload,
                        modifier = Modifier.size(204.dp),
                    )
                    Text(
                        text = localAlias,
                        style = SoftType.sectionTitle,
                        color = SoftPalette.OnPastelInk,
                    )
                    SoftCodeBoxes(
                        code = localShortCode,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SoftButton(
                            label = "Copy Code",
                            onClick = onCopyCode,
                            variant = SoftButtonVariant.OnPastelInk,
                            leadingIcon = LucideIcons.Copy,
                            modifier = Modifier.weight(1f),
                        )
                        SoftButton(
                            label = "Scan Peer",
                            onClick = { activeTab = 0 },
                            variant = SoftButtonVariant.OnPastelWhite,
                            leadingIcon = LucideIcons.Scan,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
@androidx.annotation.OptIn(markerClass = [androidx.camera.core.ExperimentalGetImage::class])
private fun LiveCameraQrViewfinder(
    torchEnabled: Boolean,
    useFrontCamera: Boolean,
    cameraError: String?,
    detectedFeedback: String?,
    focusTapPoint: Offset?,
    onFocusTap: (Offset?) -> Unit,
    onCameraError: (String?) -> Unit,
    onQrDetected: (String) -> Unit,
    onToggleTorch: () -> Unit,
    onSwitchCamera: () -> Unit,
) {
    val s = soft
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnQrDetected by rememberUpdatedState(onQrDetected)
    val latestOnCameraError by rememberUpdatedState(onCameraError)

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val hasEmittedScan = remember { AtomicBoolean(false) }
    val barcodeScanner = remember {
        val options = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        BarcodeScanning.getClient(options)
    }

    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    var isCameraReady by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() }
            runCatching { barcodeScanner.close() }
            analysisExecutor.shutdown()
        }
    }

    LaunchedEffect(boundCamera, torchEnabled) {
        val cam = boundCamera ?: return@LaunchedEffect
        if (cam.cameraInfo.hasFlashUnit()) {
            runCatching { cam.cameraControl.enableTorch(torchEnabled) }
        }
    }

    LaunchedEffect(focusTapPoint) {
        if (focusTapPoint != null) {
            kotlinx.coroutines.delay(900L)
            onFocusTap(null)
        }
    }

    LaunchedEffect(previewViewRef, useFrontCamera, lifecycleOwner) {
        val previewView = previewViewRef ?: return@LaunchedEffect
        isCameraReady = false
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            runCatching {
                val cameraProvider = future.get()
                val selector = if (useFrontCamera) {
                    if (cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    } else {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    }
                } else {
                    if (cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    } else {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    }
                }

                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }

                val analyzer = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                analyzer.setAnalyzer(analysisExecutor) { imageProxy ->
                    val mediaImage = imageProxy.image
                    if (mediaImage == null || hasEmittedScan.get()) {
                        imageProxy.close()
                        return@setAnalyzer
                    }
                    val inputImage = InputImage.fromMediaImage(
                        mediaImage,
                        imageProxy.imageInfo.rotationDegrees
                    )
                    barcodeScanner.process(inputImage)
                        .addOnSuccessListener { barcodes ->
                            val raw = barcodes.firstNotNullOfOrNull { it.rawValue?.trim()?.takeIf(String::isNotEmpty) }
                            if (raw != null && hasEmittedScan.compareAndSet(false, true)) {
                                ContextCompat.getMainExecutor(context).execute {
                                    latestOnQrDetected(raw)
                                }
                            }
                        }
                        .addOnCompleteListener {
                            imageProxy.close()
                        }
                }

                cameraProvider.unbindAll()
                val camera = cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    preview,
                    analyzer
                )
                boundCamera = camera
                isCameraReady = true
                latestOnCameraError(null)
            }.onFailure { err ->
                app.nexsend.bridge.NexSendDiagLog.warn("CameraQrScanner", "Camera initialization failed", err)
                latestOnCameraError(err.message ?: "Unable to open device camera.")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(276.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(s.darkCard)
            .pointerInput(boundCamera, previewViewRef) {
                detectTapGestures { offset ->
                    val pv = previewViewRef ?: return@detectTapGestures
                    val cam = boundCamera ?: return@detectTapGestures
                    onFocusTap(offset)
                    runCatching {
                        val point = pv.meteringPointFactory.createPoint(offset.x, offset.y)
                        val action = FocusMeteringAction.Builder(point)
                            .setAutoCancelDuration(3, TimeUnit.SECONDS)
                            .build()
                        cam.cameraControl.startFocusAndMetering(action)
                    }
                }
            }
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PreviewView(ctx).apply {
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                    previewViewRef = this
                }
            },
            update = { pv ->
                if (previewViewRef !== pv) {
                    previewViewRef = pv
                }
            }
        )

        SoftScannerReticleOverlay(
            detected = detectedFeedback != null,
            modifier = Modifier.fillMaxSize(),
        )

        focusTapPoint?.let { pt ->
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawCircle(
                    color = SoftPalette.Orange,
                    radius = 28.dp.toPx(),
                    center = pt,
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SoftPill(
                text = when {
                    detectedFeedback != null -> "Matched!"
                    isCameraReady -> "Live Camera"
                    else -> "Starting…"
                },
                tone = if (detectedFeedback != null) SoftPillTone.Ok else SoftPillTone.Ink,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val hasFlash = boundCamera?.cameraInfo?.hasFlashUnit() == true && !useFrontCamera
                if (hasFlash) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(if (torchEnabled) SoftPalette.Orange else Color.Black.copy(alpha = 0.55f))
                            .softPressable(onClick = onToggleTorch)
                            .semantics {
                                contentDescription = if (torchEnabled) "Turn off flashlight" else "Turn on flashlight"
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = LucideIcons.Zap,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .softPressable(onClick = onSwitchCamera)
                        .semantics { contentDescription = "Switch front or rear camera" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = LucideIcons.RotateCw,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        if (cameraError != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Camera unavailable: $cameraError\nYou can still scan a QR image from Photos or enter the 6-digit code below.",
                    style = SoftType.meta,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(
                    text = detectedFeedback ?: "Align QR code inside frame • Tap to focus",
                    style = SoftType.meta.copy(fontSize = 11.5.sp),
                    color = Color.White,
                )
            }
        }
    }
}

@Composable
private fun SoftScannerReticleOverlay(
    detected: Boolean,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalSoftMotion.current.reduced
    val scanFrac = if (reduceMotion) {
        0.5f
    } else {
        val transition = rememberInfiniteTransition(label = "qr_scan_line")
        transition.animateFloat(
            initialValue = 0.1f,
            targetValue = 0.9f,
            animationSpec = infiniteRepeatable(
                animation = tween(1700, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "qr_line_y",
        ).value
    }
    val frameColor = if (detected) SoftPalette.OnlineDot else SoftPalette.Orange

    Canvas(modifier = modifier) {
        val boxSide = (minOf(size.width, size.height) * 0.62f).coerceIn(120f, 520f)
        val left = (size.width - boxSide) / 2f
        val top = (size.height - boxSide) / 2f
        val cornerLen = boxSide * 0.17f
        val strokePx = 3.5.dp.toPx()

        val mask = Color.Black.copy(alpha = 0.34f)
        drawRect(mask, Offset.Zero, Size(size.width, top))
        drawRect(mask, Offset(0f, top + boxSide), Size(size.width, size.height - top - boxSide))
        drawRect(mask, Offset(0f, top), Size(left, boxSide))
        drawRect(mask, Offset(left + boxSide, top), Size(size.width - left - boxSide, boxSide))

        drawRoundRect(
            color = Color.White.copy(alpha = 0.22f),
            topLeft = Offset(left, top),
            size = Size(boxSide, boxSide),
            cornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx()),
            style = Stroke(width = 1.dp.toPx()),
        )

        val cap = StrokeCap.Round
        drawLine(frameColor, Offset(left, top + cornerLen), Offset(left, top), strokePx, cap)
        drawLine(frameColor, Offset(left, top), Offset(left + cornerLen, top), strokePx, cap)

        drawLine(frameColor, Offset(left + boxSide - cornerLen, top), Offset(left + boxSide, top), strokePx, cap)
        drawLine(frameColor, Offset(left + boxSide, top), Offset(left + boxSide, top + cornerLen), strokePx, cap)

        drawLine(frameColor, Offset(left, top + boxSide - cornerLen), Offset(left, top + boxSide), strokePx, cap)
        drawLine(frameColor, Offset(left, top + boxSide), Offset(left + cornerLen, top + boxSide), strokePx, cap)

        drawLine(frameColor, Offset(left + boxSide - cornerLen, top + boxSide), Offset(left + boxSide, top + boxSide), strokePx, cap)
        drawLine(frameColor, Offset(left + boxSide, top + boxSide - cornerLen), Offset(left + boxSide, top + boxSide), strokePx, cap)

        val lineY = top + boxSide * scanFrac
        drawLine(
            brush = Brush.horizontalGradient(
                listOf(Color.Transparent, frameColor, Color.Transparent),
                startX = left + 12f,
                endX = left + boxSide - 12f,
            ),
            start = Offset(left + 12f, lineY),
            end = Offset(left + boxSide - 12f, lineY),
            strokeWidth = 2.5.dp.toPx(),
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun CameraPermissionRationaleCard(
    permanentlyDenied: Boolean,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onPickFromGallery: () -> Unit,
) {
    SoftCard(
        backgroundColor = SoftPalette.Butter,
        shape = RoundedCornerShape(22.dp),
        contentPadding = PaddingValues(18.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.72f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = LucideIcons.Camera,
                    contentDescription = null,
                    tint = SoftPalette.OnPastelInk,
                    modifier = Modifier.size(24.dp),
                )
            }
            Text(
                text = "Camera Permission Needed",
                style = SoftType.sectionTitle,
                color = SoftPalette.OnPastelInk,
                textAlign = TextAlign.Center,
            )
            Text(
                text = if (permanentlyDenied) {
                    "Camera access was disabled in Android settings. Open Settings to allow QR scanning, or scan a QR photo from your gallery."
                } else {
                    "Allow camera access to scan another NexSend device's QR code for instant local pairing."
                },
                style = SoftType.meta,
                color = SoftPalette.OnPastelSub,
                textAlign = TextAlign.Center,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SoftButton(
                    label = if (permanentlyDenied) "Open Settings" else "Allow Camera",
                    onClick = if (permanentlyDenied) onOpenSettings else onRequestPermission,
                    variant = SoftButtonVariant.OnPastelInk,
                    modifier = Modifier.weight(1f),
                )
                SoftButton(
                    label = "Scan Photo",
                    onClick = onPickFromGallery,
                    variant = SoftButtonVariant.OnPastelWhite,
                    leadingIcon = LucideIcons.Image,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private suspend fun decodeQrFromUri(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    val options = BarcodeScannerOptions.Builder()
        .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
        .build()
    val scanner = BarcodeScanning.getClient(options)
    try {
        val image = InputImage.fromFilePath(context, uri)
        val task = scanner.process(image)
        val result = com.google.android.gms.tasks.Tasks.await(task, 10, TimeUnit.SECONDS)
        result.firstNotNullOfOrNull { it.rawValue?.trim()?.takeIf(String::isNotEmpty) }
    } catch (_: Throwable) {
        null
    } finally {
        runCatching { scanner.close() }
    }
}

private tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}
