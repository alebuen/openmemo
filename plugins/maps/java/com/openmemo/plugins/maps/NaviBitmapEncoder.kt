package com.openmemo.plugins.maps

/**
 * Glasses navigation image format (official GoogleNaviBitmapEncoder, docs/GLASSES_COMMANDS.md):
 * 4-bit grey from the green channel, 2 pixels per byte (first pixel in the high nibble), row-major,
 * then a raw LZ4 block (no header).
 */
object NaviBitmapEncoder {
    const val SMALL_W = 168
    const val SMALL_H = 102
    const val OVERVIEW_W = 600
    const val OVERVIEW_H = 160

    /** [argb] = width*height pixels (Android Bitmap.getPixels order). */
    fun encode(argb: IntArray): ByteArray = Lz4Block.compress(pack4bit(argb))

    fun pack4bit(argb: IntArray): ByteArray {
        val out = ByteArray((argb.size + 1) / 2)
        for (i in argb.indices) {
            val level = (((argb[i] shr 8) and 0xFF) / 17).coerceIn(0, 15)
            val idx = i / 2
            out[idx] = if (i % 2 == 0) (level shl 4).toByte() else (out[idx].toInt() or level).toByte()
        }
        return out
    }
}

/** Minimal greedy LZ4 block compressor (format-valid; speed over ratio is fine for small images). */
object Lz4Block {
    private const val MIN_MATCH = 4
    private const val LAST_LITERALS = 5
    private const val MF_LIMIT = 12

    fun compress(src: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(src.size / 2 + 16)
        val table = IntArray(1 shl 14) { -1 }
        var anchor = 0
        var i = 0
        val matchLimit = src.size - MF_LIMIT
        while (i < matchLimit) {
            val h = hash(src, i)
            val ref = table[h]
            table[h] = i
            if (ref < 0 || i - ref > 0xFFFF || !same4(src, ref, i)) {
                i++
                continue
            }
            var len = MIN_MATCH
            while (i + len < src.size - LAST_LITERALS && src[ref + len] == src[i + len]) len++
            writeSequence(out, src, anchor, i - anchor, i - ref, len)
            i += len
            anchor = i
        }
        writeLastLiterals(out, src, anchor)
        return out.toByteArray()
    }

    private fun hash(b: ByteArray, i: Int): Int {
        val v = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) or
            ((b[i + 2].toInt() and 0xFF) shl 16) or ((b[i + 3].toInt() and 0xFF) shl 24)
        return (v * -1640531535) ushr 18
    }

    private fun same4(b: ByteArray, a: Int, c: Int) =
        b[a] == b[c] && b[a + 1] == b[c + 1] && b[a + 2] == b[c + 2] && b[a + 3] == b[c + 3]

    private fun writeSequence(out: java.io.ByteArrayOutputStream, src: ByteArray, litStart: Int, litLen: Int, offset: Int, matchLen: Int) {
        val ml = matchLen - MIN_MATCH
        out.write((minOf(litLen, 15) shl 4) or minOf(ml, 15))
        if (litLen >= 15) writeLength(out, litLen - 15)
        out.write(src, litStart, litLen)
        out.write(offset and 0xFF)
        out.write(offset ushr 8)
        if (ml >= 15) writeLength(out, ml - 15)
    }

    private fun writeLastLiterals(out: java.io.ByteArrayOutputStream, src: ByteArray, start: Int) {
        val len = src.size - start
        out.write(minOf(len, 15) shl 4)
        if (len >= 15) writeLength(out, len - 15)
        out.write(src, start, len)
    }

    private fun writeLength(out: java.io.ByteArrayOutputStream, value: Int) {
        var v = value
        while (v >= 255) { out.write(255); v -= 255 }
        out.write(v)
    }
}
