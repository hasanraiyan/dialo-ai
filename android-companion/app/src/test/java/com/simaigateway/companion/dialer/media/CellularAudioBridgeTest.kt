package com.simaigateway.companion.dialer.media

import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CellularAudioBridgeTest {
    @Test
    fun bridgeReadsCompleteFramesAndWritesAudioAndClear() {
        val frame = ByteArray(CellularAudioBridge.FRAME_BYTES) { it.toByte() }
        val executor = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { helper ->
                helper.soTimeout = 3000
                val helperResponse = executor.submit {
                    helper.accept().use { playback ->
                        helper.accept().use { capture ->
                            playback.soTimeout = 3000
                            capture.soTimeout = 3000
                            val playbackInput = DataInputStream(playback.getInputStream())
                            assertEquals(-3, playbackInput.readInt())
                            assertEquals(16_000, playbackInput.readInt())
                            val captureInput = DataInputStream(capture.getInputStream())
                            assertEquals(-2, captureInput.readInt())
                            assertEquals(3, captureInput.readInt())

                            capture.getOutputStream().apply {
                                write(frame, 0, 17)
                                flush()
                                write(frame, 17, frame.size - 17)
                                flush()
                            }

                            assertEquals(frame.size, playbackInput.readInt())
                            val injected = ByteArray(frame.size).also(playbackInput::readFully)
                            assertArrayEquals(frame, injected)
                            assertEquals(-1, playbackInput.readInt())
                        }
                    }
                }

                CellularAudioBridge.open(source = 3, helperPort = helper.localPort).use { bridge ->
                    assertArrayEquals(frame, bridge.readFrame())
                    bridge.play(frame)
                    bridge.clearPlayback()
                    helperResponse.get(3, TimeUnit.SECONDS)
                }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun playbackPreservesClearAndDropsOldAudioWhenFull() {
        val queue = PlaybackQueue(capacity = 2)
        fun frame(value: Byte) = ByteArray(CellularAudioBridge.FRAME_BYTES) { value }

        queue.offer(frame(1))
        queue.clear()
        queue.offer(frame(2))
        queue.offer(frame(3))

        assertEquals(PlaybackQueue.Item.Clear, queue.poll())
        assertArrayEquals(frame(3), (queue.poll() as PlaybackQueue.Item.Audio).pcm)
        assertNull(queue.poll())
    }
}
