package com.simaigateway.companion.dialer.media

import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/**
 * A single full-duplex audio session with the loopback shell audio helper.
 * Use one reader and one writer. Closing the bridge unblocks both.
 */
internal class CellularAudioBridge private constructor(
    private val capture: Socket,
    private val playback: Socket,
) : Closeable {
    private val incoming = DataInputStream(capture.getInputStream())
    private val outgoing = DataOutputStream(playback.getOutputStream())

    fun readFrame(): ByteArray = ByteArray(FRAME_BYTES).also(incoming::readFully)

    fun play(frame: ByteArray) {
        require(frame.size == FRAME_BYTES) { "Expected one 20 ms PCM frame" }
        outgoing.writeInt(frame.size)
        outgoing.write(frame)
        outgoing.flush()
    }

    fun clearPlayback() {
        outgoing.writeInt(-1)
        outgoing.flush()
    }

    override fun close() {
        runCatching { playback.close() }
        runCatching { capture.close() }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_DURATION_MS = 20
        const val FRAME_BYTES = SAMPLE_RATE * FRAME_DURATION_MS / 1000 * 2

        private const val CAPTURE = -2
        private const val PLAYBACK = -3
        private const val CONNECT_TIMEOUT_MS = 2_000
        private const val CAPTURE_TIMEOUT_MS = 3_000

        @Throws(IOException::class)
        fun open(source: Int, helperPort: Int = 8799): CellularAudioBridge {
            val capture = Socket()
            val playback = Socket()
            try {
                val endpoint = InetSocketAddress("127.0.0.1", helperPort)
                playback.tcpNoDelay = true
                playback.connect(endpoint, CONNECT_TIMEOUT_MS)
                capture.connect(endpoint, CONNECT_TIMEOUT_MS)
                capture.soTimeout = CAPTURE_TIMEOUT_MS
                DataOutputStream(playback.getOutputStream()).apply {
                    writeInt(PLAYBACK)
                    writeInt(SAMPLE_RATE)
                    flush()
                }
                DataOutputStream(capture.getOutputStream()).apply {
                    writeInt(CAPTURE)
                    writeInt(source)
                    flush()
                }
                return CellularAudioBridge(capture, playback)
            } catch (error: IOException) {
                runCatching { playback.close() }
                runCatching { capture.close() }
                throw error
            }
        }
    }
}
