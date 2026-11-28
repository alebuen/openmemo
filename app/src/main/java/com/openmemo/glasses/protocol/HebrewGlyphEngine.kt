package com.openmemo.glasses.protocol

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import java.text.Bidi

/**
 * Native Hebrew & RTL rendering engine for MemoMind glasses:
 *
 * 1. BiDi / RTL Visual Reordering:
 *    Smart glasses micro-OLED firmware typically renders Unicode strings strictly left-to-right.
 *    `toVisualOrder()` uses Java/ICU `java.text.Bidi` per line so Hebrew text reads naturally
 *    right-to-left while keeping embedded English words, chord symbols (Am7, G/B), and numbers
 *    in their natural left-to-right order.
 *
 * 2. Dynamic LVGL 1bpp Glyph Rasterizer (`0x01 / 0x11`):
 *    Renders any Hebrew (U+0590..U+05FF) or non-ASCII Unicode character using Android's native
 *    font engine into continuous 1-bit MSB-first bitmaps packed in `((w + 7) / 8) * h` bytes
 *    with `+7` biased `ofs_y`, matching MemoMind's `liblv_font.so` (`get_glyph_bitmap_array_1/2`).
 */
object HebrewGlyphEngine {

    private const val UPLOAD_TTL_MS = 60_000L // same 60 s TTL as the official app
    private val uploadedAtMs = HashMap<Int, Long>()

    /** Standard Hebrew alphabet (א..ת) + common Hebrew punctuation (geresh, gershayim, maqaf). */
    val HEBREW_CORE_CODEPOINTS: List<Int> =
        (0x05D0..0x05EA).toList() + listOf(0x05F3, 0x05F4, 0x05BE)

    fun containsHebrew(text: String): Boolean =
        text.any { it.code in 0x0590..0x05FF }

    fun containsRtl(text: String): Boolean =
        text.any { ch ->
            val dir = Character.getDirectionality(ch)
            dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
                dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
        }

    /**
     * Converts logical Unicode text into visual left-to-right display order per line
     * for dumb LTR displays while keeping English/numbers readable.
     */
    fun shapeForGlasses(text: String, enableVisualRtl: Boolean): String {
        if (!enableVisualRtl || !containsRtl(text)) return text
        return text.split('\n').joinToString("\n") { line ->
            if (!containsRtl(line)) line else reorderLineVisually(line)
        }
    }

    /**
     * Word-wraps text cleanly to `maxCharsPerLine` BEFORE visual RTL reordering,
     * so lines break at natural word boundaries and each line reads right-to-left.
     */
    fun wrapAndShapeLines(
        text: String,
        maxCharsPerLine: Int,
        enableVisualRtl: Boolean
    ): List<String> {
        val limit = maxCharsPerLine.coerceAtLeast(8)
        val wrapped = mutableListOf<String>()
        for (rawParagraph in text.split('\n')) {
            if (rawParagraph.isBlank()) {
                wrapped.add("")
                continue
            }
            val words = rawParagraph.trim().split(Regex("\\s+"))
            val current = StringBuilder()
            for (word in words) {
                if (current.isEmpty()) {
                    if (word.length <= limit) {
                        current.append(word)
                    } else {
                        word.chunked(limit).forEach { wrapped.add(it) }
                    }
                } else if (current.length + 1 + word.length <= limit) {
                    current.append(' ').append(word)
                } else {
                    wrapped.add(current.toString())
                    current.clear()
                    if (word.length <= limit) {
                        current.append(word)
                    } else {
                        word.chunked(limit).forEach { wrapped.add(it) }
                    }
                }
            }
            if (current.isNotEmpty()) wrapped.add(current.toString())
        }
        return wrapped.map { shapeForGlasses(it, enableVisualRtl) }
    }

    internal fun reorderLineVisually(line: String): String {
        if (line.isEmpty()) return line
        val bidi = Bidi(line, Bidi.DIRECTION_DEFAULT_RIGHT_TO_LEFT)
        val runCount = bidi.runCount
        if (runCount <= 1) {
            return if (bidi.baseIsLeftToRight()) line else mirrorBrackets(line.reversed())
        }
        val levels = ByteArray(runCount) { idx -> bidi.getRunLevel(idx).toByte() }
        val runs = Array(runCount) { idx ->
            val start = bidi.getRunStart(idx)
            val limit = bidi.getRunLimit(idx)
            val sub = line.substring(start, limit)
            val isRtlRun = (levels[idx].toInt() and 1) == 1
            if (isRtlRun) mirrorBrackets(sub.reversed()) else sub
        }
        Bidi.reorderVisually(levels, 0, runs, 0, runCount)
        return runs.joinToString("")
    }

    private fun mirrorBrackets(s: String): String {
        val out = StringBuilder(s.length)
        for (ch in s) {
            out.append(
                when (ch) {
                    '(' -> ')'
                    ')' -> '('
                    '[' -> ']'
                    ']' -> '['
                    '{' -> '}'
                    '}' -> '{'
                    '<' -> '>'
                    '>' -> '<'
                    else -> ch
                }
            )
        }
        return out.toString()
    }

    /** Returns codepoints in `text` that need dynamic glyph upload (Hebrew / non-ASCII not uploaded within 60s TTL). */
    fun missingGlyphCodepoints(text: String, nowMs: Long = System.currentTimeMillis()): List<Int> {
        val missing = LinkedHashSet<Int>()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT.toInt()) continue
            val last = uploadedAtMs[cp]
            if (cp > 0x7F && (last == null || nowMs - last >= UPLOAD_TTL_MS)) {
                missing.add(cp)
            }
        }
        return missing.toList()
    }

    fun markUploaded(codepoints: Collection<Int>, nowMs: Long = System.currentTimeMillis()) {
        for (cp in codepoints) {
            uploadedAtMs[cp] = nowMs
        }
    }

    fun clearUploadedCache() {
        uploadedAtMs.clear()
    }

    /**
     * Rasterizes a list of Unicode codepoints into 1bpp LVGL glyph bitmaps matching `liblv_font.so`:
     * - Continuous MSB-first 1bpp pixels (`bitIdx = r * w + c`), NO per-row padding inside the bits
     * - Output buffer sized to `((w + 7) / 8) * h` bytes (matching `get_glyph_bitmap_array_1/2`)
     * - `ofs_y` biased by `+7` (matching `add w11, w12, #0x7` in `liblv_font.so`) and unsigned
     */
    fun rasterizeGlyphs(
        codepoints: List<Int>,
        fontSizePx: Int = 24
    ): List<GlyphUploadEntry> {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = fontSizePx.toFloat()
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val bounds = Rect()
        val entries = mutableListOf<GlyphUploadEntry>()

        for (cp in codepoints) {
            val str = String(Character.toChars(cp))
            paint.getTextBounds(str, 0, str.length, bounds)
            val rawW = bounds.width().coerceAtLeast(1)
            val rawH = bounds.height().coerceAtLeast(1)
            // Pad width to multiple of 8 so continuous 1bpp and row-aligned 1bpp are 100% identical on the firmware
            val w = ((rawW + 7) / 8) * 8
            val h = rawH.coerceAtMost(26)
            val ofsX = bounds.left.coerceIn(0, 6)
            // Keep adv_w >= rawW + ofsX + 1 (and >= 8) so glyphs never clip or overlap neighbors
            val advW = maxOf(paint.measureText(str).toInt(), rawW + ofsX + 1, 8)

            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.TRANSPARENT)
            canvas.drawText(str, -bounds.left.toFloat(), -bounds.top.toFloat(), paint)

            val packed = packBitmap1bpp(bmp, w, h)
            bmp.recycle()

            // Match liblv_font.so +7 biased uint8 ofs_y (verified valid range 4..20 even for full descenders like ק, ן, ך, ף, ץ)
            val ofsY = (-bounds.bottom + 7).coerceIn(4, 20)
            entries.add(
                GlyphUploadEntry(
                    unicode = cp,
                    width = w,
                    height = h,
                    advanceWidth = advW,
                    offsetX = ofsX,
                    offsetY = ofsY,
                    bitmap1bpp = packed
                )
            )
        }
        return entries
    }

    /**
     * Packs alpha values into continuous MSB-first 1bpp matching `liblv_font.so`.
     * Allocates `((width + 7) / 8) * height` bytes (exact `bitmap_size` returned by `get_glyph_bitmap_array_1/2`),
     * with the `width * height` bits tightly packed from bit 0 without per-row padding.
     */
    internal fun packAlpha1bpp(alphas: IntArray, width: Int, height: Int, threshold: Int = 80): ByteArray {
        val outSize = ((width + 7) / 8) * height
        val out = ByteArray(outSize)
        val totalPixels = width * height
        for (bitIdx in 0 until totalPixels) {
            if (alphas[bitIdx] >= threshold) {
                val byteIdx = bitIdx ushr 3
                val bitShift = 7 - (bitIdx and 7)
                out[byteIdx] = (out[byteIdx].toInt() or (1 shl bitShift)).toByte()
            }
        }
        return out
    }

    private fun packBitmap1bpp(bmp: Bitmap, w: Int, h: Int): ByteArray {
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        val alphas = IntArray(pixels.size) { (pixels[it] ushr 24) and 0xFF }
        return packAlpha1bpp(alphas, w, h)
    }
}
