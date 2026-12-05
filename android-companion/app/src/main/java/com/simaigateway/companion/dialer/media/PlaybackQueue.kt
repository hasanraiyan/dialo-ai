package com.simaigateway.companion.dialer.media

/**
 * A bounded buffer crossed by the socket reader and the helper writer.
 * Overflow drops the oldest pending audio to keep playback near live.
 */
internal class PlaybackQueue(private val capacity: Int = 10) {
    sealed interface Item {
        data class Audio(val pcm: ByteArray) : Item
        data object Clear : Item
    }

    private val items = ArrayDeque<Item>()

    init {
        require(capacity >= 2) { "Playback queue must fit a clear and an audio frame" }
    }

    @Synchronized
    fun offer(frame: ByteArray) {
        require(frame.size == CellularAudioBridge.FRAME_BYTES)
        if (items.size == capacity) {
            // Preserve a clear that is still waiting to reach the helper.
            items.removeAt(if (items.first() == Item.Clear) 1 else 0)
        }
        items.addLast(Item.Audio(frame))
    }

    @Synchronized
    fun clear() {
        items.clear()
        items.addLast(Item.Clear)
    }

    @Synchronized
    fun poll(): Item? = items.removeFirstOrNull()
}
