package com.openmemo.glasses.transcription

import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps Memo Memory inside a monthly budget: counts the audio sent to the cloud this month and
 * tells quiet recording parts (nothing worth sending) from parts with speech.
 */
object MemoryBudget {
    /** Estimated price of one hour of audio on Gemini Flash-Lite (audio in + text out). */
    const val USD_PER_HOUR = 0.08
    const val CAP_USD = 9.0
    /** A part with less speech than this (about 12 s in 10 min) is not sent. */
    const val MIN_SPEECH_SHARE = 0.02f

    @Volatile var file: File? = null

    private fun month() = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())

    @Synchronized
    fun secondsThisMonth(): Long {
        val f = file ?: return 0L
        return runCatching {
            val o = JSONObject(f.readText())
            if (o.optString("month") == month()) o.optLong("seconds") else 0L
        }.getOrDefault(0L)
    }

    @Synchronized
    fun add(seconds: Long) {
        val f = file ?: return
        val total = secondsThisMonth() + seconds
        runCatching { f.writeText(JSONObject().put("month", month()).put("seconds", total).toString()) }
    }

    fun spentUsd(): Double = secondsThisMonth() / 3600.0 * USD_PER_HOUR

    fun overCap(): Boolean = spentUsd() >= CAP_USD

    /** Share (0..1) of 30 ms frames clearly louder than the part's own background noise. */
    fun speechShare(samples: FloatArray, rate: Int = 16_000): Float {
        val frame = rate * 30 / 1000
        val frames = samples.size / frame
        if (frames < 10) return 1f
        val rms = FloatArray(frames)
        for (i in 0 until frames) {
            var sum = 0.0
            val from = i * frame
            for (k in from until from + frame) sum += samples[k] * samples[k]
            rms[i] = Math.sqrt(sum / frame).toFloat()
        }
        val floor = rms.sortedArray()[frames / 10]
        val threshold = maxOf(floor * 3f, 0.004f)
        return rms.count { it > threshold }.toFloat() / frames
    }
}
