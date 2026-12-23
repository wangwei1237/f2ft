package com.fy.facetranslate.call

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.fy.facetranslate.audio.MicRecorder
import com.fy.facetranslate.audio.PcmPlayer
import com.fy.facetranslate.data.AppSettings
import com.fy.facetranslate.live.CallLiveClient
import com.fy.facetranslate.live.CallLiveConfig
import com.fy.facetranslate.live.CallTranscribeClient
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

enum class CallConnectionState { IDLE, CONNECTING, CONNECTED, RECONNECTING, SWITCHING_MODE, ERROR }

enum class VisualMode { NONE, CAMERA, SCREEN }

/** One live transcript item shown in the in-memory captions overlay. */
data class CallCaption(
    val id: Long,
    val fromUser: Boolean,
    val text: String,
    val isInterim: Boolean = false,
)

data class CallUiState(
    val callModel: String = AppSettings.DEFAULT_CALL_MODEL,
    val active: Boolean = false,
    val connectionState: CallConnectionState = CallConnectionState.IDLE,
    val reconnectAttempt: Int = 0,
    val maxReconnectAttempts: Int = 6,
    val bufferedAudioChunks: Int = 0,
    val scenario: CallScenario = CallScenario.FREE_CHAT,
    val customPrompt: String? = null,
    val voice: String = AppSettings.DEFAULT_VOICE,
    val micEnabled: Boolean = true,
    val micAllowed: Boolean = false,
    val visualMode: VisualMode = VisualMode.NONE,
    val facingFront: Boolean = true,
    val flashAvailable: Boolean = false,
    val torchEnabled: Boolean = false,
    val cameraPreviewWidth: Int = 1920,
    val cameraPreviewHeight: Int = 1080,
    val cameraSensorOrientation: Int = 0,
    val cameraInterrupted: Boolean = false,
    val showCaptions: Boolean = false,
    val captions: List<CallCaption> = emptyList(),
    val aiSpeaking: Boolean = false,
    val userAudioLevel: Float = 0f,
    val aiAudioLevel: Float = 0f,
    val proactiveVideoActive: Boolean = false,
    val notice: String? = null,
    val errorDetail: String? = null,
) {
    val effectivePrompt: String get() = customPrompt?.takeIf { it.isNotBlank() } ?: scenario.systemPrompt
}

/**
 * Application-scoped coordinator for the Gemini 4 Live AI Call feature.
 *
 * Provides resilient background operation, automatic session-resumption reconnection with
 * exponential backoff, instant network-recovery reconnection, and an in-memory audio buffer
 * (up to 30 s + 1.5 s sudden-disconnect lookback) so user speech is never lost during reconnects.
 */
@SuppressLint("StaticFieldLeak")
object CallManager : CallLiveClient.Listener {

    var ui by mutableStateOf(CallUiState())
        private set

    private lateinit var app: Application
    private val main = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val player = PcmPlayer()
    private val mic = MicRecorder(::onMicChunk)
    private var audioManager: AudioManager? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var ignoreInitialNetworkAvailable = false
    private var focusRequest: AudioFocusRequest? = null

    private var client: CallLiveClient? = null
    private var transcribeClient: CallTranscribeClient? = null
    private var cameraCapturer: CameraFrameCapturer? = null
    private var screenCapturer: ScreenFrameCapturer? = null
    private var previewTexture: SurfaceTexture? = null
    private var uiInBackground = false

    private var apiKey: String = ""
    private var transcribeModel: String = AppSettings.DEFAULT_TRANSCRIBE_MODEL
    private var playerGen = 0
    private var nextCaptionId = 1L
    private var activeUserCaptionId: Long? = null
    private var activeAiCaptionId: Long? = null
    private var liveUserTextReceived = false
    private var suppressCurrentAiTurn = false
    private val transcribeFinalBuf = StringBuilder()
    private var transcribeInterimText = ""

    // Reconnection & session resumption state (main thread)
    private var resumptionHandle: String? = null
    private var sessionResumptionSupported = true
    private var clientWasReady = false
    private var reconnectAttempts = 0
    private var lastErrorFatal = false
    private var pendingGoAwayReconnect = false

    private val handshakeTimeoutRunnable = Runnable {
        if (!ui.active) return@Runnable
        val stalled = client ?: return@Runnable
        if (stalled.state == CallLiveClient.State.CONNECTING) {
            client = null
            stalled.close()
            handleRecoverableDisconnect("连接握手超时", prependLookback = true)
        }
    }

    private val reconnectRunnable = Runnable {
        if (!ui.active) return@Runnable
        connectLive(
            proactiveVideo = ui.visualMode != VisualMode.NONE,
            switchingMode = false,
            keepResumptionHandle = true,
            isAutoReconnect = true,
        )
    }

    // Cross-connection in-memory audio buffers (guarded by audioBufferLock; cleared on endCall)
    private val audioBufferLock = Any()
    private val pendingAudioBuffer = ArrayDeque<ByteArray>()
    private val recentAudioRing = ArrayDeque<Pair<ByteArray, Float>>()

    private var onCallEndedCallback: (() -> Unit)? = null

    fun init(application: Application) {
        if (::app.isInitialized) return
        app = application
        audioManager = application.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        connectivityManager = application.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }

    fun setOnCallEnded(callback: (() -> Unit)?) {
        onCallEndedCallback = callback
    }

    fun startCall(
        apiKey: String,
        defaultVoice: String,
        transcribeModelId: String,
        callModel: String,
        micAllowed: Boolean,
    ) {
        this.apiKey = apiKey.trim()
        this.transcribeModel = transcribeModelId.trim().ifEmpty { AppSettings.DEFAULT_TRANSCRIBE_MODEL }
        if (ui.active) {
            updateMicPermission(micAllowed)
            return
        }
        nextCaptionId = 1L
        resetCaptionCursors()
        clearAudioBuffers()
        resumptionHandle = null
        reconnectAttempts = 0
        lastErrorFatal = false
        pendingGoAwayReconnect = false

        val startMicOn = micAllowed
        ui = CallUiState(
            active = true,
            callModel = callModel,
            connectionState = CallConnectionState.CONNECTING,
            maxReconnectAttempts = RECONNECT_DELAYS_MS.size,
            scenario = ui.scenario,
            voice = defaultVoice.ifBlank { AppSettings.DEFAULT_VOICE },
            micEnabled = startMicOn,
            micAllowed = micAllowed,
            visualMode = VisualMode.NONE,
            facingFront = true,
            flashAvailable = false,
            torchEnabled = false,
            showCaptions = false,
            captions = emptyList(),
            proactiveVideoActive = false,
            notice = if (!micAllowed) "未授予麦克风权限，当前已静音" else null,
        )
        requestAudioFocus()
        registerNetworkCallback()
        syncForegroundService()
        connectLive(
            proactiveVideo = false,
            switchingMode = false,
            keepResumptionHandle = false,
            isAutoReconnect = false,
        )
        if (startMicOn) startMicCapture()
    }

    fun updateMicPermission(allowed: Boolean) {
        if (!ui.active) {
            ui = ui.copy(micAllowed = allowed)
            return
        }
        val wasAllowed = ui.micAllowed
        ui = ui.copy(micAllowed = allowed)
        if (!wasAllowed && allowed && !ui.micEnabled) {
            setMicEnabled(true)
        }
    }

    fun toggleMic(): Boolean {
        if (!ui.active) return false
        if (!ui.micAllowed && !ui.micEnabled) return false
        setMicEnabled(!ui.micEnabled)
        return true
    }

    fun setMicEnabled(enabled: Boolean) {
        if (!ui.active) return
        if (enabled && !hasPermission(Manifest.permission.RECORD_AUDIO)) {
            ui = ui.copy(micAllowed = false, micEnabled = false, notice = "需要麦克风权限才能发言")
            return
        }
        ui = ui.copy(micEnabled = enabled, micAllowed = hasPermission(Manifest.permission.RECORD_AUDIO), notice = null)
        if (enabled) {
            if (ui.showCaptions) ensureTranscribeClient()
            startMicCapture()
        } else {
            mic.stop()
            synchronized(audioBufferLock) { recentAudioRing.clear() }
            ui = ui.copy(userAudioLevel = 0f)
            client?.sendAudioStreamEnd()
            transcribeClient?.sendAudioStreamEnd()
        }
        syncForegroundService()
    }

    fun enableCamera() {
        if (!ui.active) return
        if (!hasPermission(Manifest.permission.CAMERA)) {
            ui = ui.copy(notice = "需要摄像头权限")
            return
        }
        val hadProactive = ui.proactiveVideoActive
        stopScreenCaptureInternal()

        ui = ui.copy(
            visualMode = VisualMode.CAMERA,
            cameraInterrupted = false,
            torchEnabled = false,
            notice = null,
            errorDetail = null,
        )
        syncForegroundService()

        val capturer = cameraCapturer ?: CameraFrameCapturer(
            context = app,
            onFrameJpeg = ::onVideoFrame,
            onPreviewInfo = { w, h, orientation, front, flashOk ->
                main.post {
                    ui = ui.copy(
                        cameraPreviewWidth = w,
                        cameraPreviewHeight = h,
                        cameraSensorOrientation = orientation,
                        facingFront = front,
                        flashAvailable = flashOk,
                        torchEnabled = if (flashOk && !front) ui.torchEnabled else false,
                    )
                }
            },
            onCameraReady = {
                main.post {
                    if (ui.active && ui.visualMode == VisualMode.CAMERA) {
                        ui = ui.copy(cameraInterrupted = false, notice = null)
                        syncForegroundService()
                    }
                }
            },
            onCameraLost = { reason ->
                main.post {
                    if (ui.active && ui.visualMode == VisualMode.CAMERA) {
                        ui = ui.copy(cameraInterrupted = true, notice = reason)
                        syncForegroundService()
                    }
                }
            },
        ).also { cameraCapturer = it }

        capturer.start(ui.facingFront)
        if (!uiInBackground) {
            previewTexture?.let { capturer.setPreviewSurfaceTexture(it) }
        }

        if (!hadProactive) {
            reconnectAttempts = 0
            connectLive(
                proactiveVideo = true,
                switchingMode = true,
                keepResumptionHandle = false,
                isAutoReconnect = false,
            )
        }
    }

    fun disableCamera() {
        if (!ui.active || ui.visualMode != VisualMode.CAMERA) return
        stopCameraCaptureInternal()
        ui = ui.copy(
            visualMode = VisualMode.NONE,
            cameraInterrupted = false,
            flashAvailable = false,
            torchEnabled = false,
            notice = null,
        )
        syncForegroundService()
        if (ui.proactiveVideoActive) {
            reconnectAttempts = 0
            connectLive(
                proactiveVideo = false,
                switchingMode = true,
                keepResumptionHandle = false,
                isAutoReconnect = false,
            )
        }
    }

    fun switchCameraFacing() {
        if (!ui.active || ui.visualMode != VisualMode.CAMERA) return
        val nextFront = !ui.facingFront
        ui = ui.copy(
            facingFront = nextFront,
            torchEnabled = if (nextFront) false else ui.torchEnabled,
            cameraInterrupted = false,
            notice = null,
        )
        cameraCapturer?.switchCamera(nextFront)
    }

    fun toggleTorch() {
        if (!ui.active || ui.visualMode != VisualMode.CAMERA || ui.facingFront || !ui.flashAvailable) return
        val next = !ui.torchEnabled
        ui = ui.copy(torchEnabled = next)
        cameraCapturer?.setTorchEnabled(next)
    }

    /** Called by UI when TextureView's SurfaceTexture becomes available or destroyed. */
    fun attachCameraPreviewTexture(texture: SurfaceTexture?) {
        previewTexture = texture
        if (ui.active && ui.visualMode == VisualMode.CAMERA && !uiInBackground) {
            cameraCapturer?.setPreviewSurfaceTexture(texture)
            if (texture != null && ui.cameraInterrupted) {
                ui = ui.copy(cameraInterrupted = false, notice = null)
                cameraCapturer?.resumeIfLost()
                syncForegroundService()
            }
        }
    }

    fun onAppBackgrounded() {
        uiInBackground = true
        if (ui.active && ui.visualMode == VisualMode.CAMERA) {
            cameraCapturer?.setPreviewSurfaceTexture(null)
        }
    }

    fun onAppForegrounded() {
        uiInBackground = false
        if (!ui.active) return
        if (ui.visualMode == VisualMode.CAMERA) {
            previewTexture?.let { cameraCapturer?.setPreviewSurfaceTexture(it) }
            if (ui.cameraInterrupted) {
                ui = ui.copy(cameraInterrupted = false, notice = null)
                cameraCapturer?.resumeIfLost()
                syncForegroundService()
            }
        }
    }

    /** Called by MainActivity after MediaProjection consent is granted. */
    fun startScreenShareWithConsent(resultCode: Int, resultData: Intent) {
        if (!ui.active) return
        stopCameraCaptureInternal()
        ui = ui.copy(
            visualMode = VisualMode.SCREEN,
            cameraInterrupted = false,
            flashAvailable = false,
            torchEnabled = false,
            notice = "正在开启屏幕共享…",
        )
        CallForegroundService.startScreenCapture(
            context = app,
            resultCode = resultCode,
            resultData = resultData,
            fgsTypes = computeFgsTypes(includeMediaProjection = true),
            statusText = buildNotificationText(),
        )
    }

    /** Invoked by [CallForegroundService] immediately after promoting FGS with MEDIA_PROJECTION type. */
    fun onMediaProjectionReady(projection: MediaProjection) {
        main.post {
            if (!ui.active) {
                runCatching { projection.stop() }
                return@post
            }
            val hadProactive = ui.proactiveVideoActive
            stopScreenCaptureInternal()
            val capturer = ScreenFrameCapturer(
                context = app,
                onFrameJpeg = ::onVideoFrame,
                onStopped = {
                    main.post {
                        if (ui.active && ui.visualMode == VisualMode.SCREEN) {
                            disableScreenShare()
                        }
                    }
                },
            )
            screenCapturer = capturer
            capturer.start(projection)
            ui = ui.copy(visualMode = VisualMode.SCREEN, notice = null, errorDetail = null)
            syncForegroundService()
            if (!hadProactive) {
                reconnectAttempts = 0
                connectLive(
                    proactiveVideo = true,
                    switchingMode = true,
                    keepResumptionHandle = false,
                    isAutoReconnect = false,
                )
            }
        }
    }

    fun onScreenShareFailed(message: String) {
        main.post {
            if (!ui.active) return@post
            stopScreenCaptureInternal()
            ui = ui.copy(visualMode = VisualMode.NONE, notice = message)
            syncForegroundService()
        }
    }

    fun disableScreenShare() {
        if (!ui.active || ui.visualMode != VisualMode.SCREEN) return
        stopScreenCaptureInternal()
        ui = ui.copy(visualMode = VisualMode.NONE, notice = null)
        syncForegroundService()
        if (ui.proactiveVideoActive) {
            reconnectAttempts = 0
            connectLive(
                proactiveVideo = false,
                switchingMode = true,
                keepResumptionHandle = false,
                isAutoReconnect = false,
            )
        }
    }

    fun selectScenario(scenario: CallScenario) {
        val changed = ui.scenario != scenario || ui.customPrompt != null
        ui = ui.copy(scenario = scenario, customPrompt = null, notice = null)
        if (ui.active && changed) {
            reconnectAttempts = 0
            connectLive(
                proactiveVideo = ui.visualMode != VisualMode.NONE,
                switchingMode = false,
                keepResumptionHandle = false,
                isAutoReconnect = false,
            )
            syncForegroundService()
        }
    }

    fun updateCustomPrompt(prompt: String) {
        val trimmed = prompt.trim()
        val effectiveOverride = if (trimmed.isBlank() || trimmed == ui.scenario.systemPrompt) null else trimmed
        if (effectiveOverride == ui.customPrompt) return
        ui = ui.copy(customPrompt = effectiveOverride, notice = "已应用当前会话提示词")
        if (ui.active) {
            reconnectAttempts = 0
            connectLive(
                proactiveVideo = ui.visualMode != VisualMode.NONE,
                switchingMode = false,
                keepResumptionHandle = false,
                isAutoReconnect = false,
            )
        }
    }

    fun selectVoice(voice: String) {
        val clean = voice.trim()
        if (clean.isEmpty() || clean == ui.voice) return
        ui = ui.copy(voice = clean, notice = null)
        if (ui.active) {
            reconnectAttempts = 0
            connectLive(
                proactiveVideo = ui.visualMode != VisualMode.NONE,
                switchingMode = false,
                keepResumptionHandle = false,
                isAutoReconnect = false,
            )
        }
    }

    fun toggleCaptions() {
        val next = !ui.showCaptions
        ui = ui.copy(showCaptions = next)
        if (next && ui.active) {
            ensureTranscribeClient()
        } else {
            closeTranscribeClient()
        }
    }

    /** Manually interrupts AI speech playback and drops remaining chunks of the current AI turn. */
    fun interruptAi() {
        if (!ui.active || !ui.aiSpeaking) return
        suppressCurrentAiTurn = true
        activeAiCaptionId = null
        stopPlayback()
    }

    /** User-triggered immediate reconnect (also resets retry budget). */
    fun reconnect() {
        if (!ui.active) return
        cancelTimers()
        reconnectAttempts = 0
        lastErrorFatal = false
        ui = ui.copy(errorDetail = null, notice = null, reconnectAttempt = 0)
        connectLive(
            proactiveVideo = ui.visualMode != VisualMode.NONE,
            switchingMode = false,
            keepResumptionHandle = true,
            isAutoReconnect = false,
        )
        if (ui.showCaptions) ensureTranscribeClient()
    }

    fun endCall() {
        main.post {
            if (!ui.active && client == null) return@post
            cancelTimers()
            unregisterNetworkCallback()
            mic.stop()
            stopPlayback()
            stopCameraCaptureInternal()
            stopScreenCaptureInternal()
            closeTranscribeClient()
            client?.close()
            client = null
            abandonAudioFocus()
            CallForegroundService.stop(app)

            clearAudioBuffers()
            resetCaptionCursors()
            resumptionHandle = null
            reconnectAttempts = 0
            lastErrorFatal = false
            pendingGoAwayReconnect = false

            val keptScenario = ui.scenario
            val keptVoice = ui.voice
            val keptMicAllowed = ui.micAllowed
            ui = CallUiState(
                active = false,
                connectionState = CallConnectionState.IDLE,
                scenario = keptScenario,
                voice = keptVoice,
                micAllowed = keptMicAllowed,
                captions = emptyList(),
            )
            onCallEndedCallback?.invoke()
        }
    }

    // ---------------------------------------------------------------- Live & Transcribe connections

    private fun connectLive(
        proactiveVideo: Boolean,
        switchingMode: Boolean,
        keepResumptionHandle: Boolean,
        isAutoReconnect: Boolean,
    ) {
        if (switchingMode && ui.callModel == AppSettings.DUPLEX_MODEL) {
            // Interactions accepts JPEGs on the existing audio socket; no setup change is needed.
            ui = ui.copy(proactiveVideoActive = proactiveVideo)
            return
        }
        cancelTimers()
        client?.close(detach = keepResumptionHandle)
        client = null
        stopPlayback()
        if (!isAutoReconnect) {
            resetCaptionCursors()
        }
        if (!keepResumptionHandle) {
            resumptionHandle = null
        }
        clientWasReady = false
        pendingGoAwayReconnect = false

        val liveConfig = CallLiveConfig(
            apiKey = apiKey,
            model = ui.callModel,
            voice = ui.voice,
            systemPrompt = ui.effectivePrompt,
            proactiveVideo = proactiveVideo,
            enableSessionResumption = sessionResumptionSupported,
            resumptionHandle = if (sessionResumptionSupported && keepResumptionHandle) resumptionHandle else null,
        )
        val nextState = when {
            switchingMode -> CallConnectionState.SWITCHING_MODE
            isAutoReconnect -> CallConnectionState.RECONNECTING
            else -> CallConnectionState.CONNECTING
        }
        ui = ui.copy(
            connectionState = nextState,
            proactiveVideoActive = proactiveVideo,
            errorDetail = null,
            reconnectAttempt = if (isAutoReconnect) reconnectAttempts.coerceAtLeast(1) else 0,
        )
        val newClient = CallLiveClient(http, liveConfig, this)
        client = newClient
        main.postDelayed(handshakeTimeoutRunnable, HANDSHAKE_TIMEOUT_MS)
        newClient.connect()

        if (ui.showCaptions) {
            ensureTranscribeClient()
        }
    }

    private fun scheduleAutoReconnect(reason: String?) {
        if (!ui.active) return
        if (reconnectAttempts >= RECONNECT_DELAYS_MS.size) {
            ui = ui.copy(
                connectionState = CallConnectionState.ERROR,
                errorDetail = reason ?: "连接已断开",
                reconnectAttempt = reconnectAttempts,
            )
            syncForegroundService()
            return
        }
        val delayMs = RECONNECT_DELAYS_MS[reconnectAttempts]
        reconnectAttempts++
        ui = ui.copy(
            connectionState = CallConnectionState.RECONNECTING,
            reconnectAttempt = reconnectAttempts,
            errorDetail = null,
            notice = null,
        )
        syncForegroundService()
        main.removeCallbacks(reconnectRunnable)
        main.postDelayed(reconnectRunnable, delayMs)
    }

    private fun handleRecoverableDisconnect(reason: String?, prependLookback: Boolean) {
        if (!ui.active) return
        if (prependLookback && ui.micEnabled && !ui.aiSpeaking) {
            prependRecentSpeechLookback()
        }
        scheduleAutoReconnect(reason)
    }

    private fun ensureTranscribeClient() {
        if (!ui.active || !ui.showCaptions || apiKey.isBlank()) return
        if (transcribeClient?.state?.let { it != CallTranscribeClient.State.CLOSED } == true) return
        val tc = CallTranscribeClient(http, apiKey, transcribeModel, transcribeListener)
        transcribeClient = tc
        tc.connect()
    }

    private fun closeTranscribeClient() {
        transcribeClient?.close()
        transcribeClient = null
        transcribeFinalBuf.clear()
        transcribeInterimText = ""
    }

    private val transcribeListener = object : CallTranscribeClient.Listener {
        override fun onInterimTranscript(client: CallTranscribeClient, text: String) {
            main.post {
                if (transcribeClient !== client || !ui.active || !ui.showCaptions || liveUserTextReceived || ui.aiSpeaking) {
                    return@post
                }
                suppressCurrentAiTurn = false
                activeAiCaptionId = null
                transcribeInterimText = text
                val combined = (transcribeFinalBuf.toString() + transcribeInterimText).trim()
                if (combined.isNotEmpty()) {
                    upsertActiveUserCaption(combined, isInterim = true)
                }
            }
        }

        override fun onFinalTranscript(client: CallTranscribeClient, text: String) {
            main.post {
                if (transcribeClient !== client || !ui.active || !ui.showCaptions || liveUserTextReceived || ui.aiSpeaking) {
                    return@post
                }
                suppressCurrentAiTurn = false
                activeAiCaptionId = null
                transcribeFinalBuf.append(text)
                transcribeInterimText = ""
                val combined = transcribeFinalBuf.toString().trim()
                if (combined.isNotEmpty()) {
                    upsertActiveUserCaption(combined, isInterim = false)
                }
            }
        }

        override fun onClosed(client: CallTranscribeClient) {
            main.post {
                if (transcribeClient === client) transcribeClient = null
            }
        }
    }

    private fun startMicCapture() {
        if (!mic.start()) {
            ui = ui.copy(micEnabled = false, micAllowed = false, notice = "麦克风启动失败")
        }
    }

    /** Microphone thread. Preserves audio in [pendingAudioBuffer] whenever the Live socket is not READY. */
    private fun onMicChunk(pcm: ByteArray) {
        if (!ui.active || !ui.micEnabled) return
        val level = computeRmsLevel(pcm)
        var bufferedCount = 0

        synchronized(audioBufferLock) {
            if (recentAudioRing.size >= RECENT_RING_CHUNKS) recentAudioRing.removeFirst()
            recentAudioRing.addLast(pcm to level)

            val live = client
            val sent = if (live != null && live.state == CallLiveClient.State.READY && pendingAudioBuffer.isEmpty()) {
                live.sendAudio(pcm)
            } else {
                false
            }
            if (!sent) {
                enqueuePendingAudioLocked(pcm)
            }
            bufferedCount = pendingAudioBuffer.size
        }

        if (ui.showCaptions && !ui.aiSpeaking) {
            val tc = transcribeClient
            if (tc != null && tc.state != CallTranscribeClient.State.CLOSED) {
                tc.sendAudio(pcm)
            }
        }

        main.post {
            if (ui.active && ui.micEnabled) {
                ui = ui.copy(userAudioLevel = level, bufferedAudioChunks = bufferedCount)
            }
        }
    }

    private fun onVideoFrame(jpeg: ByteArray) {
        if (!ui.active || ui.visualMode == VisualMode.NONE) return
        // Video frames are dropped naturally when disconnected or queue-congested; audio stays priority 1.
        client?.sendVideoFrame(jpeg)
    }

    // ---------------------------------------------------------------- CallLiveClient.Listener

    override fun onReady(client: CallLiveClient) {
        main.post {
            if (this.client !== client || !ui.active) return@post
            cancelTimers()
            clientWasReady = true
            reconnectAttempts = 0
            lastErrorFatal = false
            ui = ui.copy(
                connectionState = CallConnectionState.CONNECTED,
                reconnectAttempt = 0,
                errorDetail = null,
            )
            flushPendingAudioTo(client)
            if (ui.showCaptions) ensureTranscribeClient()
            syncForegroundService()
        }
    }

    override fun onSessionResumptionUpdate(client: CallLiveClient, handle: String) {
        main.post {
            if (this.client !== client || !ui.active) return@post
            resumptionHandle = handle
        }
    }

    override fun onGoAway(client: CallLiveClient, timeLeft: String?) {
        main.post {
            if (this.client !== client || !ui.active) return@post
            if (!ui.aiSpeaking) {
                // Proactively hand off to a fresh socket with the saved resumption handle before hard close.
                reconnectAttempts = 0
                connectLive(
                    proactiveVideo = ui.visualMode != VisualMode.NONE,
                    switchingMode = false,
                    keepResumptionHandle = true,
                    isAutoReconnect = true,
                )
            } else {
                pendingGoAwayReconnect = true
            }
        }
    }

    override fun onInputTranscript(client: CallLiveClient, text: String) {
        main.post {
            if (this.client !== client || !ui.active) return@post
            suppressCurrentAiTurn = false
            activeAiCaptionId = null
            if (!liveUserTextReceived) {
                liveUserTextReceived = true
                transcribeFinalBuf.clear()
                transcribeInterimText = ""
                upsertActiveUserCaption(text.trimStart(), isInterim = false)
            } else {
                val id = activeUserCaptionId
                if (id != null) {
                    updateCaption(id) { it.copy(text = it.text + text, isInterim = false) }
                } else {
                    upsertActiveUserCaption(text.trimStart(), isInterim = false)
                }
            }
        }
    }

    override fun onOutputTranscript(client: CallLiveClient, text: String) {
        main.post {
            if (this.client !== client || !ui.active || suppressCurrentAiTurn) return@post
            finishActiveUserTurn()
            val currentId = activeAiCaptionId
            if (currentId == null) {
                val id = nextCaptionId++
                activeAiCaptionId = id
                appendCaption(CallCaption(id, fromUser = false, text = text.trimStart(), isInterim = false))
            } else {
                updateCaption(currentId) { it.copy(text = it.text + text) }
            }
        }
    }

    override fun onAudio(client: CallLiveClient, pcm: ByteArray) {
        val level = computeRmsLevel(pcm)
        // Duplex continuously emits PCM, including silence. Do not queue silence as a
        // speaking turn: doing so suppresses the independent microphone transcriber.
        val duplex = client.config.model == AppSettings.DUPLEX_MODEL
        if (duplex && level < 0.003f) {
            main.post {
                if (this.client !== client || !ui.active) return@post
                suppressCurrentAiTurn = false
                if (ui.aiSpeaking) {
                    ui = ui.copy(aiSpeaking = false, aiAudioLevel = 0f)
                    triggerPendingGoAwayIfNeeded()
                }
            }
            return
        }
        main.post {
            if (this.client !== client || !ui.active || suppressCurrentAiTurn) return@post
            if (!ui.aiSpeaking) {
                finishActiveUserTurn()
                transcribeClient?.sendAudioStreamEnd()
            }
            if (playerGen == 0) {
                playerGen = player.begin(lowLatency = duplex)
            }
            player.write(playerGen, pcm)
            ui = ui.copy(aiSpeaking = true, aiAudioLevel = level)
        }
    }

    override fun onInterrupted(client: CallLiveClient) {
        main.post {
            if (this.client !== client || !ui.active) return@post
            suppressCurrentAiTurn = false
            activeAiCaptionId = null
            stopPlayback()
            if (ui.showCaptions) ensureTranscribeClient()
        }
    }

    override fun onTurnComplete(client: CallLiveClient) {
        main.post {
            if (this.client !== client || !ui.active) return@post
            suppressCurrentAiTurn = false
            finishActiveUserTurn()
            activeAiCaptionId = null
            if (ui.showCaptions) ensureTranscribeClient()
            val finishedGen = playerGen
            playerGen = 0
            if (finishedGen == 0) {
                ui = ui.copy(aiSpeaking = false, aiAudioLevel = 0f)
                triggerPendingGoAwayIfNeeded()
            } else {
                player.finish(finishedGen) {
                    main.post {
                        if (playerGen == 0) {
                            ui = ui.copy(aiSpeaking = false, aiAudioLevel = 0f)
                            triggerPendingGoAwayIfNeeded()
                        }
                    }
                }
            }
        }
    }

    override fun onClosed(client: CallLiveClient, error: String?, closeCode: Int?, httpCode: Int?) {
        main.post {
            if (this.client !== client || !ui.active) return@post
            main.removeCallbacks(handshakeTimeoutRunnable)
            this.client = null
            stopPlayback()

            // Retrying the same credentials or an explicitly incompatible API cannot succeed.
            val incompatibleApi = closeCode == 1007 &&
                error?.contains("only supports Interactions API", ignoreCase = true) == true
            if (incompatibleApi || (client.config.model == AppSettings.DUPLEX_MODEL && httpCode == 400 && client.config.resumptionHandle == null) || isFatalError(error, httpCode)) {
                lastErrorFatal = true
                ui = ui.copy(
                    connectionState = CallConnectionState.ERROR,
                    errorDetail = error ?: "API Key 无效或无权限",
                )
                syncForegroundService()
                return@post
            }

            // 2. If server rejects sessionResumption field itself, disable it and reconnect cleanly.
            if (!clientWasReady && closeCode == 1007 && error?.contains("sessionResumption", ignoreCase = true) == true) {
                sessionResumptionSupported = false
                resumptionHandle = null
                connectLive(
                    proactiveVideo = ui.visualMode != VisualMode.NONE,
                    switchingMode = false,
                    keepResumptionHandle = false,
                    isAutoReconnect = true,
                )
                return@post
            }

            // 3. If a cached resumption handle was rejected/expired before setupComplete, fall back to a fresh session immediately.
            if (!clientWasReady && client.config.resumptionHandle != null) {
                resumptionHandle = null
                connectLive(
                    proactiveVideo = ui.visualMode != VisualMode.NONE,
                    switchingMode = false,
                    keepResumptionHandle = false,
                    isAutoReconnect = true,
                )
                return@post
            }

            // 4. Recoverable network/server disconnect: preserve recent speech and auto-reconnect.
            handleRecoverableDisconnect(error, prependLookback = clientWasReady)
        }
    }

    // ---------------------------------------------------------------- audio buffer & network helpers

    private fun enqueuePendingAudioLocked(pcm: ByteArray) {
        if (pendingAudioBuffer.size >= MAX_PENDING_AUDIO_CHUNKS) {
            pendingAudioBuffer.removeFirst()
        }
        pendingAudioBuffer.addLast(pcm)
    }

    /**
     * Prepends the last ~1.5 s of captured speech when an unexpected disconnect happens mid-utterance,
     * recovering words that may have been sitting in the broken TCP send buffer.
     */
    private fun prependRecentSpeechLookback() {
        val bufferedCount = synchronized(audioBufferLock) {
            val hasSpeech = recentAudioRing.any { it.second >= VOICE_ACTIVITY_THRESHOLD }
            if (hasSpeech && recentAudioRing.isNotEmpty()) {
                val snapshot = recentAudioRing.map { it.first }
                recentAudioRing.clear()
                for (i in snapshot.indices.reversed()) {
                    if (pendingAudioBuffer.size < MAX_PENDING_AUDIO_CHUNKS) {
                        pendingAudioBuffer.addFirst(snapshot[i])
                    }
                }
            }
            pendingAudioBuffer.size
        }
        ui = ui.copy(bufferedAudioChunks = bufferedCount)
    }

    /** Drains all buffered audio chunks in exact chronological order once a new socket reaches READY. */
    private fun flushPendingAudioTo(liveClient: CallLiveClient) {
        val toFlush = synchronized(audioBufferLock) {
            if (pendingAudioBuffer.isEmpty()) return
            val list = pendingAudioBuffer.toList()
            pendingAudioBuffer.clear()
            list
        }
        var sentCount = 0
        val tc = if (ui.showCaptions && !ui.aiSpeaking) transcribeClient else null
        for (chunk in toFlush) {
            if (liveClient.sendAudio(chunk)) {
                sentCount++
                tc?.sendAudio(chunk)
            } else {
                // Socket failed mid-flush: return unsent tail to front of buffer for the next reconnect.
                synchronized(audioBufferLock) {
                    val remaining = toFlush.subList(sentCount, toFlush.size)
                    for (i in remaining.indices.reversed()) {
                        if (pendingAudioBuffer.size < MAX_PENDING_AUDIO_CHUNKS) {
                            pendingAudioBuffer.addFirst(remaining[i])
                        }
                    }
                }
                break
            }
        }
        val remainingCount = synchronized(audioBufferLock) { pendingAudioBuffer.size }
        ui = ui.copy(bufferedAudioChunks = remainingCount)
    }

    private fun clearAudioBuffers() {
        synchronized(audioBufferLock) {
            pendingAudioBuffer.clear()
            recentAudioRing.clear()
        }
    }

    private fun registerNetworkCallback() {
        val cm = connectivityManager ?: return
        unregisterNetworkCallback()
        ignoreInitialNetworkAvailable = true
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.post {
                    if (ignoreInitialNetworkAvailable) {
                        ignoreInitialNetworkAvailable = false
                        return@post
                    }
                    if (!ui.active || lastErrorFatal) return@post
                    if (ui.connectionState == CallConnectionState.RECONNECTING ||
                        ui.connectionState == CallConnectionState.ERROR
                    ) {
                        cancelTimers()
                        reconnectAttempts = 0
                        connectLive(
                            proactiveVideo = ui.visualMode != VisualMode.NONE,
                            switchingMode = false,
                            keepResumptionHandle = true,
                            isAutoReconnect = true,
                        )
                    }
                }
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, cb)
            networkCallback = cb
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
    }

    private fun triggerPendingGoAwayIfNeeded() {
        if (!pendingGoAwayReconnect || !ui.active) return
        pendingGoAwayReconnect = false
        reconnectAttempts = 0
        connectLive(
            proactiveVideo = ui.visualMode != VisualMode.NONE,
            switchingMode = false,
            keepResumptionHandle = true,
            isAutoReconnect = true,
        )
    }

    private fun isFatalError(error: String?, httpCode: Int?): Boolean {
        if (httpCode == 401 || httpCode == 403) return true
        val msg = error.orEmpty()
        return msg.contains("API key not valid", ignoreCase = true) ||
            msg.contains("API_KEY_INVALID", ignoreCase = true)
    }

    private fun cancelTimers() {
        main.removeCallbacks(handshakeTimeoutRunnable)
        main.removeCallbacks(reconnectRunnable)
    }

    // ---------------------------------------------------------------- caption & system helpers

    private fun upsertActiveUserCaption(text: String, isInterim: Boolean) {
        val currentId = activeUserCaptionId
        if (currentId == null) {
            val id = nextCaptionId++
            activeUserCaptionId = id
            appendCaption(CallCaption(id, fromUser = true, text = text, isInterim = isInterim))
        } else {
            updateCaption(currentId) { it.copy(text = text, isInterim = isInterim) }
        }
    }

    private fun finishActiveUserTurn() {
        activeUserCaptionId?.let { id ->
            updateCaption(id) { it.copy(isInterim = false) }
        }
        activeUserCaptionId = null
        liveUserTextReceived = false
        transcribeFinalBuf.clear()
        transcribeInterimText = ""
    }

    private fun resetCaptionCursors() {
        activeUserCaptionId = null
        activeAiCaptionId = null
        liveUserTextReceived = false
        suppressCurrentAiTurn = false
        transcribeFinalBuf.clear()
        transcribeInterimText = ""
    }

    private fun stopPlayback() {
        playerGen = 0
        player.stop()
        if (ui.aiSpeaking || ui.aiAudioLevel > 0f) {
            ui = ui.copy(aiSpeaking = false, aiAudioLevel = 0f)
        }
    }

    private fun stopCameraCaptureInternal() {
        cameraCapturer?.stop()
        cameraCapturer = null
    }

    private fun stopScreenCaptureInternal() {
        screenCapturer?.stop()
        screenCapturer = null
    }

    private fun appendCaption(item: CallCaption) {
        val next = (ui.captions + item).takeLast(MAX_CAPTIONS)
        ui = ui.copy(captions = next)
    }

    private fun updateCaption(id: Long, change: (CallCaption) -> CallCaption) {
        ui = ui.copy(captions = ui.captions.map { if (it.id == id) change(it) else it })
    }

    private fun syncForegroundService() {
        if (!ui.active) {
            CallForegroundService.stop(app)
            return
        }
        val types = computeFgsTypes(includeMediaProjection = ui.visualMode == VisualMode.SCREEN)
        CallForegroundService.sync(app, types, buildNotificationText())
    }

    private fun computeFgsTypes(includeMediaProjection: Boolean): Int {
        var mask = 0
        if (hasPermission(Manifest.permission.RECORD_AUDIO)) {
            mask = mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        if (ui.visualMode == VisualMode.CAMERA && hasPermission(Manifest.permission.CAMERA)) {
            mask = mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        if (includeMediaProjection) {
            mask = mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }
        return mask
    }

    private fun buildNotificationText(): String {
        if (ui.connectionState == CallConnectionState.RECONNECTING) {
            return "${ui.scenario.title} · 正在自动重连…"
        }
        val mode = when (ui.visualMode) {
            VisualMode.CAMERA -> if (ui.cameraInterrupted) "摄像头待恢复" else "摄像头已开启"
            VisualMode.SCREEN -> "正在共享屏幕"
            VisualMode.NONE -> if (ui.micEnabled) "语音通话中" else "已静音"
        }
        return "${ui.scenario.title} · $mode"
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED

    private fun requestAudioFocus() {
        val am = audioManager ?: return
        if (focusRequest != null) return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener({ _ -> }, main)
            .build()
        focusRequest = req
        am.requestAudioFocus(req)
    }

    private fun abandonAudioFocus() {
        focusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    private fun computeRmsLevel(pcm: ByteArray): Float {
        if (pcm.size < 2) return 0f
        var sum = 0.0
        val samples = pcm.size / 2
        var i = 0
        while (i + 1 < pcm.size) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toDouble()
            sum += sample * sample
            i += 2
        }
        val rms = sqrt(sum / samples)
        return (rms / 6000.0).toFloat().coerceIn(0f, 1f)
    }

    private const val MAX_CAPTIONS = 40
    private const val HANDSHAKE_TIMEOUT_MS = 12_000L
    private const val MAX_PENDING_AUDIO_CHUNKS = 300 // 30 s @ 100 ms per chunk
    private const val RECENT_RING_CHUNKS = 15        // 1.5 s lookback on sudden disconnect
    private const val VOICE_ACTIVITY_THRESHOLD = 0.035f
    private val RECONNECT_DELAYS_MS = longArrayOf(800L, 1_500L, 3_000L, 5_000L, 8_000L, 8_000L)
}
