package com.fy.facetranslate.live

import android.util.Base64
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.fy.facetranslate.data.AppSettings
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject

data class CallLiveConfig(
    val apiKey: String,
    val model: String,
    val voice: String,
    val systemPrompt: String,
    val proactiveVideo: Boolean,
    val enableSessionResumption: Boolean = true,
    val resumptionHandle: String? = null,
)

/**
 * Full-duplex multimodal Gemini Live session for the AI Call feature.
 *
 * Supports session resumption (`sessionResumption` / `sessionResumptionUpdate`), server `goAway`
 * notices, backpressure-protected video frame streaming, and structured close reporting.
 * Audio buffering across reconnects is owned by CallManager so no speech is lost if a socket fails.
 */
class CallLiveClient(
    private val http: OkHttpClient,
    val config: CallLiveConfig,
    private val listener: Listener,
) {
    interface Listener {
        fun onReady(client: CallLiveClient)
        fun onSessionResumptionUpdate(client: CallLiveClient, handle: String) = Unit
        fun onGoAway(client: CallLiveClient, timeLeft: String?) = Unit
        fun onInputTranscript(client: CallLiveClient, text: String)
        fun onOutputTranscript(client: CallLiveClient, text: String)
        fun onAudio(client: CallLiveClient, pcm: ByteArray)
        fun onInterrupted(client: CallLiveClient)
        fun onTurnComplete(client: CallLiveClient)
        fun onClosed(client: CallLiveClient, error: String?, closeCode: Int?, httpCode: Int?)
    }

    enum class State { CONNECTING, READY, CLOSED }

    @Volatile var state = State.CONNECTING
        private set

    @Volatile private var socket: WebSocket? = null
    private val lock = Any()
    private val duplex = config.model == AppSettings.DUPLEX_MODEL
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var lastAudioAt = 0L
    private val silence = ByteArray(3200) // 100 ms, 16 kHz PCM16 mono
    private val keepAlive = object : Runnable {
        override fun run() {
            if (state != State.READY) return
            if (SystemClock.elapsedRealtime() - lastAudioAt >= 100) sendAudio(silence)
            main.postDelayed(this, 100)
        }
    }
    private val transcriptSources = mutableMapOf<String, String>()

    fun connect() {
        val request = Request.Builder()
            .url(if (duplex) "wss://generativelanguage.googleapis.com/v1beta/interactions/live" else ENDPOINT)
            .header("x-goog-api-key", config.apiKey)
            .build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send((if (duplex) interactionSetup() else setupMessage()).toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                val detail = if (code == 1000 && reason.isBlank()) null else "($code) ${reason.ifBlank { "connection closed" }}"
                markClosed(detail, closeCode = code, httpCode = null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                val detail = if (code == 1000 && reason.isBlank()) null else "($code) ${reason.ifBlank { "connection closed" }}"
                markClosed(detail, closeCode = code, httpCode = null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val detail = response?.let { "HTTP ${it.code} ${it.message}" } ?: t.message ?: t.javaClass.simpleName
                markClosed(detail, closeCode = null, httpCode = response?.code)
            }
        })
    }

    fun close(detach: Boolean = false) {
        synchronized(lock) {
            state = State.CLOSED
            val ws = socket
            socket = null
            main.removeCallbacks(keepAlive)
            if (duplex) ws?.send(JSONObject().put("event_type",
                if (detach) "interaction.disconnect" else "interaction.cancel").toString())
            ws?.close(1000, null)
        }
    }

    /** Sends one 16 kHz PCM chunk if READY; returns false when the caller should retain it in buffer. */
    fun sendAudio(pcm: ByteArray): Boolean {
        val ws = synchronized(lock) {
            if (state != State.READY) return false
            socket ?: return false
        }
        val data = Base64.encodeToString(pcm, Base64.NO_WRAP)
        if (duplex) {
            lastAudioAt = SystemClock.elapsedRealtime()
            return ws.send(JSONObject().put("event_type", "input.audio.append").put("data", data).toString())
        }
        val msg = JSONObject().put(
            "realtimeInput",
            JSONObject().put("audio", JSONObject().put("data", data).put("mimeType", "audio/pcm;rate=16000")),
        )
        return ws.send(msg.toString())
    }

    fun sendAudioStreamEnd() {
        if (duplex) return // Keep streaming synthetic silence when the microphone is off.
        val ws = synchronized(lock) {
            if (state != State.READY) return
            socket ?: return
        }
        ws.send(JSONObject().put("realtimeInput", JSONObject().put("audioStreamEnd", true)).toString())
    }

    /**
     * Sends a JPEG frame only when READY and the WebSocket send queue is below [MAX_VIDEO_QUEUE_BYTES],
     * ensuring video frames never starve or break the voice channel on weak networks.
     */
    fun sendVideoFrame(jpeg: ByteArray): Boolean {
        val ws = synchronized(lock) {
            if (state != State.READY) return false
            socket ?: return false
        }
        if (ws.queueSize() >= MAX_VIDEO_QUEUE_BYTES) return false
        val data = Base64.encodeToString(jpeg, Base64.NO_WRAP)
        if (duplex) return ws.send(JSONObject().put("event_type", "input.video.append")
            .put("mime_type", "image/jpeg").put("data", data).toString())
        val msg = JSONObject().put(
            "realtimeInput",
            JSONObject().put("video", JSONObject().put("data", data).put("mimeType", "image/jpeg")),
        )
        return ws.send(msg.toString())
    }

    private fun markClosed(error: String?, closeCode: Int?, httpCode: Int?) {
        synchronized(lock) {
            if (state == State.CLOSED) return
            state = State.CLOSED
            main.removeCallbacks(keepAlive)
            socket = null
        }
        listener.onClosed(this, error, closeCode, httpCode)
    }

    private fun handle(raw: String) {
        if (state == State.CLOSED) return
        val msg = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (duplex) {
            handleInteraction(msg)
            return
        }
        if (msg.has("setupComplete")) {
            synchronized(lock) {
                if (state == State.CLOSED) return
                state = State.READY
            }
            listener.onReady(this)
            return
        }
        msg.optJSONObject("sessionResumptionUpdate")?.let { update ->
            val resumable = update.optBoolean("resumable", true)
            val handle = update.optString("newHandle", "")
            if (resumable && handle.isNotEmpty()) {
                listener.onSessionResumptionUpdate(this, handle)
            }
        }
        msg.optJSONObject("goAway")?.let { goAway ->
            val timeLeft = goAway.optString("timeLeft").takeIf { it.isNotEmpty() }
            listener.onGoAway(this, timeLeft)
        }
        val content = msg.optJSONObject("serverContent") ?: return
        if (content.optBoolean("interrupted")) listener.onInterrupted(this)
        content.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }
            ?.let { listener.onInputTranscript(this, it) }
        content.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }
            ?.let { listener.onOutputTranscript(this, it) }
        content.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
            for (i in 0 until parts.length()) {
                val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                if (!inline.optString("mimeType").startsWith("audio/")) continue
                listener.onAudio(this, Base64.decode(inline.optString("data"), Base64.DEFAULT))
            }
        }
        if (content.optBoolean("turnComplete")) listener.onTurnComplete(this)
    }

    private fun interactionSetup(): JSONObject {
        config.resumptionHandle?.let {
            return JSONObject().put("event_type", "interaction.connect").put("id", it)
        }
        return JSONObject().put("event_type", "interaction.create")
            .put("model", config.model).put("store", false)
            .put("system_instruction", config.systemPrompt)
            .put("generation_config", JSONObject().put("speech_config", JSONArray()
                .put(JSONObject().put("voice", config.voice))))
    }

    private fun handleInteraction(msg: JSONObject) {
        val transcript = msg.optString("transcript_id")
        when (msg.optString("event_type")) {
            "interaction.created", "interaction.connected" -> {
                msg.optString("interaction_id").takeIf { it.isNotBlank() }?.let {
                    listener.onSessionResumptionUpdate(this, it)
                }
                synchronized(lock) {
                    if (state != State.CONNECTING) return
                    state = State.READY
                    main.post(keepAlive)
                }
                listener.onReady(this)
            }
            "output.audio.append" -> {
                val audio = Base64.decode(msg.getString("data"), Base64.DEFAULT)
                listener.onAudio(this, audio)
            }
            "output.transcript.start" -> transcriptSources[transcript] = msg.optString("source", "model")
            "output.transcript.delta" -> if (msg.optString("transcription_type") != "interim") {
                val text = msg.optString("text")
                if (text.isNotEmpty()) {
                    if (transcriptSources[transcript] == "user") listener.onInputTranscript(this, text)
                    else listener.onOutputTranscript(this, text)
                }
            }
            "output.transcript.stop" -> transcriptSources.remove(transcript)
            "interaction.status_update" -> if (msg.optString("status") == "idle") listener.onTurnComplete(this)
            "error" -> {
                val error = msg.optJSONObject("error")
                val ws = socket
                val code = when (error?.optString("code")) {
                    "INVALID_ARGUMENT" -> 400
                    "PERMISSION_DENIED" -> 403
                    else -> error?.optInt("code")
                }
                markClosed(error?.optString("message") ?: "Interactions API 错误", null, code)
                ws?.close(1000, null)
            }
            // requires_reconnection precedes a clean server close. The manager then
            // reattaches to the saved interaction_id without racing the old transport.
        }
    }

    private fun setupMessage(): JSONObject {
        val generation = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put(
                "speechConfig",
                JSONObject().put(
                    "voiceConfig",
                    JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", config.voice)),
                ),
            )

        val realtimeInputConfig = JSONObject()
            .put("automaticActivityDetection", JSONObject().put("disabled", false))
            .put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS")

        val setup = JSONObject()
            .put("model", "models/${config.model}")
            .put("generationConfig", generation)
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", config.systemPrompt))),
            )
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
            .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
            .put("realtimeInputConfig", realtimeInputConfig)

        if (config.enableSessionResumption) {
            val resumption = JSONObject()
            config.resumptionHandle?.takeIf { it.isNotBlank() }?.let { resumption.put("handle", it) }
            setup.put("sessionResumption", resumption)
        }

        if (config.proactiveVideo) {
            realtimeInputConfig.put("turnCoverage", "TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO")
            setup.put(
                "proactivity",
                JSONObject()
                    .put("proactiveAudio", true)
                    .put("proactiveVideo", true),
            )
        }
        return JSONObject().put("setup", setup)
    }

    companion object {
        private const val MAX_VIDEO_QUEUE_BYTES = 256L * 1024L
        private const val ENDPOINT =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    }
}
