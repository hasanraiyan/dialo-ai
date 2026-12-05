package com.simaigateway.companion.dialer.media

import java.io.Closeable
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/** One device-to-gateway media socket. The call owner handles media shutdown independently. */
internal class MediaTransport(
    private val client: OkHttpClient,
    private val captureSource: Int,
    private val onFailure: (Reason) -> Unit,
) : Closeable {
    enum class Reason { TRANSPORT_LOST, AUDIO_UNAVAILABLE, INVALID_MESSAGE }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val playback = PlaybackQueue()
    private val playbackAvailable = Channel<Unit>(Channel.CONFLATED)
    private var bridge: CellularAudioBridge? = null
    private var socket: WebSocket? = null
    private var closed = false

    @Synchronized
    fun start(request: Request) {
        check(socket == null && !closed) { "The media transport is single-use" }
        require(request.url.isHttps) { "The media connection requires TLS" }
        socket = client.newWebSocket(request, listener)
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            scope.launch {
                val audio = try {
                    CellularAudioBridge.open(captureSource)
                } catch (_: IOException) {
                    fail(Reason.AUDIO_UNAVAILABLE)
                    return@launch
                }
                if (!attach(audio)) {
                    audio.close()
                    return@launch
                }

                launch { playAudio(audio) }
                try {
                    while (isActive) {
                        val frame = audio.readFrame()
                        if (webSocket.queueSize() >= MAX_PENDING_CAPTURE_BYTES) continue
                        if (!webSocket.send(frame.toByteString())) {
                            fail(Reason.TRANSPORT_LOST)
                            break
                        }
                    }
                } catch (_: IOException) {
                    fail(Reason.AUDIO_UNAVAILABLE)
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (bytes.size != CellularAudioBridge.FRAME_BYTES) {
                fail(Reason.INVALID_MESSAGE)
                return
            }
            playback.offer(bytes.toByteArray())
            playbackAvailable.trySend(Unit)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (text != "clear") {
                fail(Reason.INVALID_MESSAGE)
                return
            }
            playback.clear()
            playbackAvailable.trySend(Unit)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            fail(Reason.TRANSPORT_LOST)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            fail(Reason.TRANSPORT_LOST)
        }
    }

    private suspend fun playAudio(audio: CellularAudioBridge) {
        try {
            for (signal in playbackAvailable) {
                while (true) {
                    when (val item = playback.poll()) {
                        is PlaybackQueue.Item.Audio -> audio.play(item.pcm)
                        PlaybackQueue.Item.Clear -> audio.clearPlayback()
                        null -> break
                    }
                }
            }
        } catch (_: IOException) {
            fail(Reason.AUDIO_UNAVAILABLE)
        }
    }

    @Synchronized
    private fun attach(audio: CellularAudioBridge): Boolean {
        if (closed) return false
        bridge = audio
        return true
    }

    private fun fail(reason: Reason) {
        if (release()) onFailure(reason)
    }

    override fun close() {
        release()
    }

    @Synchronized
    private fun release(): Boolean {
        if (closed) return false
        closed = true
        socket?.cancel()
        bridge?.close()
        playbackAvailable.close()
        scope.cancel()
        return true
    }

    companion object {
        private const val MAX_PENDING_CAPTURE_BYTES = 10 * CellularAudioBridge.FRAME_BYTES
    }
}
