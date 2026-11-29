package com.openmemo.glasses.service

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Writes raw Opus packets (the glasses send 16 kHz mono, 20 ms each) as an Ogg Opus file that
 * Android's MediaExtractor, ffmpeg and players can read. About one second of audio per Ogg page.
 */
class OggOpusWriter(file: File, private val sampleRate: Int = 16_000) {
    private val out = FileOutputStream(file)
    private val serial = (System.nanoTime() and 0x7FFFFFFF).toInt()
    private var pageSeq = 0
    private var granule = PRE_SKIP.toLong()
    private val pending = mutableListOf<ByteArray>()
    var packets = 0
        private set

    init {
        val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
            .put("OpusHead".toByteArray()).put(1).put(1).putShort(PRE_SKIP.toShort()).putInt(sampleRate).putShort(0).put(0)
        writePage(listOf(head.array()), 0, BOS)
        val vendor = "OpenMemo".toByteArray()
        val tags = ByteBuffer.allocate(8 + 4 + vendor.size + 4).order(ByteOrder.LITTLE_ENDIAN)
            .put("OpusTags".toByteArray()).putInt(vendor.size).put(vendor).putInt(0)
        writePage(listOf(tags.array()), 0, 0)
    }

    fun write(packet: ByteArray) {
        pending += packet
        packets++
        granule += SAMPLES_PER_PACKET
        if (pending.size >= PACKETS_PER_PAGE) flush(0)
    }

    fun close() {
        flush(EOS)
        out.close()
    }

    private fun flush(flags: Int) {
        if (pending.isEmpty() && flags == 0) return
        writePage(pending.toList(), granule, flags)
        pending.clear()
    }

    private fun writePage(packets: List<ByteArray>, granulePos: Long, flags: Int) {
        val lacing = packets.flatMap { p -> List(p.size / 255) { 255 } + (p.size % 255) }
        val header = ByteBuffer.allocate(27 + lacing.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("OggS".toByteArray()).put(0).put(flags.toByte()).putLong(granulePos)
            .putInt(serial).putInt(pageSeq++).putInt(0).put(lacing.size.toByte())
        lacing.forEach { header.put(it.toByte()) }
        val page = header.array() + packets.fold(ByteArray(0)) { acc, p -> acc + p }
        val crc = crc(page)
        ByteBuffer.wrap(page, 22, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(crc)
        out.write(page)
    }

    companion object {
        private const val BOS = 2
        private const val EOS = 4
        private const val PRE_SKIP = 312
        private const val SAMPLES_PER_PACKET = 960 // 20 ms at the 48 kHz Ogg Opus granule rate
        private const val PACKETS_PER_PAGE = 50

        private val CRC_TABLE = IntArray(256) { i ->
            var r = i shl 24
            repeat(8) { r = if (r and 0x80000000.toInt() != 0) (r shl 1) xor 0x04C11DB7 else r shl 1 }
            r
        }

        fun crc(data: ByteArray): Int {
            var crc = 0
            for (b in data) crc = (crc shl 8) xor CRC_TABLE[((crc ushr 24) xor (b.toInt() and 0xFF)) and 0xFF]
            return crc
        }
    }
}
