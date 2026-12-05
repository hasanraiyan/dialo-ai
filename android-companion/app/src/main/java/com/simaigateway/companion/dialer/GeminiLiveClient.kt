package com.simaigateway.companion.dialer

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Callbacks from a live session. They arrive on OkHttp's thread, not the main thread. */
interface LiveCallbacks {
    fun onReady()
    fun onAudio(pcm24k: ByteArray)
    fun onCallerText(text: String)
    fun onAiText(text: String)
    fun onInterrupted()
    fun onTurnComplete()
    fun onToolCall(id: String, name: String, args: JSONObject)
    fun onClosed(reason: String?)
}

/**
 * One Gemini Live session (WebSocket). Sends 16 kHz PCM from the caller, receives 24 kHz PCM from the model,
 * plus transcripts and tool calls. The key travels only in the connection request and is never logged or shown.
 */
class GeminiLiveClient(
    private val apiKey: String,
    private val model: String,
    private val system: String,
    private val tools: List<ToolDef>,
    private val cb: LiveCallbacks,
    private val voice: String = "",
    private val setupTimeoutMs: Long = 15_000L,
    private val enableCompression: Boolean = true,
    private val enableResumption: Boolean = true,
    private val maxReconnects: Int = 3,
) {
    private val http = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build()
    private val timeoutExecutor = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var timeoutFuture: ScheduledFuture<*>? = null
    @Volatile private var ws: WebSocket? = null
    @Volatile private var closed = false
    @Volatile var ready = false; private set
    @Volatile var sessionHandle: String? = null; private set
    @Volatile private var resumable = false
    @Volatile private var reconnectAttempts = 0
    @Volatile private var hasSignaledReady = false

    fun connect() {
        if (closed) return
        if (!AiPower.track(this) {
                closed = true
                ready = false
                ws?.cancel()
                http.dispatcher.executorService.shutdown()
                cb.onClosed(AiPower.OFF_MESSAGE)
            }) {
            close()
            cb.onClosed(AiPower.OFF_MESSAGE)
            return
        }
        openSocket()
    }

    private fun openSocket() {
        if (closed || !AiPower.enabled.value) return
        val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"
        val socket = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (closed || !AiPower.enabled.value) webSocket.cancel() else webSocket.send(buildSetupPayload().toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== ws) return
                webSocket.close(1000, null)
                handleDisconnect(reason.ifBlank { null }, authError = false)
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== ws) return
                handleDisconnect(reason.ifBlank { null }, authError = false)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== ws) return
                val isAuth = response?.code == 401 || response?.code == 403 || response?.code == 400
                // Never include the request URL (it holds the key) in anything shown or logged.
                handleDisconnect(
                    when {
                        isAuth -> "The provider rejected the key or model."
                        t is java.net.UnknownHostException -> "Can't reach the provider."
                        else -> "The AI connection dropped."
                    },
                    authError = isAuth,
                )
            }
        })
        ws = socket
        if (closed) {
            socket.cancel()
        } else if (setupTimeoutMs > 0L) {
            timeoutFuture?.cancel(false)
            timeoutFuture = timeoutExecutor.schedule({
                if (!ready && !closed) {
                    socket.cancel()
                    finish("AI connection setup timed out.")
                }
            }, setupTimeoutMs, TimeUnit.MILLISECONDS)
        }
    }

    private fun handleDisconnect(reason: String?, authError: Boolean) {
        if (closed) return
        val handle = sessionHandle
        if (!authError && enableResumption && resumable && !handle.isNullOrBlank() &&
            reconnectAttempts < maxReconnects && AiPower.enabled.value
        ) {
            reconnectAttempts++
            ready = false
            timeoutFuture?.cancel(false)
            timeoutFuture = null
            timeoutExecutor.execute {
                if (!closed && AiPower.enabled.value) {
                    openSocket()
                }
            }
            return
        }
        finish(reason)
    }

    internal fun buildSetupPayload(handle: String? = sessionHandle): JSONObject {
        val s = JSONObject()
            .put("model", "models/$model")
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO")).apply {
                if (voice.isNotBlank()) put("speechConfig", JSONObject().put("voiceConfig",
                    JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice))))
            })
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
        if (enableCompression) {
            s.put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
        }
        if (enableResumption) {
            val res = JSONObject()
            if (!handle.isNullOrBlank()) res.put("handle", handle)
            s.put("sessionResumption", res)
        }
        if (tools.isNotEmpty()) s.put("tools", JSONArray().put(JSONObject().put("functionDeclarations",
            JSONArray().apply { tools.forEach { put(ChatClient.toolJson(it, upper = true)) } })))
        return JSONObject().put("setup", s)
    }

    private fun handle(raw: String) {
        if (closed || !AiPower.enabled.value) return
        val o = try { JSONObject(raw) } catch (_: Exception) { return }
        if (o.has("setupComplete")) {
            timeoutFuture?.cancel(false)
            timeoutFuture = null
            reconnectAttempts = 0
            ready = true
            if (!hasSignaledReady) {
                hasSignaledReady = true
                cb.onReady()
            }
            return
        }
        o.optJSONObject("sessionResumptionUpdate")?.let { upd ->
            upd.optString("newHandle").takeIf { it.isNotBlank() }?.let { sessionHandle = it }
            if (upd.has("resumable")) resumable = upd.optBoolean("resumable", false)
        }
        if (o.has("goAway") && enableResumption && resumable && !sessionHandle.isNullOrBlank() &&
            reconnectAttempts < maxReconnects
        ) {
            val oldWs = ws
            reconnectAttempts++
            ready = false
            timeoutExecutor.execute {
                try { oldWs?.close(1000, "goAway") } catch (_: Throwable) {}
                if (!closed && AiPower.enabled.value) openSocket()
            }
            return
        }
        o.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { arr ->
            for (i in 0 until arr.length()) {
                val f = arr.getJSONObject(i)
                cb.onToolCall(f.optString("id"), f.optString("name"), f.optJSONObject("args") ?: JSONObject())
            }
        }
        val sc = o.optJSONObject("serverContent") ?: return
        if (sc.optBoolean("interrupted", false)) cb.onInterrupted()
        sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let { cb.onCallerText(it) }
        sc.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let { cb.onAiText(it) }
        sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
            for (i in 0 until parts.length()) {
                val data = parts.getJSONObject(i).optJSONObject("inlineData")?.optString("data").orEmpty()
                if (data.isNotEmpty()) cb.onAudio(Base64.decode(data, Base64.DEFAULT))
            }
        }
        if (sc.optBoolean("turnComplete", false)) cb.onTurnComplete()
    }

    fun sendAudio(pcm16k: ByteArray) {
        if (!ready || !AiPower.enabled.value) return
        ws?.send(JSONObject().put("realtimeInput", JSONObject().put("audio", JSONObject()
            .put("data", Base64.encodeToString(pcm16k, Base64.NO_WRAP)).put("mimeType", "audio/pcm;rate=16000"))).toString())
    }

    fun endAudioStream() {
        if (ready && AiPower.enabled.value) ws?.send(JSONObject().put("realtimeInput", JSONObject().put("audioStreamEnd", true)).toString())
    }

    /** A typed instruction or opening line for the model (the caller never hears it as text). */
    fun sendText(text: String): Boolean {
        if (closed || !AiPower.enabled.value) return false
        return ws?.send(JSONObject().put("realtimeInput", JSONObject().put("text", text)).toString()) == true
    }

    fun sendVideoFrame(frame: String): Boolean {
        if (closed || !ready || !AiPower.enabled.value) return false
        return ws?.send(frame) == true
    }

    companion object {
        internal fun videoFrame(jpeg: ByteArray): String {
            val video = JSONObject()
                .put("data", java.util.Base64.getEncoder().encodeToString(jpeg))
                .put("mimeType", LibraryImages.JPEG_MIME)
            return JSONObject().put("realtimeInput", JSONObject().put("video", video)).toString()
        }
    }

    fun sendToolResult(id: String, name: String, result: JSONObject) {
        if (closed || !AiPower.enabled.value) return
        ws?.send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", JSONArray().put(
            JSONObject().put("id", id).put("name", name).put("response", result)))).toString())
    }

    fun close() {
        AiPower.release(this)
        timeoutFuture?.cancel(false)
        timeoutFuture = null
        ready = false
        closed = true
        try { ws?.close(1000, null) } catch (_: Throwable) {}
        timeoutExecutor.shutdownNow()
        http.dispatcher.executorService.shutdown()
    }

    private fun finish(reason: String?) {
        AiPower.release(this)
        timeoutFuture?.cancel(false)
        timeoutFuture = null
        if (closed) return
        closed = true
        ready = false
        timeoutExecutor.shutdownNow()
        http.dispatcher.executorService.shutdown()
        cb.onClosed(reason)
    }
}
