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
        // Converted to 16 kHz mono while decoding: a 20-minute part at 48 kHz would not fit in memory.
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        var pcm = Mono16k(format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), format.getInteger(MediaFormat.KEY_SAMPLE_RATE), durationUs)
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
                // Comes before the first output; the decoder may output another rate (Opus: 48 kHz).
                pcm = Mono16k(codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                    codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE), durationUs)
            } else if (outIndex >= 0) {
                val buffer = codec.getOutputBuffer(outIndex)!!.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val chunk = ShortArray(buffer.remaining()).also { buffer.get(it) }
                pcm.add(chunk)
                codec.releaseOutputBuffer(outIndex, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        codec.stop(); codec.release(); extractor.release()
        return pcm.build()
    }

    /** Averages channels and resamples linearly to 16 kHz. */
    fun toMono16k(interleaved: ShortArray, channels: Int, rate: Int): FloatArray =
        Mono16k(channels, rate, 0L).apply { add(interleaved) }.build()

    /**
     * Averages channels and resamples linearly to 16 kHz, one decoder chunk at a time.
     * [durationUs] (0 if unknown) sizes the output up front.
     */
    private class Mono16k(private val channels: Int, private val rate: Int, durationUs: Long) {
        private var out = FloatArray(((durationUs * SAMPLE_RATE / 1_000_000) + SAMPLE_RATE).toInt())
        private var size = 0
        private var inCount = 0L // mono input samples seen
        private var last = 0f // input sample inCount - 1

        fun add(chunk: ShortArray) {
            val frames = chunk.size / channels
            fun mono(f: Long): Float = (0 until channels).sumOf { c -> chunk[(f * channels).toInt() + c].toInt() } / (channels * 32768f)
            while (true) {
                val pos = size.toDouble() * rate / SAMPLE_RATE
                val a = pos.toLong()
                if (a + 1 >= inCount + frames) break // needs a sample from the next chunk
                val va = if (a < inCount) last else mono(a - inCount)
                val t = (pos - a).toFloat()
                append(va * (1 - t) + mono(a + 1 - inCount) * t)
            }
            if (frames > 0) last = mono(frames - 1L)
            inCount += frames
        }

        fun build(): FloatArray {
            val total = (inCount * SAMPLE_RATE / rate).toInt()
            while (size < total) append(last)
            return out.copyOf(size)
        }

        private fun append(v: Float) {
            if (size == out.size) out = out.copyOf(out.size * 2 + SAMPLE_RATE)
            out[size++] = v
        }
    }
}
