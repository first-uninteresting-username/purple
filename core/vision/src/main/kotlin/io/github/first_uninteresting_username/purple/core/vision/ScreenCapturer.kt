package io.github.first_uninteresting_username.purple.core.vision

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock

/**
 * Continuous screen sharing (PLAN.md "Modes"): mirrors the screen into a small virtual display
 * (longer side ≤768 px) and hands frames that pass [FrameGate] to [onFrame] as JPEG. [onStopped]
 * fires when the system or the user ends the projection.
 */
class ScreenCapturer(
    private val projection: MediaProjection,
    private val screenWidth: Int,
    private val screenHeight: Int,
    private val densityDpi: Int,
    private val onFrame: (ByteArray) -> Unit,
    private val onStopped: () -> Unit,
) {
    private val thread = HandlerThread("purple-screen").apply { start() }
    private val handler = Handler(thread.looper)
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private val gate = FrameGate()
    @Volatile private var stopped = false

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() = stop()
    }

    fun start() {
        val (w, h) = FrameGate.scaled(screenWidth, screenHeight)
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = r
        projection.registerCallback(callback, handler)
        display = projection.createVirtualDisplay("purple-screen", w, h, densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler)
        r.setOnImageAvailableListener({ ir ->
            val image = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val plane = image.planes[0]
                val rowPixels = plane.rowStride / plane.pixelStride
                val padded = Bitmap.createBitmap(rowPixels, image.height, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(plane.buffer)
                val bitmap = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                if (gate.offer(SystemClock.elapsedRealtime(), FrameGate.signature(pixels, bitmap.width, bitmap.height))) {
                    onFrame(jpeg(bitmap, 0))
                }
            } finally {
                image.close()
            }
        }, handler)
    }

    fun stop() {
        if (stopped) return
        stopped = true
        display?.release()
        reader?.close()
        runCatching { projection.unregisterCallback(callback) }
        runCatching { projection.stop() }
        thread.quitSafely()
        onStopped()
    }
}
