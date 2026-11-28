package com.openmemo.glasses.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import com.openmemo.glasses.bluetooth.ConnectionState
import com.openmemo.glasses.bluetooth.GlassesEvent
import com.openmemo.glasses.bluetooth.GlassesTransport
import com.openmemo.glasses.protocol.DataPackage
import com.openmemo.glasses.protocol.MemoProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

data class ScreenshotUiState(
    val isCapturing: Boolean = false,
    val statusText: String = "",
    val latestBitmap: Bitmap? = null,
    val latestFilePath: String = "",
    val lastCapturedAtMs: Long = 0L
)

/**
 * Implements MemoMind One's native `0x01/0x65` -> `0x01/0x66` glasses framebuffer screenshot protocol
 *:
 *   - TX: `0x01/0x65` (empty TLV) requests a live lens framebuffer capture.
 *   - RX: `0x01/0x66` chunks with `TLV[0]` uint16 chunk index (`0xFFFE`=START JSON, `0..N-1`=data, `0xFFFD`=COMPLETE, `0xFFFF`=ERROR).
 *   - Payload is raw LZ4 block (single-block or 5-byte-header banded) decompressing to 4bpp green monochrome pixels.
 */
class GlassesScreenshotManager(
    private val context: Context,
    private val transport: GlassesTransport
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(ScreenshotUiState())
    val state: StateFlow<ScreenshotUiState> = _state.asStateFlow()

    private var width = 0
    private var height = 0
    private var visibleWidth = 0
    private var totalChunks = 0
    private var originalSize = 0
    private var bandCount = 0
    private val chunks = LinkedHashMap<Int, ByteArray>()
    private var idleFinalizeJob: Job? = null

    init {
        scope.launch {
            transport.events.collect { ev ->
                if (ev is GlassesEvent.IncomingPackage &&
                    ev.pkg.serviceId == MemoProtocol.SVC_SYSTEM &&
                    ev.pkg.commandId == 0x66
                ) {
                    handleChunkPacket(ev.pkg)
                }
            }
        }
    }

    fun captureScreenshot() {
        if (transport.status.value.state != ConnectionState.CONNECTED) {
            _state.value = _state.value.copy(statusText = "Glasses not connected")
            return
        }
        synchronized(chunks) {
            chunks.clear()
            width = 0
            height = 0
            visibleWidth = 0
            totalChunks = 0
            originalSize = 0
            bandCount = 0
        }
        idleFinalizeJob?.cancel()
        _state.value = _state.value.copy(isCapturing = true, statusText = "Requesting lens capture (0x01/0x65)...")
        transport.sendNoWait(MemoProtocol.requestGlassesScreenshot())
    }

    private fun parseChunkIndex(bytes: ByteArray): Int {
        return when (bytes.size) {
            1 -> bytes[0].toInt() and 0xFF
            2 -> ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
            4 -> ((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)
            else -> -1
        }
    }

    private fun handleChunkPacket(pkg: DataPackage) {
        val f0 = pkg.bodyFields.getOrNull(0) ?: return
        val idx = parseChunkIndex(f0.value)
        val jsonPayload = pkg.bodyFields.getOrNull(1)?.value ?: ByteArray(0)
        // Data chunks carry 3 TLVs: [INT16 idx, JSON meta, BYTES compressedData]
        val binaryPayload = pkg.bodyFields.getOrNull(2)?.value ?: jsonPayload

        when (idx) {
            0xFFFE -> { // START metadata JSON
                val jsonStr = String(jsonPayload, Charsets.UTF_8)
                Log.i("OpenMemoSnap", "START meta: $jsonStr")
                runCatching {
                    val o = JSONObject(jsonStr)
                    synchronized(chunks) {
                        chunks.clear()
                        width = o.optInt("width", 0)
                        height = o.optInt("height", 0)
                        visibleWidth = o.optInt("visible_width", width).takeIf { it > 0 } ?: width
                        totalChunks = o.optInt("total_chunks", 0)
                        originalSize = o.optInt("original_size", width * height / 2)
                        bandCount = o.optInt("band_count", 0)
                    }
                    _state.value = _state.value.copy(
                        isCapturing = true,
                        statusText = "Receiving ${width}x${height} ($totalChunks chunks)..."
                    )
                }.onFailure { e ->
                    Log.e("OpenMemoSnap", "Bad START JSON: $jsonStr", e)
                }
            }

            0xFFFD -> { // COMPLETE
                Log.i("OpenMemoSnap", "COMPLETE received (${chunks.size}/$totalChunks chunks)")
                idleFinalizeJob?.cancel()
                finalizeAndDecode()
            }

            0xFFFF -> { // ERROR
                idleFinalizeJob?.cancel()
                val err = String(jsonPayload, Charsets.UTF_8)
                Log.w("OpenMemoSnap", "Glasses reported screenshot ERROR: $err")
                _state.value = _state.value.copy(isCapturing = false, statusText = "Capture error: $err")
            }

            else -> if (idx >= 0) {
                val count = synchronized(chunks) {
                    chunks[idx] = binaryPayload
                    chunks.size
                }
                _state.value = _state.value.copy(statusText = "Receiving chunk $count/${totalChunks.coerceAtLeast(count)}...")
                // Implicit COMPLETE fallback if all chunks arrived and COMPLETE frame is dropped
                idleFinalizeJob?.cancel()
                if (totalChunks > 0 && count >= totalChunks) {
                    idleFinalizeJob = scope.launch {
                        delay(800L)
                        finalizeAndDecode()
                    }
                }
            }
        }
    }

    private fun finalizeAndDecode() {
        val snapshot: ByteArray
        val w: Int
        val h: Int
        val visW: Int
        val origSz: Int
        val bands: Int
        synchronized(chunks) {
            if (width <= 0 || height <= 0 || chunks.isEmpty()) {
                _state.value = _state.value.copy(isCapturing = false, statusText = "No screenshot data received")
                return
            }
            val baos = ByteArrayOutputStream()
            val maxIdx = if (totalChunks > 0) totalChunks - 1 else (chunks.keys.maxOrNull() ?: 0)
            for (i in 0..maxIdx) {
                chunks[i]?.let { baos.write(it) }
            }
            snapshot = baos.toByteArray()
            w = width
            h = height
            visW = visibleWidth.coerceIn(1, w)
            origSz = originalSize.takeIf { it > 0 } ?: (w * h / 2)
            bands = bandCount
        }

        runCatching {
            val raw4bpp = if (bands > 0) {
                decodeBandedLz4(snapshot, w, h, origSz)
            } else {
                decodeLz4Block(snapshot, 0, snapshot.size, origSz)
            }
            val bmp = render4bppGreenBitmap(raw4bpp, w, h, visW)
            val dir = File(context.getExternalFilesDir("screenshots") ?: context.filesDir, "").apply { mkdirs() }
            val outFile = File(dir, "glasses_latest.png")
            FileOutputStream(outFile).use { fos ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
            Log.i("OpenMemoSnap", "Saved glasses screenshot ${visW}x${h} -> ${outFile.absolutePath}")
            _state.value = ScreenshotUiState(
                isCapturing = false,
                statusText = "Captured ${visW}x${h} (${snapshot.size}B LZ4)",
                latestBitmap = bmp,
                latestFilePath = outFile.absolutePath,
                lastCapturedAtMs = System.currentTimeMillis()
            )
        }.onFailure { e ->
            Log.e("OpenMemoSnap", "Decode failed (${snapshot.size}B, bands=$bands, ${w}x${h})", e)
            _state.value = _state.value.copy(isCapturing = false, statusText = "Decode failed: ${e.message}")
        }
    }

    companion object {
        /** Pure-Kotlin LZ4 raw block decoder (no native dependency). */
        fun decodeLz4Block(src: ByteArray, srcOffset: Int, srcLen: Int, expectedSize: Int): ByteArray {
            val dst = ByteArray(expectedSize)
            var sp = srcOffset
            val srcEnd = srcOffset + srcLen
            var dp = 0

            while (sp < srcEnd) {
                val token = src[sp++].toInt() and 0xFF
                var litLen = token ushr 4
                if (litLen == 15) {
                    var b: Int
                    do {
                        if (sp >= srcEnd) break
                        b = src[sp++].toInt() and 0xFF
                        litLen += b
                    } while (b == 255)
                }
                if (litLen > 0) {
                    val copyLen = litLen.coerceAtMost(srcEnd - sp).coerceAtMost(dst.size - dp)
                    System.arraycopy(src, sp, dst, dp, copyLen)
                    sp += litLen
                    dp += copyLen
                }
                if (sp >= srcEnd) break

                if (sp + 2 > srcEnd) break
                val matchOffset = (src[sp].toInt() and 0xFF) or ((src[sp + 1].toInt() and 0xFF) shl 8)
                sp += 2
                require(matchOffset > 0 && matchOffset <= dp) { "Invalid LZ4 offset=$matchOffset dp=$dp" }

                var matchLen = (token and 0x0F) + 4
                if ((token and 0x0F) == 15) {
                    var b: Int
                    do {
                        if (sp >= srcEnd) break
                        b = src[sp++].toInt() and 0xFF
                        matchLen += b
                    } while (b == 255)
                }
                var ref = dp - matchOffset
                val end = (dp + matchLen).coerceAtMost(dst.size)
                while (dp < end) {
                    dst[dp++] = dst[ref++]
                }
            }
            return dst
        }

        /**
         * Decodes MemoMind's banded LZ4 stream:
         * Each band starts with 5-byte header: [uint8 bandIndex, uint16_be rows, uint16_be compSize].
         */
        fun decodeBandedLz4(src: ByteArray, width: Int, height: Int, originalSize: Int): ByteArray {
            val out = ByteArray(originalSize)
            val bytesPerRow = (width + 1) / 2
            var p = 0
            var outPos = 0
            while (p + 5 <= src.size && outPos < out.size) {
                val rows = ((src[p + 1].toInt() and 0xFF) shl 8) or (src[p + 2].toInt() and 0xFF)
                val compSize = ((src[p + 3].toInt() and 0xFF) shl 8) or (src[p + 4].toInt() and 0xFF)
                p += 5
                if (rows <= 0 || compSize <= 0 || p + compSize > src.size) break
                val bandRawSize = (rows * bytesPerRow).coerceAtMost(out.size - outPos)
                val band = decodeLz4Block(src, p, compSize, bandRawSize)
                System.arraycopy(band, 0, out, outPos, band.size)
                p += compSize
                outPos += band.size
            }
            return out
        }

        fun render4bppGreenBitmap(raw4bpp: ByteArray, width: Int, height: Int, visibleWidth: Int): Bitmap {
            val bmp = Bitmap.createBitmap(visibleWidth, height, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(visibleWidth * height)
            val rowBytes = (width + 1) / 2
            for (y in 0 until height) {
                val rowOff = y * rowBytes
                val dstRow = y * visibleWidth
                for (x in 0 until visibleWidth) {
                    val bIdx = rowOff + (x ushr 1)
                    if (bIdx >= raw4bpp.size) break
                    val byteVal = raw4bpp[bIdx].toInt() and 0xFF
                    val nibble = if ((x and 1) == 0) (byteVal ushr 4) else (byteVal and 0x0F)
                    val g = nibble * 17
                    pixels[dstRow + x] = Color.rgb(0, g, 0)
                }
            }
            bmp.setPixels(pixels, 0, visibleWidth, 0, 0, visibleWidth, height)
            return bmp
        }
    }
}
