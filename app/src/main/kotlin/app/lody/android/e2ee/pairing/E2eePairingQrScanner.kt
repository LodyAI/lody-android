package app.lody.android.e2ee.pairing

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.lody.android.R
import app.lody.android.designsystem.LodyFormNotice
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyNoticeTone
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodyRoundGlassButton
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal enum class QrScannerAvailability {
    NeedsPermission,
    PermissionDenied,
    Active,
    Unavailable,
}

internal enum class QrScanPurpose {
    Pairing,
    SafetyNumber;

    fun codeFrom(decoded: String?): String? = when (this) {
        Pairing -> E2eePairingLinks.parseQrOrManualInput(decoded)?.code
        // Keep the entire ledger payload for the comparison sheet and Rust.
        SafetyNumber -> decoded?.takeIf { it.isNotBlank() }
    }
}

@Composable
internal fun E2eeQrScannerView(
    purpose: QrScanPurpose,
    enabled: Boolean,
    onCodeScanned: (String) -> Unit,
    onFallbackToManual: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val colors = LodyTheme.colors

    val hasCameraFeature = remember(context) {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    }
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionDenied by remember { mutableStateOf(false) }
    var cameraFailed by remember { mutableStateOf(false) }
    var torchOn by remember { mutableStateOf(false) }
    var activeCamera by remember { mutableStateOf<Camera?>(null) }

    val latestOnCode by rememberUpdatedState(onCodeScanned)
    val latestOnManual by rememberUpdatedState(onFallbackToManual)

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
        if (!granted) {
            permissionDenied = true
            latestOnManual()
        }
    }

    LaunchedEffect(hasCameraFeature, hasPermission) {
        if (hasCameraFeature && !hasPermission && !permissionDenied) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val availability = when {
        !hasCameraFeature || cameraFailed -> QrScannerAvailability.Unavailable
        hasPermission -> QrScannerAvailability.Active
        permissionDenied -> QrScannerAvailability.PermissionDenied
        else -> QrScannerAvailability.NeedsPermission
    }

    val pairing = purpose == QrScanPurpose.Pairing
    // The comparison sheet already has a manual entry action while requesting permission.
    if (!pairing && availability != QrScannerAvailability.Active) {
        if (availability == QrScannerAvailability.Unavailable) {
            LaunchedEffect(Unit) { latestOnManual() }
        }
        return
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when (availability) {
            QrScannerAvailability.Active -> {
                val previewView = remember(context) {
                    PreviewView(context).apply {
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                    }
                }
                val consumed = remember { AtomicBoolean(false) }

                LaunchedEffect(enabled) {
                    if (enabled) consumed.set(false)
                }

                DisposableEffect(lifecycleOwner, previewView, enabled, purpose) {
                    if (!enabled) {
                        return@DisposableEffect onDispose {}
                    }
                    val disposed = AtomicBoolean(false)
                    val analyzerExecutor = Executors.newSingleThreadExecutor()
                    val providerFuture = ProcessCameraProvider.getInstance(context)
                    var boundProvider: ProcessCameraProvider? = null
                    var boundPreview: Preview? = null
                    var boundAnalysis: ImageAnalysis? = null
                    val mainExecutor = ContextCompat.getMainExecutor(context)

                    providerFuture.addListener(
                        {
                            if (disposed.get()) return@addListener
                            try {
                                val provider = providerFuture.get()
                                if (disposed.get()) return@addListener
                                val preview = Preview.Builder().build().also {
                                    it.surfaceProvider = previewView.surfaceProvider
                                }
                                val analysis = ImageAnalysis.Builder()
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .build()
                                    .also { imageAnalysis ->
                                        imageAnalysis.setAnalyzer(analyzerExecutor) { image ->
                                            try {
                                                if (!disposed.get() && enabled && !consumed.get()) {
                                                    val decoded = decodeImageProxyQr(image)
                                                    val parsed = purpose.codeFrom(decoded)
                                                    if (parsed != null && consumed.compareAndSet(false, true)) {
                                                        mainExecutor.execute {
                                                            if (!disposed.get()) {
                                                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                                latestOnCode(parsed)
                                                            }
                                                        }
                                                    }
                                                }
                                            } finally {
                                                image.close()
                                            }
                                        }
                                    }
                                provider.unbindAll()
                                if (disposed.get()) {
                                    runCatching { analysis.clearAnalyzer() }
                                    runCatching { preview.surfaceProvider = null }
                                    return@addListener
                                }
                                val camera = provider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    preview,
                                    analysis,
                                )
                                if (disposed.get()) {
                                    runCatching { camera.cameraControl.enableTorch(false) }
                                    runCatching { analysis.clearAnalyzer() }
                                    runCatching { preview.surfaceProvider = null }
                                    runCatching { provider.unbind(preview, analysis) }
                                    return@addListener
                                }
                                boundProvider = provider
                                boundPreview = preview
                                boundAnalysis = analysis
                                activeCamera = camera
                            } catch (_: Exception) {
                                if (!disposed.get()) {
                                    cameraFailed = true
                                }
                            }
                        },
                        mainExecutor,
                    )

                    onDispose {
                        disposed.set(true)
                        val cam = activeCamera
                        activeCamera = null
                        torchOn = false
                        runCatching { cam?.cameraControl?.enableTorch(false) }
                        runCatching { boundAnalysis?.clearAnalyzer() }
                        runCatching { boundPreview?.surfaceProvider = null }
                        val p = boundPreview
                        val a = boundAnalysis
                        runCatching {
                            if (p != null && a != null) {
                                boundProvider?.unbind(p, a)
                            } else {
                                boundProvider?.unbindAll()
                            }
                        }
                        runCatching { providerFuture.cancel(false) }
                        boundProvider = null
                        boundPreview = null
                        boundAnalysis = null
                        analyzerExecutor.shutdown()
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(LodyRadius.xl))
                        .background(Color.Black)
                        .testTag("e2ee-pairing-camera-preview"),
                ) {
                    AndroidView(
                        factory = { previewView },
                        modifier = Modifier.fillMaxSize(),
                    )
                    // Subtle viewfinder reticle frame
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxSize(0.68f)
                            .border(
                                width = LodyStroke.focus,
                                color = colors.accentDefault.copy(alpha = 0.85f),
                                shape = RoundedCornerShape(LodyRadius.lg),
                            ),
                    )
                    if (activeCamera?.cameraInfo?.hasFlashUnit() == true) {
                        LodyRoundGlassButton(
                            icon = if (torchOn) LodyIcons.Sun else LodyIcons.Moon,
                            contentDescription = stringResource(R.string.e2ee_pairing_toggle_torch),
                            onClick = {
                                val next = !torchOn
                                torchOn = next
                                activeCamera?.cameraControl?.enableTorch(next)
                            },
                            fillAlpha = LodyOpacity.glassControlFill,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(LodySpacing.md),
                        )
                    }
                }

                Text(
                    text = stringResource(if (pairing) R.string.e2ee_pairing_scan_hint else R.string.e2ee_scan_qr_action),
                    style = LodyTheme.typography.footnote,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }

            QrScannerAvailability.NeedsPermission -> {
                LodyFormNotice(
                    lines = listOf(stringResource(R.string.e2ee_pairing_camera_permission_prompt)),
                    tone = LodyNoticeTone.Warning,
                )
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.e2ee_pairing_allow_camera),
                    onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    modifier = Modifier.fillMaxWidth(),
                )
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.e2ee_pairing_enter_manually),
                    onClick = onFallbackToManual,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            QrScannerAvailability.PermissionDenied, QrScannerAvailability.Unavailable -> {
                val msg = if (availability == QrScannerAvailability.PermissionDenied) {
                    stringResource(R.string.e2ee_pairing_camera_denied_fallback)
                } else {
                    stringResource(R.string.e2ee_pairing_camera_unavailable_fallback)
                }
                LodyFormNotice(
                    lines = listOf(msg),
                    tone = LodyNoticeTone.Warning,
                    modifier = Modifier.testTag("e2ee-pairing-camera-fallback"),
                )
                if (availability == QrScannerAvailability.PermissionDenied) {
                    LodyGlassCapsuleButton(
                        text = stringResource(R.string.e2ee_pairing_retry_camera),
                        onClick = {
                            permissionDenied = false
                            permissionLauncher.launch(Manifest.permission.CAMERA)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.e2ee_pairing_enter_manually),
                    onClick = onFallbackToManual,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private fun decodeImageProxyQr(image: ImageProxy): String? {
    val plane = image.planes.firstOrNull() ?: return null
    val width = image.width
    val height = image.height
    if (width <= 0 || height <= 0) return null
    val buffer = plane.buffer
    buffer.rewind()
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val luminance = ByteArray(width * height)
    if (pixelStride == 1 && rowStride == width) {
        buffer.get(luminance, 0, minOf(luminance.size, buffer.remaining()))
    } else {
        val rowBytes = ByteArray(rowStride)
        for (row in 0 until height) {
            val remaining = buffer.remaining()
            if (remaining <= 0) break
            val toRead = minOf(rowStride, remaining)
            buffer.get(rowBytes, 0, toRead)
            val rowOffset = row * width
            if (pixelStride == 1) {
                System.arraycopy(rowBytes, 0, luminance, rowOffset, minOf(width, toRead))
            } else {
                for (col in 0 until width) {
                    val srcIdx = col * pixelStride
                    if (srcIdx >= toRead) break
                    luminance[rowOffset + col] = rowBytes[srcIdx]
                }
            }
        }
    }
    return QrCodeMatrix.decodeFromLuminance(luminance, width, height)
}
