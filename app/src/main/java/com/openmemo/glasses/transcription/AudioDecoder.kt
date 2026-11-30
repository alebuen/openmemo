package com.openmemo.glasses.transcription

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder

/** Decodes an audio file (OpenMemo records AAC .m4a) to 16 kHz mono float samples for Whisper. */
object AudioDecoder {
    const val SAMPLE_RATE = 16_000

    fun decode(file: File): FloatArray {
        val extractor = MediaExtractor().apply { setDataSource(file.absolutePath) }
        val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()
        var outRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val pcm = ShortArrayBuilder()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        // Opus parts from the glasses all share one TOC byte; a damaged frame makes the decoder fail for good,
        // so frames with another TOC are skipped (older parts have a few of them).
        val isOpus = format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_OPUS
        var opusToc: Byte? = null
        while (true) {
            if (!inputDone) {
                val inIndex = codec.dequeueInputBuffer(10_000)
                if (inIndex >= 0) {
                    val input = codec.getInputBuffer(inIndex)!!
                    var size = extractor.readSampleData(input, 0)
                    while (size >= 0 && isOpus && input.get(0) != (opusToc ?: input.get(0).also { opusToc = it })) {
                        extractor.advance()
                        size = extractor.readSampleData(input, 0)
                    }
                    if (size < 0) {
                        codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outIndex = codec.dequeueOutputBuffer(info, 10_000)
            if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                outRate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else if (outIndex >= 0) {
                val buffer = codec.getOutputBuffer(outIndex)!!.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val chunk = ShortArray(buffer.remaining()).also { buffer.get(it) }
                pcm.add(chunk)
                codec.releaseOutputBuffer(outIndex, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        codec.stop(); codec.release(); extractor.release()
        return toMono16k(pcm.build(), channels, outRate)
    }

    /** Averages channels and resamples linearly to 16 kHz. */
    fun toMono16k(interleaved: ShortArray, channels: Int, rate: Int): FloatArray {
        val frames = interleaved.size / channels
        val mono = FloatArray(frames) { f -> (0 until channels).sumOf { c -> interleaved[f * channels + c].toInt() } / (channels * 32768f) }
        if (rate == SAMPLE_RATE) return mono
        val outLen = (frames.toLong() * SAMPLE_RATE / rate).toInt()
        return FloatArray(outLen) { i ->
            val pos = i.toDouble() * rate / SAMPLE_RATE
            val a = pos.toInt().coerceAtMost(frames - 1)
            val b = (a + 1).coerceAtMost(frames - 1)
            val t = (pos - a).toFloat()
            mono[a] * (1 - t) + mono[b] * t
        }
    }

    private class ShortArrayBuilder {
        private val chunks = mutableListOf<ShortArray>()
        fun add(chunk: ShortArray) { chunks += chunk }
        fun build(): ShortArray {
            val out = ShortArray(chunks.sumOf { it.size })
            var pos = 0
            chunks.forEach { it.copyInto(out, pos); pos += it.size }
            return out
        }
    }
}
