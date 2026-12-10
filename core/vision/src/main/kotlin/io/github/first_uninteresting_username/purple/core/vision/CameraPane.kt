package io.github.first_uninteresting_username.purple.core.vision

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.util.Size
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlinx.coroutines.awaitCancellation

/**
 * Camera viewfinder for the sheet (PLAN.md "Sheet layout": camera on → viewfinder, front/back swap
 * inside). Bound to the window's lifecycle, so the camera stops when Purple goes to the background
 * (Android forbids background camera). Frames that pass [FrameGate] go to [onFrame] as JPEG ≤768 px.
 */
@Composable
fun CameraPane(onFrame: (ByteArray) -> Unit, modifier: Modifier = Modifier, extraControls: @Composable () -> Unit = {}) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var front by rememberSaveable { mutableStateOf(false) }
    var request by remember { mutableStateOf<SurfaceRequest?>(null) }
    val frameSink by rememberUpdatedState(onFrame)

    LaunchedEffect(front, lifecycleOwner) {
        val provider = ProcessCameraProvider.awaitInstance(context)
        val preview = Preview.Builder().build().apply { setSurfaceProvider { request = it } }
        val gate = FrameGate()
        val executor = Executors.newSingleThreadExecutor()
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                    .build(),
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
        analysis.setAnalyzer(executor) { image -> image.use { encodeIfDue(it, gate)?.let(frameSink) } }
        val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        try {
            provider.unbindAll()
            provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
            awaitCancellation()
        } finally {
            provider.unbind(preview, analysis)
            executor.shutdown()
            request = null
        }
    }

    Box(modifier) {
        request?.let { CameraXViewfinder(surfaceRequest = it, modifier = Modifier.fillMaxSize(), isPinchToZoomEnabled = true, isTapToFocusEnabled = true) }
        Box(Modifier.align(Alignment.TopEnd).padding(12.dp)) {
            FilledTonalButton(onClick = { front = !front }) { Text(if (front) "Back camera" else "Front camera") }
        }
        Box(Modifier.align(Alignment.TopStart).padding(12.dp)) { extraControls() }
    }
}

private fun encodeIfDue(image: ImageProxy, gate: FrameGate): ByteArray? {
    val bitmap = image.toBitmap()
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    if (!gate.offer(SystemClock.elapsedRealtime(), FrameGate.signature(pixels, bitmap.width, bitmap.height))) return null
    return jpeg(bitmap, image.imageInfo.rotationDegrees)
}

/** Rotated upright, longer side ≤768 px, JPEG quality 70. */
fun jpeg(bitmap: Bitmap, rotationDegrees: Int): ByteArray {
    val (w, h) = FrameGate.scaled(bitmap.width, bitmap.height)
    val m = Matrix().apply {
        postScale(w.toFloat() / bitmap.width, h.toFloat() / bitmap.height)
        postRotate(rotationDegrees.toFloat())
    }
    val out = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
    return ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray()
}
