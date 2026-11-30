package com.openmemo.glasses

import com.openmemo.glasses.bluetooth.RecordPacketParser
import com.openmemo.glasses.bluetooth.StoredPacketParser
import com.openmemo.glasses.service.OggOpusWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LongRecordingTests {

    /** A packet as the glasses send it: 0x52, type, header, [count] legacy frames (9-byte prefix + 40 B Opus). */
    /** A 40-byte Opus frame: the glasses' TOC byte 0xB8, then bytes counting up from [seed] + 1. */
    private fun opus(seed: Int) = ByteArray(40) { i -> if (i == 0) 0xB8.toByte() else (seed + i).toByte() }

    private fun packet(type: Int, count: Int, seed: Int): ByteArray {
        val header = byteArrayOf(0x52, type.toByte(), 0, 0, 9, -1, count.toByte(), 0x94.toByte(), 0x45, 0x0C, 0x6B, -1)
        val frames = (0 until count).flatMap { f ->
            listOf<Byte>(0, 0, 0, 0, 40, 0x14, 0xC8.toByte(), 0xBA.toByte(), 0) + opus(seed + f).toList()
        }
        return header + frames.toByteArray()
    }

    @Test
    fun parserReassemblesPacketsSplitAcrossReads() {
        val stream = packet(0x01, 0, 0) + packet(0x91, 8, 1) + packet(0x91, 8, 50)
        val parser = RecordPacketParser()
        val frames = listOf(stream.copyOfRange(0, 30), stream.copyOfRange(30, 500), stream.copyOfRange(500, stream.size))
            .flatMap { parser.feed(it) }
        assertEquals(16, frames.size)
        assertArrayEquals(opus(1), frames[0])
        assertArrayEquals(opus(50 + 7), frames[15])
    }

    @Test
    fun parserSkipsGarbageAndOtherStreamTypes() {
        val stream = byteArrayOf(1, 2, 3) + packet(0x90, 2, 9) + packet(0x91, 1, 7)
        val frames = RecordPacketParser().feed(stream)
        assertEquals(1, frames.size)
        assertArrayEquals(opus(7), frames[0])
    }

    @Test
    fun parserIgnoresHeaderLookalikesInsideAudio() {
        // 0x52 0x91 inside garbage, with a plausible frame count but no Opus TOC where the first frame would be.
        val fake = byteArrayOf(0x52, 0x91.toByte(), 0, 0, 9, -1, 1, 0, 0, 0, 0, -1) + ByteArray(49) { 0x11 }
        val frames = RecordPacketParser().feed(fake + packet(0x91, 2, 3))
        assertEquals(2, frames.size)
        assertArrayEquals(opus(3), frames[0])
    }

    @Test
    fun oggWriterProducesValidPages() {
        val file = File.createTempFile("memo", ".ogg")
        val writer = OggOpusWriter(file)
        repeat(120) { n -> writer.write(ByteArray(40) { (0xB8 + n).toByte() }) }
        writer.close()
        val bytes = file.readBytes()
        var pos = 0
        var pages = 0
        var packets = 0
        var lastGranule = 0L
        var lastFlags = 0
        while (pos < bytes.size) {
            assertEquals("OggS", String(bytes, pos, 4))
            val segs = bytes[pos + 26].toInt() and 0xFF
            val lacing = (0 until segs).map { bytes[pos + 27 + it].toInt() and 0xFF }
            val size = 27 + segs + lacing.sum()
            val page = bytes.copyOfRange(pos, pos + size)
            val stored = ByteBuffer.wrap(page, 22, 4).order(ByteOrder.LITTLE_ENDIAN).int
            ByteBuffer.wrap(page, 22, 4).putInt(0)
            assertEquals("CRC of page $pages", stored, OggOpusWriter.crc(page))
            lastGranule = ByteBuffer.wrap(bytes, pos + 6, 8).order(ByteOrder.LITTLE_ENDIAN).long
            lastFlags = bytes[pos + 5].toInt()
            if (pages >= 2) packets += lacing.count { it < 255 }
            pages++
            pos += size
        }
        assertTrue(String(bytes, 28, 8) == "OpusHead")
        assertEquals(120, packets)
        assertEquals(312L + 120 * 960, lastGranule)
        assertEquals(4, lastFlags) // end of stream
        file.delete()
    }

    /** A stored-recordings packet as captured from the glasses: 52 32, BE body length, count at 6, BE time at 7..10, LE frame lengths. */
    private fun storedPacket(timeS: Long, frames: List<ByteArray>): ByteArray {
        val body = frames.flatMap { f -> listOf((f.size and 0xFF).toByte(), (f.size shr 8).toByte()) + f.toList() }.toByteArray()
        val t = (0 until 4).map { ((timeS shr (8 * (3 - it))) and 0xFF).toByte() }
        return byteArrayOf(0x52, 0x32, (body.size shr 8).toByte(), body.size.toByte(), 0, 0, frames.size.toByte()) + t + byteArrayOf(0) + body
    }

    @Test
    fun storedParserReadsLittleEndianFramesAndTimestamp() {
        val f1 = ByteArray(40) { (0xB8 + it).toByte() }
        val f2 = ByteArray(40) { (0x10 + it).toByte() }
        val legacy = ByteArray(9) + ByteArray(40) { 7 }
        val stream = storedPacket(0x6B0A80FD, listOf(f1, f2)) + storedPacket(0x6B0A8113, listOf(legacy))
        val parser = StoredPacketParser()
        val frames = listOf(stream.copyOfRange(0, 50), stream.copyOfRange(50, stream.size)).flatMap { parser.feed(it) }
        assertEquals(3, frames.size)
        assertArrayEquals(f1, frames[0])
        assertArrayEquals(f2, frames[1])
        assertArrayEquals(ByteArray(40) { 7 }, frames[2]) // 9-byte prefix stripped
        assertEquals(0x6B0A8113L, parser.lastTimestampS)
    }
}
