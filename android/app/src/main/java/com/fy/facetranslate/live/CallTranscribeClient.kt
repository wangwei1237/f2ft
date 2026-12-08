package com.fy.facetranslate.live

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight text-only streaming speech-to-text session (default gemini-3.5-transcribe-live)
 * attached on demand when the user enables live captions (`字`) during an AI Call.
 *
 * Uses automatic multilingual detection so Chinese, English, and code-switching stream live
 * via [Listener.onInterimTranscript] while the user is speaking.
 */
class CallTranscribeClient(
    private val http: OkHttpClient,
    private val apiKey: String,
    private val model: String,
    private val listener: Listener,
) {
    interface Listener {
        fun onInterimTranscript(client: CallTranscribeClient, text: String)
        fun onFinalTranscript(client: CallTranscribeClient, text: String)
        fun onClosed(client: CallTranscribeClient)
    }

    enum class State { CONNECTING, READY, CLOSED }

    @Volatile var state = State.CONNECTING
        private set

    private var socket: WebSocket? = null
    private val pending = ArrayDeque<String>()
    private val lock = Any()

    fun connect() {
        val request = Request.Builder()
            .url("$ENDPOINT?key=$apiKey")
            .build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(setupMessage().toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                markClosed()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                markClosed()
            }
        })
    }

    fun close() {
        state = State.CLOSED
        synchronized(lock) { pending.clear() }
        socket?.close(1000, null)
        socket = null
    }

    fun sendAudio(pcm: ByteArray) {
        val data = Base64.encodeToString(pcm, Base64.NO_WRAP)
        send(
            JSONObject().put(
                "realtimeInput",
                JSONObject().put("audio", JSONObject().put("data", data).put("mimeType", "audio/pcm;rate=16000")),
            ),
            droppable = true,
        )
    }

    fun sendAudioStreamEnd() {
        send(JSONObject().put("realtimeInput", JSONObject().put("audioStreamEnd", true)))
    }

    private fun send(message: JSONObject, droppable: Boolean = false) {
        val text = message.toString()
        synchronized(lock) {
            when (state) {
                State.READY -> socket?.send(text)
                State.CONNECTING -> {
                    if (droppable && pending.size >= MAX_PENDING) pending.removeFirst()
                    pending.addLast(text)
                }
                State.CLOSED -> Unit
            }
        }
    }

    private fun markClosed() {
        if (state == State.CLOSED) return
        state = State.CLOSED
        synchronized(lock) { pending.clear() }
        listener.onClosed(this)
    }

    private fun handle(raw: String) {
        if (state == State.CLOSED) return
        val msg = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (msg.has("setupComplete")) {
            synchronized(lock) {
                state = State.READY
                while (pending.isNotEmpty()) socket?.send(pending.removeFirst())
            }
            return
        }
        val content = msg.optJSONObject("serverContent") ?: return
        content.optJSONObject("interimInputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }
            ?.let { listener.onInterimTranscript(this, it) }
        content.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }
            ?.let { listener.onFinalTranscript(this, it) }
    }

    private fun setupMessage(): JSONObject {
        return JSONObject().put(
            "setup",
            JSONObject()
                .put("model", "models/$model")
                .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT")))
                // Omit languageCodes so transcribe-live auto-detects Chinese, English, and mixed speech.
                .put("inputAudioTranscription", JSONObject())
                .put(
                    "realtimeInputConfig",
                    JSONObject().put("automaticActivityDetection", JSONObject().put("disabled", false)),
                ),
        )
    }

    private companion object {
        const val MAX_PENDING = 60
        const val ENDPOINT =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    }
}
