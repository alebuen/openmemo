package com.openmemo.glasses.service

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What Memo Memory really captured: one line per recorded part (when it ran, how much audio came, what the
 * glasses were doing), so the daily email can say which hours are missing and why.
 */
object DayCoverage {
    const val FILE = "coverage.txt"

    data class Stretch(val startMs: Long, val endMs: Long, val audioMs: Long, val state: String)

    fun line(s: Stretch) = "${s.startMs},${s.endMs},${s.audioMs},${s.state}"

    fun parse(text: String): List<Stretch> = text.lines().mapNotNull { l ->
        val f = l.split(',')
        if (f.size != 4) null
        else Stretch(f[0].toLongOrNull() ?: return@mapNotNull null, f[1].toLongOrNull() ?: return@mapNotNull null,
            f[2].toLongOrNull() ?: return@mapNotNull null, f[3])
    }

    /** Null when the part has a normal amount of audio. */
    fun reason(s: Stretch): String? {
        val elapsed = (s.endMs - s.startMs).coerceAtLeast(1L)
        if (s.audioMs * 100 / elapsed >= MIN_AUDIO_PERCENT) return null
        return when (s.state) {
            MemoryState.CONNECTING.name -> "lentes desconectados (apagados, sin batería o lejos)"
            MemoryState.WAITING.name -> "lentes sin usar"
            else -> "casi no llegó audio"
        }
    }

    /**
     * The stretches between [fromMs] and [toMs] without notes, at least [MIN_GAP_MS] long, as "HH:mm–HH:mm: why".
     * [waitingStarts]: start times of parts recorded but not transcribed yet.
     */
    fun gaps(stretches: List<Stretch>, waitingStarts: List<Long>, fromMs: Long, toMs: Long): List<String> {
        if (toMs <= fromMs) return emptyList()
        data class Span(val start: Long, var end: Long, val why: String?)
        val spans = ArrayList<Span>()
        fun add(start: Long, end: Long, why: String?) {
            if (end <= start) return
            val last = spans.lastOrNull()
            if (last != null && last.why == why) last.end = end else spans += Span(start, end, why)
        }
        var at = fromMs
        for (s in stretches.sortedBy { it.startMs }) {
            val start = s.startMs.coerceAtLeast(at)
            val end = s.endMs.coerceAtMost(toMs)
            if (end <= start) continue
            if (start - at > HOLE_MS) add(at, start, NOT_RECORDING)
            val waiting = waitingStarts.any { it >= s.startMs - 5_000L && it < s.endMs }
            add(start, end, if (waiting) WAITING_AUDIO else reason(s))
            at = end
        }
        if (toMs - at > HOLE_MS) add(at, toMs, NOT_RECORDING)
        val hm = SimpleDateFormat("HH:mm", Locale.US)
        return spans.filter { it.why != null && it.end - it.start >= MIN_GAP_MS }
            .map { "${hm.format(Date(it.start))}–${hm.format(Date(it.end))}: ${it.why}" }
    }

    const val NOT_RECORDING = "la app no estaba grabando"
    const val WAITING_AUDIO = "audio guardado, sin transcribir todavía (espera Wi-Fi)"
    private const val MIN_AUDIO_PERCENT = 15
    private const val HOLE_MS = 15 * 60_000L
    private const val MIN_GAP_MS = 30 * 60_000L
}
