package com.openmemo.glasses.bluetooth

/**
 * Packets on the glasses' stored-recordings channel (RFCOMM 0x2026), verified on MemoMind One:
 * `52 32`, body length (u16 BE, = packet - 12), 2 unknown bytes, frame count (byte 6), recording time
 * (u32 BE Unix seconds, bytes 7..10), 1 unknown byte; then frames of [u16 LE length][Opus] (40 bytes,
 * or 49 with a 9-byte prefix). Reassembles packets across reads and returns their Opus frames.
 */
class StoredPacketParser {
    private var buf = ByteArray(0)

    /** Unix seconds of the last packet seen (the glasses stamp every packet), 0 before the first. */
    var lastTimestampS = 0L
        private set

    fun feed(bytes: ByteArray, length: Int = bytes.size): List<ByteArray> {
        buf += bytes.copyOf(length)
        val frames = mutableListOf<ByteArray>()
        var pos = 0
        while (buf.size - pos >= HEADER) {
            if (buf[pos] != MAGIC || buf[pos + 1] != TYPE) { pos++; continue } // resync
            val body = ((buf[pos + 2].toInt() and 0xFF) shl 8) or (buf[pos + 3].toInt() and 0xFF)
            if (buf.size - pos < HEADER + body) break
            val count = buf[pos + 6].toInt() and 0xFF
            lastTimestampS = (7..10).fold(0L) { acc, i -> (acc shl 8) or (buf[pos + i].toLong() and 0xFF) }
            var f = pos + HEADER
            repeat(count) {
                val len = (buf[f].toInt() and 0xFF) or ((buf[f + 1].toInt() and 0xFF) shl 8)
                val start = f + 2 + (if (len == LEGACY_FRAME) LEGACY_FRAME - OPUS_BYTES else 0)
                frames += buf.copyOfRange(start, f + 2 + len)
                f += 2 + len
            }
            pos += HEADER + body
        }
        buf = buf.copyOfRange(pos, buf.size)
        return frames
    }

    private companion object {
        const val MAGIC = 0x52.toByte()
        const val TYPE = 0x32.toByte()
        const val HEADER = 12
        const val OPUS_BYTES = 40
        const val LEGACY_FRAME = 49
    }
}
