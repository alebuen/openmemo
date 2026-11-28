package com.openmemo.glasses.ai

import android.annotation.SuppressLint
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import android.speech.RecognizerIntent
import android.util.Log
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Feeds 16 kHz mono 16-bit PCM to SpeechRecognizer through a pipe (RecognizerIntent.EXTRA_AUDIO_SOURCE,
 * Android 13+). Without it, Google's recognizer records from the phone's built-in mic even when the
 * glasses' Bluetooth mic is the communication device.
 */
class RecognizerAudioFeed private constructor(
    private val readSide: ParcelFileDescriptor,
    private val stopped: AtomicBoolean
) {
    fun addTo(intent: Intent) {
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readSide)
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)
    }

    fun close() {
        stopped.set(true)
        runCatching { readSide.close() }
    }

    companion object {
        private const val TAG = "OpenMemoAudioFeed"
        const val SAMPLE_RATE = 16_000
        private const val BYTES_PER_20MS = SAMPLE_RATE * 2 / 50

        /** Records from the current communication device (the glasses' SCO mic once routed). */
        @SuppressLint("MissingPermission") // RECORD_AUDIO is granted before any voice turn starts
        fun fromGlassesMic(): RecognizerAudioFeed? {
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 4
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                Log.w(TAG, "AudioRecord not initialized; using the recognizer's own mic")
                rec.release()
                return null
            }
            val (read, write) = ParcelFileDescriptor.createPipe()
            val stopped = AtomicBoolean(false)
            rec.startRecording()
            thread(name = "glasses-mic-feed") {
                val buf = ByteArray(minBuf)
                ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                    try {
                        while (!stopped.get()) {
                            val n = rec.read(buf, 0, buf.size)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                    } catch (e: IOException) {
                        // The recognizer closed its end (turn over).
                    }
                }
                rec.stop()
                rec.release()
            }
            return RecognizerAudioFeed(read, stopped)
        }

        /** Plays [pcm] in real time followed by a second of silence (debug: recognize a known clip). */
        fun fromPcm(pcm: ByteArray): RecognizerAudioFeed {
            val (read, write) = ParcelFileDescriptor.createPipe()
            val stopped = AtomicBoolean(false)
            thread(name = "pcm-feed") {
                ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                    try {
                        (pcm + ByteArray(SAMPLE_RATE * 2)).asList().chunked(BYTES_PER_20MS).forEach { chunk ->
                            if (stopped.get()) return@use
                            out.write(chunk.toByteArray())
                            Thread.sleep(20)
                        }
                    } catch (e: IOException) {
                        // The recognizer closed its end.
                    }
                }
            }
            return RecognizerAudioFeed(read, stopped)
        }
    }
}
