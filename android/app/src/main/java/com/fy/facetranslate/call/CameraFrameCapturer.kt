package com.fy.facetranslate.call

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * Captures frames from front/back camera using Android's native Camera2 API.
 *
 * Decouples the high-resolution [SurfaceTexture] preview stream (up to 1920 px long edge for both
 * front and back lenses) from the lightweight [ImageReader] AI upload stream (scaled up to 768 px
 * JPEG @ 70% quality, 1 fps) to minimize uplink bandwidth and improve connection stability.
 */
class CameraFrameCapturer(
    private val context: Context,
    private val onFrameJpeg: (ByteArray) -> Unit,
    private val onPreviewInfo: (width: Int, height: Int, sensorOrientation: Int, isFront: Boolean, flashAvailable: Boolean) -> Unit,
    private val onCameraReady: () -> Unit,
    private val onCameraLost: (reason: String) -> Unit,
) {
    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val lock = Any()

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null

    private var previewTexture: SurfaceTexture? = null
    private var previewSurface: Surface? = null
    private var activeTargets: List<Surface> = emptyList()

    private var previewSize: Size = Size(1920, 1080)
    private var preferredAfMode: Int? = null

    @Volatile private var started = false
    @Volatile private var facingFront = true
    @Volatile private var sensorOrientation = 0
    @Volatile private var flashAvailable = false
    @Volatile private var torchEnabled = false
    @Volatile private var lastSentAt = 0L
    @Volatile private var sessionGen = 0

    fun start(front: Boolean) {
        synchronized(lock) {
            facingFront = front
            if (front) torchEnabled = false
            if (started) {
                handler?.post { reopenLocked() }
                return
            }
            started = true
            val ht = HandlerThread("camera-capture").apply { start() }
            thread = ht
            val h = Handler(ht.looper)
            handler = h
            h.post { openCameraInternal() }
        }
    }

    fun switchCamera(front: Boolean) {
        synchronized(lock) {
            if (facingFront == front && cameraDevice != null) return
            facingFront = front
            if (front) torchEnabled = false
            if (!started) return
            handler?.post { reopenLocked() }
        }
    }

    fun setTorchEnabled(enabled: Boolean) {
        synchronized(lock) {
            val target = enabled && flashAvailable && !facingFront
            if (torchEnabled == target) return
            torchEnabled = target
            if (!started) return
            handler?.post { updateRepeatingRequestInternal() }
        }
    }

    /** Attaches or detaches the TextureView SurfaceTexture without interrupting background capture. */
    fun setPreviewSurfaceTexture(texture: SurfaceTexture?) {
        synchronized(lock) {
            if (previewTexture === texture) return
            previewTexture = texture
            if (!started) return
            handler?.post {
                val dev = cameraDevice
                if (dev != null) {
                    createSessionInternal(dev)
                } else {
                    openCameraInternal()
                }
            }
        }
    }

    fun resumeIfLost() {
        synchronized(lock) {
            if (!started || cameraDevice != null) return
            handler?.post { openCameraInternal() }
        }
    }

    fun stop() {
        val ht: HandlerThread?
        synchronized(lock) {
            started = false
            torchEnabled = false
            previewTexture = null
            ht = thread
            val h = handler
            thread = null
            handler = null
            h?.post {
                closeCameraInternal()
                ht?.quitSafely()
            } ?: ht?.quitSafely()
        }
    }

    // Camera handler only. Opening is asynchronous; preview attachment and resume
    // may both arrive before onOpened. Only the latest request owns the device.
    private var openGeneration = 0
    private var opening = false

    private fun reopenLocked() {
        closeCameraInternal()
        if (started) openCameraInternal()
    }

    @SuppressLint("MissingPermission")
    private fun openCameraInternal() {
        if (!started || opening || cameraDevice != null) return
        val cameraId = selectCameraId(facingFront)
        if (cameraId == null) {
            onCameraLost("未找到可用摄像头")
            return
        }
        val chars = runCatching { manager.getCameraCharacteristics(cameraId) }.getOrNull() ?: run {
            onCameraLost("无法读取摄像头参数")
            return
        }
        val isFront = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        facingFront = isFront
        sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        flashAvailable = !isFront && (chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true)
        if (!flashAvailable) torchEnabled = false

        val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        preferredAfMode = when {
            afModes?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true ->
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            afModes?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) == true ->
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            else -> null
        }

        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val displayAspect = computeDisplayLongToShortAspect()
        val surfaceSizes = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        previewSize = choosePreviewSize(surfaceSizes, displayAspect)

        val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        val previewAspect = maxOf(previewSize.width, previewSize.height).toFloat() /
            minOf(previewSize.width, previewSize.height).coerceAtLeast(1)
        val captureSize = chooseCaptureSize(yuvSizes, previewAspect)

        onPreviewInfo(previewSize.width, previewSize.height, sensorOrientation, isFront, flashAvailable)

        imageReader?.close()
        imageReader = ImageReader.newInstance(captureSize.width, captureSize.height, ImageFormat.YUV_420_888, 2).apply {
            setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastSentAt >= FRAME_INTERVAL_MS) {
                        lastSentAt = now
                        encodeUprightJpeg(image, sensorOrientation, isFront)?.let(onFrameJpeg)
                    }
                } finally {
                    image.close()
                }
            }, handler)
        }

        val generation = ++openGeneration
        opening = true
        try {
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (!started || generation != openGeneration) {
                        camera.close()
                        return
                    }
                    opening = false
                    cameraDevice = camera
                    createSessionInternal(camera)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (generation != openGeneration) return
                    opening = false
                    if (cameraDevice === camera) cameraDevice = null
                    captureSession = null
                    if (started) onCameraLost("摄像头已被系统暂停，切回前台后将自动恢复")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (generation != openGeneration) return
                    opening = false
                    if (cameraDevice === camera) cameraDevice = null
                    captureSession = null
                    if (started) onCameraLost("摄像头异常（错误码 $error）")
                }
            }, handler)
        } catch (e: SecurityException) {
            opening = false
            onCameraLost("缺少摄像头权限")
        } catch (e: Exception) {
            opening = false
            onCameraLost("打开摄像头失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun createSessionInternal(device: CameraDevice) {
        val readerSurface = imageReader?.surface ?: return
        val gen = ++sessionGen
        runCatching { captureSession?.close() }
        captureSession = null
        releasePreviewSurface()

        val targets = mutableListOf(readerSurface)
        val st = synchronized(lock) { previewTexture }
        var createdPreview: Surface? = null
        if (st != null) {
            runCatching {
                st.setDefaultBufferSize(previewSize.width, previewSize.height)
                Surface(st)
            }.getOrNull()?.takeIf { it.isValid }?.let { s ->
                createdPreview = s
                previewSurface = s
                targets += s
            }
        }
        activeTargets = targets.toList()

        val stateCallback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                if (!started || cameraDevice !== device || gen != sessionGen) {
                    runCatching { session.close() }
                    return
                }
                captureSession = session
                if (applyRepeatingRequest(device, session, targets)) {
                    onCameraReady()
                } else if (createdPreview != null && gen == sessionGen) {
                    synchronized(lock) { previewTexture = null }
                    createSessionInternal(device)
                }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                if (!started || cameraDevice !== device || gen != sessionGen) return
                if (createdPreview != null) {
                    // Retry with a lower preview resolution if high-res dual stream was rejected by HAL.
                    synchronized(lock) { previewTexture = null }
                    createSessionInternal(device)
                } else {
                    onCameraLost("摄像头采集会话配置失败")
                }
            }
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val outputs = targets.map { OutputConfiguration(it) }
                val h = handler ?: return
                val config = SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    outputs,
                    { cmd -> h.post(cmd) },
                    stateCallback,
                )
                device.createCaptureSession(config)
            } else {
                @Suppress("DEPRECATION")
                device.createCaptureSession(targets, stateCallback, handler)
            }
        } catch (_: Exception) {
            if (createdPreview != null) {
                synchronized(lock) { previewTexture = null }
                createSessionInternal(device)
            }
        }
    }

    private fun updateRepeatingRequestInternal() {
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val targets = activeTargets.filter { it.isValid }
        if (targets.isEmpty()) return
        applyRepeatingRequest(device, session, targets)
    }

    private fun applyRepeatingRequest(
        device: CameraDevice,
        session: CameraCaptureSession,
        targets: List<Surface>,
    ): Boolean {
        return try {
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            targets.forEach { builder.addTarget(it) }
            preferredAfMode?.let { builder.set(CaptureRequest.CONTROL_AF_MODE, it) }
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            if (flashAvailable) {
                builder.set(
                    CaptureRequest.FLASH_MODE,
                    if (torchEnabled) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF,
                )
            }
            session.setRepeatingRequest(builder.build(), null, handler)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun closeCameraInternal() {
        ++openGeneration
        opening = false
        runCatching { captureSession?.stopRepeating() }
        runCatching { captureSession?.close() }
        captureSession = null
        activeTargets = emptyList()
        releasePreviewSurface()
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
    }

    private fun releasePreviewSurface() {
        runCatching { previewSurface?.release() }
        previewSurface = null
    }

    private fun selectCameraId(preferFront: Boolean): String? {
        val ids = runCatching { manager.cameraIdList }.getOrNull() ?: return null
        val desired = if (preferFront) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        return ids.firstOrNull { id ->
            runCatching { manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == desired }
                .getOrDefault(false)
        } ?: ids.firstOrNull()
    }

    private fun computeDisplayLongToShortAspect(): Float {
        val dm = context.resources.displayMetrics
        val longSide = maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        val shortSide = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        return longSide.toFloat() / shortSide.toFloat()
    }

    /** Picks a sharp HD/FHD preview size (long edge <= 1920 px) best matching display proportions. */
    private fun choosePreviewSize(sizes: List<Size>, displayAspect: Float): Size {
        if (sizes.isEmpty()) return Size(1920, 1080)
        val hdCandidates = sizes.filter {
            maxOf(it.width, it.height) <= MAX_PREVIEW_EDGE && minOf(it.width, it.height) >= 720
        }
        val pool = hdCandidates.ifEmpty {
            sizes.filter { maxOf(it.width, it.height) <= MAX_PREVIEW_EDGE }.ifEmpty { sizes }
        }
        return pool.maxByOrNull { s ->
            val longEdge = maxOf(s.width, s.height).toFloat()
            val shortEdge = minOf(s.width, s.height).coerceAtLeast(1).toFloat()
            val aspect = longEdge / shortEdge
            val aspectPenalty = abs(aspect - displayAspect)
            val pixelScore = (s.width.toLong() * s.height.toLong()).toDouble() / 2_073_600.0
            pixelScore - aspectPenalty * 1.4
        } ?: Size(1920, 1080)
    }

    /** Picks a lightweight AI-upload YUV capture size (long edge <= 960 px) matching preview aspect ratio. */
    private fun chooseCaptureSize(sizes: List<Size>, previewAspect: Float): Size {
        if (sizes.isEmpty()) return Size(640, 480)
        val candidates = sizes.filter {
            maxOf(it.width, it.height) in 480..MAX_YUV_EDGE && minOf(it.width, it.height) >= 360
        }
        val pool = candidates.ifEmpty {
            sizes.filter { maxOf(it.width, it.height) <= MAX_YUV_EDGE }.ifEmpty { sizes }
        }
        return pool.minByOrNull { s ->
            val longEdge = maxOf(s.width, s.height).toFloat()
            val shortEdge = minOf(s.width, s.height).coerceAtLeast(1).toFloat()
            val aspectDiff = abs(longEdge / shortEdge - previewAspect)
            val targetDist = abs(longEdge - MAX_CAPTURE_EDGE) / 1000f
            aspectDiff * 2.5f + targetDist
        } ?: Size(640, 480)
    }

    private fun encodeUprightJpeg(image: Image, rotationDegrees: Int, mirrorHorizontal: Boolean): ByteArray? {
        val nv21 = yuv420ToNv21(image) ?: return null
        val rawOut = ByteArrayOutputStream()
        val yuv = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        if (!yuv.compressToJpeg(Rect(0, 0, image.width, image.height), 88, rawOut)) return null
        val rawBytes = rawOut.toByteArray()
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return rawBytes

        val longEdge = maxOf(decoded.width, decoded.height)
        val scale = if (longEdge > MAX_CAPTURE_EDGE) MAX_CAPTURE_EDGE.toFloat() / longEdge else 1f
        val matrix = Matrix().apply {
            if (rotationDegrees != 0) postRotate(rotationDegrees.toFloat())
            if (mirrorHorizontal) postScale(-1f, 1f)
            if (scale < 1f) postScale(scale, scale)
        }
        val transformed = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (transformed !== decoded) decoded.recycle()
        val out = ByteArrayOutputStream()
        transformed.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        transformed.recycle()
        return out.toByteArray()
    }

    private fun yuv420ToNv21(image: Image): ByteArray? {
        if (image.planes.size < 3) return null
        val w = image.width
        val h = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixelStride = vPlane.pixelStride

        val out = ByteArray(w * h * 3 / 2)
        var pos = 0
        if (yPixelStride == 1 && yRowStride == w) {
            yBuf.position(0)
            yBuf.get(out, 0, w * h)
            pos = w * h
        } else {
            for (row in 0 until h) {
                val rowStart = row * yRowStride
                for (col in 0 until w) {
                    out[pos++] = yBuf.get(rowStart + col * yPixelStride)
                }
            }
        }

        val halfH = h / 2
        val halfW = w / 2
        for (row in 0 until halfH) {
            val vRow = row * vRowStride
            val uRow = row * uRowStride
            for (col in 0 until halfW) {
                out[pos++] = vBuf.get(vRow + col * vPixelStride)
                out[pos++] = uBuf.get(uRow + col * uPixelStride)
            }
        }
        return out
    }

    companion object {
        private const val FRAME_INTERVAL_MS = 1_000L
        private const val MAX_PREVIEW_EDGE = 1920
        private const val MAX_YUV_EDGE = 960
        private const val MAX_CAPTURE_EDGE = 768
        private const val JPEG_QUALITY = 70
    }
}
