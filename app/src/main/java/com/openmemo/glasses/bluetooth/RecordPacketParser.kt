package com.openmemo.glasses.bluetooth

/**
 * Reassembles the glasses' audio-channel packets (docs/LONG_RECORDING.md §5) from a byte stream:
 * 0x52, type, header up to 12 bytes (frame count at byte 6), then frames of 49 bytes (9-byte prefix
 * whose byte 4 is the Opus length, 40) or 40 bytes (compact). Returns the Opus frames of [type].
 */
class RecordPacketParser(private val type: Int = TYPE_LONG_RECORDING) {
    private var buf = ByteArray(0)

    fun feed(bytes: ByteArray, length: Int = bytes.size): List<ByteArray> {
        buf += bytes.copyOf(length)
        val frames = mutableListOf<ByteArray>()
        var pos = 0
        while (buf.size - pos >= HEADER) {
            if (buf[pos] != MAGIC) { pos++; continue } // resync on garbage
            val count = buf[pos + 6].toInt() and 0xFF
            if (count > MAX_FRAMES) { pos++; continue }
            val frameSize = frameSize(pos, count) ?: break // need more bytes to tell
            val total = HEADER + count * frameSize
            if (buf.size - pos < total) break
            if ((buf[pos + 1].toInt() and 0xFF) == type) {
                for (f in 0 until count) {
                    val start = pos + HEADER + f * frameSize + (frameSize - OPUS_BYTES)
                    frames += buf.copyOfRange(start, start + OPUS_BYTES)
                }
            }
            pos += total
        }
        buf = buf.copyOfRange(pos, buf.size)
        return frames
    }

    /** 49 when the first frame has the legacy 9-byte prefix (byte 4 = 40), else 40. Null = not enough data yet. */
    private fun frameSize(pos: Int, count: Int): Int? {
        if (count == 0) return OPUS_BYTES
        val prefixLen = pos + HEADER + 4
        if (buf.size <= prefixLen) return null
        return if (buf[prefixLen].toInt() == OPUS_BYTES) LEGACY_FRAME else OPUS_BYTES
    }

    companion object {
        const val TYPE_LONG_RECORDING = 0x91
        private const val MAGIC = 0x52.toByte()
        private const val HEADER = 12
        private const val MAX_FRAMES = 8
        private const val OPUS_BYTES = 40
        private const val LEGACY_FRAME = 49
    }
}
