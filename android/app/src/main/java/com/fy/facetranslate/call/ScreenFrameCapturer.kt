package com.fy.facetranslate.call

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.ByteArrayOutputStream

/**
 * Captures the device screen via [MediaProjection] + [VirtualDisplay] + [ImageReader] at up to 1 fps.
 * Continues capturing when the app moves to the background as long as the foreground service is alive.
 */
class ScreenFrameCapturer(
    private val context: Context,
    private val onFrameJpeg: (ByteArray) -> Unit,
    private val onStopped: () -> Unit,
) {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var projectionCallback: MediaProjection.Callback? = null

    @Volatile private var running = false
    private var lastSentAt = 0L
    private var pendingFlush = false
    private val flushRunnable = Runnable {
        pendingFlush = false
        captureLatestIfAvailable()
    }

    fun start(mediaProjection: MediaProjection) {
        stop()
        running = true
        projection = mediaProjection
        val ht = HandlerThread("screen-capture").apply { start() }
        thread = ht
        val h = Handler(ht.looper)
        handler = h

        val (width, height, density) = computeCaptureGeometry()
        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                if (!running) return
                stop()
                onStopped()
            }
        }
        projectionCallback = cb
        // Android 14+ requires registering a callback before calling createVirtualDisplay.
        mediaProjection.registerCallback(cb, h)

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({
            if (!running) return@setOnImageAvailableListener
            val elapsed = SystemClock.elapsedRealtime() - lastSentAt
            if (elapsed >= FRAME_INTERVAL_MS) {
                h.removeCallbacks(flushRunnable)
                pendingFlush = false
                captureLatestIfAvailable()
            } else if (!pendingFlush) {
                pendingFlush = true
                h.postDelayed(flushRunnable, FRAME_INTERVAL_MS - elapsed)
            }
        }, h)

        virtualDisplay = mediaProjection.createVirtualDisplay(
            "f2ft-ai-call-screen",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            h,
        )
    }

    private fun captureLatestIfAvailable() {
        val reader = imageReader ?: return
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        try {
            lastSentAt = SystemClock.elapsedRealtime()
            val plane = image.planes.firstOrNull() ?: return
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val bitmapWidth = image.width + rowPadding / pixelStride
            val raw = Bitmap.createBitmap(bitmapWidth, image.height, Bitmap.Config.ARGB_8888)
            raw.copyPixelsFromBuffer(plane.buffer)
            val cropped = if (bitmapWidth != image.width) {
                Bitmap.createBitmap(raw, 0, 0, image.width, image.height).also { raw.recycle() }
            } else {
                raw
            }
            val out = ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            cropped.recycle()
            onFrameJpeg(out.toByteArray())
        } finally {
            image.close()
        }
    }

    fun stop() {
        running = false
        handler?.removeCallbacks(flushRunnable)
        pendingFlush = false
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        projectionCallback?.let { cb -> runCatching { projection?.unregisterCallback(cb) } }
        projectionCallback = null
        runCatching { projection?.stop() }
        projection = null
        thread?.quitSafely()
        thread = null
        handler = null
    }

    private fun computeCaptureGeometry(): Triple<Int, Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val density = context.resources.displayMetrics.densityDpi
        val rawW: Int
        val rawH: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            rawW = bounds.width()
            rawH = bounds.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            rawW = dm.widthPixels
            rawH = dm.heightPixels
        }
        val longEdge = maxOf(rawW, rawH).coerceAtLeast(1)
        val scale = if (longEdge > MAX_EDGE) MAX_EDGE.toFloat() / longEdge else 1f
        val w = ((rawW * scale).toInt() and 1.inv()).coerceAtLeast(2)
        val h = ((rawH * scale).toInt() and 1.inv()).coerceAtLeast(2)
        return Triple(w, h, density)
    }

    companion object {
        private const val FRAME_INTERVAL_MS = 1_000L
        private const val MAX_EDGE = 768
        private const val JPEG_QUALITY = 70
    }
}
