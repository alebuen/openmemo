package com.openmemo.glasses.ai

import android.util.Log
import com.openmemo.glasses.data.DebugLog
import com.openmemo.glasses.data.SecretStore
import com.openmemo.glasses.service.DayTimeline
import com.openmemo.glasses.service.RecordingKind
import com.openmemo.glasses.service.RecordingManager
import com.openmemo.glasses.service.RecordingMeta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Turns each day's transcript into notes of what is worth keeping, with the user's AI key: every newly
 * transcribed block is judged as it comes in. A day without notes yet (older days, or before a key was added)
 * is judged block by block from its whole transcript. Without a key nothing happens and the raw text stays.
 *
 * Which blocks were judged is kept on disk (noted.txt in the day's folder), and [sweep] goes back every few
 * minutes for those that were not, so an AI service that is down for a while costs time, not notes.
 */
class DayNotes(private val recordings: RecordingManager, private val secrets: SecretStore) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<Pair<String, String>>(Channel.UNLIMITED) // day id, transcript block ("" = whole day)
    private val waiting = AtomicInteger(0)
    /** The day's notes changed (start of that day). */
    var onNotesChanged: ((dayStartMs: Long) -> Unit)? = null

    /** Nothing queued or running. */
    fun idle() = waiting.get() == 0

    init {
        scope.launch {
            for ((id, block) in queue) {
                runCatching { process(id, block) }.onFailure { Log.w(TAG, "notes step failed: ${it.message}") }
                waiting.decrementAndGet()
            }
        }
        scope.launch {
            while (true) {
                delay(SWEEP_MS)
                runCatching { sweep() }
            }
        }
    }

    private fun put(dayId: String, block: String) {
        waiting.incrementAndGet()
        queue.trySend(dayId to block)
    }

    /** A Memo Memory block ("[HH:mm] text") was added to [dayId]'s transcript. */
    fun onBlock(dayId: String, block: String) = put(dayId, block)

    private fun days() = recordings.recordings.value.filter { it.kind == RecordingKind.ALL_DAY && it.transcript != null }

    /** At start: makes notes for the days that have a transcript but no notes yet. */
    fun backfill() {
        days().forEach { day ->
            // Days noted by an older version have no list of judged blocks: take them as done.
            if (day.notes != null && !notedFile(day.id).exists()) runCatching { markJudged(day.id, blocksOf(day)) }
            if (day.notes == null) put(day.id, "")
        }
        sweep()
    }

    /** Queues what the last days still have without notes (a request that failed before). */
    fun sweep() {
        if (!idle()) return
        val since = System.currentTimeMillis() - SWEEP_DAYS * 24 * 3600_000L
        days().filter { it.startedAtMs >= since }.forEach { day ->
            if (day.notes == null) put(day.id, "")
            else {
                val done = judged(day.id)
                blocksOf(day).filter { keyOf(it) !in done }.forEach { put(day.id, it) }
            }
        }
    }

    private fun blocksOf(day: RecordingMeta) = day.transcript.orEmpty().split("\n\n").filter { it.isNotBlank() }
    private fun notedFile(dayId: String) = File(recordings.dirOf(dayId), "noted.txt")
    private fun keyOf(block: String) = block.trim().let { it.take(7) + it.hashCode().toString(16) }
    private fun judged(dayId: String): Set<String> =
        notedFile(dayId).takeIf { it.exists() }?.readLines()?.toSet().orEmpty()

    /** A block with blank lines inside comes back from the transcript in pieces: mark those too. */
    private fun markJudged(dayId: String, blocks: List<String>) {
        val keys = blocks.flatMap { b -> (b.split("\n\n").filter { it.isNotBlank() } + b).map { keyOf(it) } }.distinct()
        if (keys.isNotEmpty()) notedFile(dayId).appendText(keys.joinToString("\n", postfix = "\n"))
    }

    private suspend fun process(dayId: String, block: String) {
        val key = secrets.dayAiKey()
        if (key.isEmpty()) return
        val day = recordings.recordings.value.firstOrNull { it.id == dayId } ?: return
        val dayStart = DayTimeline.startOfDay(day.startedAtMs)
        if (day.notes != null) {
            if (block.isNotBlank() && keyOf(block) !in judged(dayId)) {
                recordings.appendNotes(dayId, extract(key, block, dayId, dayStart) ?: return)
                markJudged(dayId, listOf(block))
                onNotesChanged?.invoke(dayStart)
            }
            return
        }
        // First notes for this day: go through its whole transcript (it already holds [block]).
        val blocks = blocksOf(day)
        val lines = blocks.map { extract(key, it, dayId, dayStart) ?: return } // a failure leaves the day for the next sweep
        recordings.setNotes(dayId, lines.flatten().sortedBy { it.take(10) }.joinToString("\n"))
        markJudged(dayId, blocks)
        Log.i(TAG, "$dayId: ${lines.sumOf { it.size }} notes from ${blocks.size} blocks")
        onNotesChanged?.invoke(dayStart)
    }

    /** Null when the AI couldn't be reached after a few tries ([sweep] comes back for it). */
    private suspend fun extract(key: String, block: String, dayId: String, dayStart: Long): List<String>? {
        // The phone played music, a podcast or a video meanwhile: the glasses heard it too.
        val start = DayTimeline.timeOf(dayStart, block.removePrefix("["))
        val media = start?.let { recordings.mediaPercent(dayId, it, it + 10 * 60_000L) } ?: 0
        val input = if (media >= MEDIA_HINT_PERCENT) "(The phone was playing music, a podcast or a video for about $media% " +
            "of this excerpt and the glasses heard it: ignore song lyrics and anything said in that media; keep only " +
            "the user's own conversations.)\n$block" else block
        var why = ""
        repeat(3) { attempt ->
            try {
                return DayAssistant.extractNotes(key, input)
            } catch (e: IOException) {
                why = e.message.orEmpty()
                Log.w(TAG, "notes failed (try ${attempt + 1}): $why")
                delay(30_000L)
            }
        }
        DebugLog.line("APP", "Notes for ${block.take(7)} failed (${why.take(120)}); trying again later")
        return null
    }

    private companion object {
        const val TAG = "OpenMemoNotes"
        const val MEDIA_HINT_PERCENT = 20
        const val SWEEP_MS = 10 * 60_000L
        const val SWEEP_DAYS = 3
    }
}
