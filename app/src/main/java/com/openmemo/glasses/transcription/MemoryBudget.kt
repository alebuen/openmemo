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
    /** Estimated price of one hour of a call or meeting on the better model, which also thinks. */
    const val PRECISE_USD_PER_HOUR = 0.40
    const val CAP_USD = 9.0
    /** A part with less speech than this (about 12 s in 10 min) is not sent. */
    const val MIN_SPEECH_SHARE = 0.02f

    @Volatile var file: File? = null

    private fun month() = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())

    private fun saved(): JSONObject? = file?.let { f ->
        runCatching { JSONObject(f.readText()) }.getOrNull()?.takeIf { it.optString("month") == month() }
    }

    @Synchronized
    fun secondsThisMonth(): Long = saved()?.optLong("seconds") ?: 0L

    /** Estimated spend this month: all-day parts, calls and meetings. */
    @Synchronized
    fun spentUsd(): Double = saved()?.let { it.optDouble("usd", it.optLong("seconds") / 3600.0 * USD_PER_HOUR) } ?: 0.0

    /** [precise]: the audio went to the better, dearer model. */
    @Synchronized
    fun add(seconds: Long, precise: Boolean = false) {
        val f = file ?: return
        val usd = spentUsd() + seconds / 3600.0 * (if (precise) PRECISE_USD_PER_HOUR else USD_PER_HOUR)
        val total = secondsThisMonth() + seconds
        runCatching { f.writeText(JSONObject().put("month", month()).put("seconds", total).put("usd", usd).toString()) }
    }

    fun overCap(): Boolean = spentUsd() >= CAP_USD

    /** Share (0..1) of 30 ms frames ([rms] = their loudness) clearly louder than the part's own background noise. */
    fun speechShare(rms: FloatArray): Float {
        if (rms.size < 10) return 1f
        val floor = rms.sortedArray()[rms.size / 10]
        val threshold = maxOf(floor * 3f, 0.004f)
        return rms.count { it > threshold }.toFloat() / rms.size
    }
}
