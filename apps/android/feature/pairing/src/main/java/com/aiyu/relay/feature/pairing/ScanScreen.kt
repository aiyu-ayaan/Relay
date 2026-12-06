package com.aiyu.relay.feature.pairing

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import androidx.compose.ui.res.stringResource
import com.aiyu.relay.core.data.PairOffer
import com.aiyu.relay.core.data.parsePairUri
import com.aiyu.relay.core.designsystem.component.ShapeIcon
import com.aiyu.relay.core.designsystem.theme.Dimens
import com.aiyu.relay.core.strings.R as S

/** QR scanner (CameraX + ML Kit, from Switchboard's ScanScreen). Only `relay://pair` codes are accepted. */
@Composable
internal fun ScanScreen(onBack: () -> Unit, onCode: () -> Unit, onFound: (PairOffer) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    var wrong by remember { mutableStateOf(false) }
    var cameraFailed by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme

    Box(modifier.fillMaxSize().background(Color.Black)) {
        if (granted && !cameraFailed) {
            Camera(onFailed = { cameraFailed = true }, onCode = { raw ->
                val offer = parsePairUri(raw)
                if (offer != null) onFound(offer) else wrong = true
                offer != null
            })
            Viewfinder()
        } else {
            Column(Modifier.fillMaxSize().background(cs.surface).padding(Dimens.xxl), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                ShapeIcon(Icons.Rounded.PhotoCamera, size = 120.dp)
                Spacer(Modifier.height(Dimens.xl))
                Text(stringResource(S.string.pair_camera_needed), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
                if (!granted) {
                    Spacer(Modifier.height(Dimens.xl))
                    Button(onClick = { ask.launch(Manifest.permission.CAMERA) }) { Text(stringResource(S.string.pair_camera_allow)) }
                }
            }
        }
        Row(Modifier.statusBarsPadding().padding(Dimens.md)) {
            val backDesc = stringResource(S.string.action_back)
            FilledTonalIconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = backDesc }) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
            }
        }
        Surface(
            shape = MaterialTheme.shapes.extraLargeIncreased,
            color = cs.surfaceContainerHigh,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(Dimens.lg).fillMaxWidth(),
        ) {
            Column(Modifier.padding(Dimens.xl), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    stringResource(if (wrong) S.string.pair_scan_not_relay else S.string.pair_scan_title),
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                Text(stringResource(S.string.pair_scan_hint), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
                Spacer(Modifier.height(Dimens.lg))
                FilledTonalButton(onClick = onCode) {
                    Icon(Icons.Rounded.Keyboard, null)
                    Spacer(Modifier.width(Dimens.sm))
                    Text(stringResource(S.string.pair_enter))
                }
            }
        }
    }
}
/** Dimmed screen with a clear rounded window and a sweeping line. */
@Composable
private fun Viewfinder() {
    val accent = MaterialTheme.colorScheme.primary
    val t = rememberInfiniteTransition(label = "scan")
    val sweep by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1800), RepeatMode.Reverse), label = "sweep")
    Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
        val side = size.minDimension * 0.7f
        val tl = Offset((size.width - side) / 2, (size.height - side) / 2.4f)
        val r = CornerRadius(48.dp.toPx())
        drawRect(Color.Black.copy(alpha = 0.55f))
        drawRoundRect(Color.Transparent, tl, Size(side, side), r, blendMode = BlendMode.Clear)
        drawRoundRect(accent, tl, Size(side, side), r, style = Stroke(6.dp.toPx()))
        val y = tl.y + 24.dp.toPx() + (side - 48.dp.toPx()) * sweep
        drawLine(accent.copy(alpha = 0.9f), Offset(tl.x + 28.dp.toPx(), y), Offset(tl.x + side - 28.dp.toPx(), y), strokeWidth = 4.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
    }
}

/** CameraX preview plus ML Kit; [onCode] returns true to stop scanning. */
@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
@Composable
private fun Camera(onFailed: () -> Unit, onCode: (String) -> Boolean) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val scanner = remember { BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()) }
    var done by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            scanner.close()
            executor.shutdown()
        }
    }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { c ->
            val view = PreviewView(c).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
            val future = ProcessCameraProvider.getInstance(c)
            future.addListener({
                val provider = try { future.get() } catch (_: Exception) { onFailed(); return@addListener }
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis.setAnalyzer(executor) { proxy ->
                    val img = proxy.image
                    if (img == null || done) {
                        proxy.close()
                        return@setAnalyzer
                    }
                    scanner.process(InputImage.fromMediaImage(img, proxy.imageInfo.rotationDegrees))
                        .addOnSuccessListener { codes ->
                            val raw = codes.firstNotNullOfOrNull { it.rawValue }
                            if (raw != null && !done) {
                                ContextCompat.getMainExecutor(ctx).execute { if (!done && onCode(raw)) done = true }
                            }
                        }
                        .addOnCompleteListener { proxy.close() }
                }
                // Emulators, tablets and Chromebooks may have no back camera.
                val lens = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA).firstOrNull { provider.hasCamera(it) }
                if (lens == null) { onFailed(); return@addListener }
                try {
                    provider.unbindAll()
                    provider.bindToLifecycle(owner, lens, preview, analysis)
                } catch (_: Exception) { onFailed() }
            }, ContextCompat.getMainExecutor(c))
            view
        },
    )
}
