package com.openmemo.glasses.ai

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Records one spoken command from the current communication device (the glasses' SCO mic once routed)
 * and stops on its own after a pause that follows speech.
 */
object GlassesMicRecorder {
    const val SAMPLE_RATE = 16_000
    /** Below this for a whole clip, nobody spoke. */
    const val QUIET_RMS = 250.0

    /** Blocking; returns 16 kHz mono PCM16, or an empty array when nothing could be recorded. */
    @SuppressLint("MissingPermission") // RECORD_AUDIO is granted before any voice turn starts
    fun recordUtterance(cancelled: AtomicBoolean): ByteArray {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 4)
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return ByteArray(0)
        }
        val out = ByteArrayOutputStream()
        val detector = EndOfSpeechDetector()
        val frame = ByteArray(FRAME_BYTES)
        rec.startRecording()
        try {
            while (!cancelled.get()) {
                val n = rec.read(frame, 0, frame.size)
                if (n <= 0) break
                out.write(frame, 0, n)
                if (detector.onFrame(rms(frame, n))) break
            }
        } finally {
            rec.stop()
            rec.release()
        }
        // Only a clip that is silent throughout is dropped; quiet speech still goes to the speech service.
        return if (detector.heardSpeech || detector.loudest >= QUIET_RMS) out.toByteArray() else ByteArray(0)
    }

    /** Wraps PCM16 mono in a WAV header. */
    fun toWav(pcm: ByteArray): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + pcm.size); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(SAMPLE_RATE); putInt(SAMPLE_RATE * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(pcm.size)
        }
        return header.array() + pcm
    }

    fun rms(frame: ByteArray, length: Int): Double {
        var sum = 0.0
        var i = 0
        while (i + 1 < length) {
            val sample = (frame[i].toInt() and 0xFF) or (frame[i + 1].toInt() shl 8)
            sum += sample.toDouble() * sample
            i += 2
        }
        return sqrt(sum / (length / 2).coerceAtLeast(1))
    }

    private const val FRAME_BYTES = SAMPLE_RATE * 2 / 50 // 20 ms
}

/**
 * Decides when a spoken command is over, one 20 ms frame at a time: after [silenceAfterSpeechMs] of quiet
 * that follows speech, after [noSpeechMs] with no speech at all, or at [maxMs].
 */
class EndOfSpeechDetector(
    private val speechRms: Double = 700.0,
    private val silenceAfterSpeechMs: Int = 1_200,
    private val noSpeechMs: Int = 5_000,
    private val maxMs: Int = 10_000,
    private val frameMs: Int = 20
) {
    private var elapsed = 0
    var heardSpeech = false
        private set
    /** The loudest frame so far. */
    var loudest = 0.0
        private set
    private var quietFor = 0

    /** Returns true when recording should stop. */
    fun onFrame(rms: Double): Boolean {
        elapsed += frameMs
        if (rms > loudest) loudest = rms
        if (rms >= speechRms) {
            heardSpeech = true
            quietFor = 0
        } else {
            quietFor += frameMs
        }
        return elapsed >= maxMs ||
            (heardSpeech && quietFor >= silenceAfterSpeechMs) ||
            (!heardSpeech && elapsed >= noSpeechMs)
    }
}
