package com.openmemo.glasses.ai

import android.util.Log
import com.openmemo.glasses.data.SecretStore
import com.openmemo.glasses.data.SpeechProvider
import com.openmemo.glasses.service.RecordingKind
import com.openmemo.glasses.service.RecordingManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Turns each day's transcript into notes of what is worth keeping, with OpenAI and the user's key: every newly
 * transcribed block is judged as it comes in. A day without notes yet (older days, or before a key was added)
 * is judged block by block from its whole transcript. Without a key nothing happens and the raw text stays.
 */
class DayNotes(private val recordings: RecordingManager, private val secrets: SecretStore) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<Pair<String, String>>(Channel.UNLIMITED) // day id, transcript block
    /** The day's notes changed (start of that day). */
    var onNotesChanged: ((dayStartMs: Long) -> Unit)? = null

    /** Blocks already judged (a whole-day pass may include blocks that are also queued on their own). */
    private val judged = mutableSetOf<String>()

    init {
        scope.launch { for ((id, block) in queue) process(id, block) }
    }

    /** A Memo Memory block ("[HH:mm] text") was added to [dayId]'s transcript. */
    fun onBlock(dayId: String, block: String) {
        queue.trySend(dayId to block)
    }

    /** Makes notes for the days that have a transcript but no notes yet. */
    fun backfill() {
        recordings.recordings.value.filter { it.kind == RecordingKind.ALL_DAY && it.notes == null && it.transcript != null }
            .forEach { queue.trySend(it.id to "") }
    }

    private suspend fun process(dayId: String, block: String) {
        val key = secrets.speechApiKey(SpeechProvider.OPENAI)
        if (key.isEmpty()) return
        val day = recordings.recordings.value.firstOrNull { it.id == dayId } ?: return
        if (day.notes != null) {
            if (block.isNotBlank() && block !in judged) {
                val dayStart = com.openmemo.glasses.service.DayTimeline.startOfDay(day.startedAtMs)
                recordings.appendNotes(dayId, extract(key, block, dayId, dayStart) ?: return)
                judged += block
                onNotesChanged?.invoke(dayStart)
            }
            return
        }
        // First notes for this day: go through its whole transcript (it already holds [block]).
        val blocks = day.transcript.orEmpty().split("\n\n").filter { it.isNotBlank() }
        val dayStart = com.openmemo.glasses.service.DayTimeline.startOfDay(day.startedAtMs)
        val lines = blocks.map { extract(key, it, dayId, dayStart) ?: return } // a failure leaves the day for the next try
        judged += blocks
        recordings.setNotes(dayId, lines.flatten().sortedBy { it.take(10) }.joinToString("\n"))
        Log.i(TAG, "$dayId: ${lines.sumOf { it.size }} notes from ${blocks.size} blocks")
        onNotesChanged?.invoke(dayStart)
    }

    /** Null when OpenAI couldn't be reached after a few tries. */
    private suspend fun extract(key: String, block: String, dayId: String, dayStart: Long): List<String>? {
        // The phone played music, a podcast or a video meanwhile: the glasses heard it too.
        val start = com.openmemo.glasses.service.DayTimeline.timeOf(dayStart, block.removePrefix("["))
        val media = start?.let { recordings.mediaPercent(dayId, it, it + 10 * 60_000L) } ?: 0
        val input = if (media >= MEDIA_HINT_PERCENT) "(The phone was playing music, a podcast or a video for about $media% " +
            "of this excerpt and the glasses heard it: ignore song lyrics and anything said in that media; keep only " +
            "the user's own conversations.)\n$block" else block
        repeat(3) { attempt ->
            try {
                return DayAssistant.extractNotes(key, input)
            } catch (e: IOException) {
                Log.w(TAG, "notes failed (try ${attempt + 1}): ${e.message}")
                delay(30_000L)
            }
        }
        return null
    }

    private companion object {
        const val TAG = "OpenMemoNotes"
        const val MEDIA_HINT_PERCENT = 20
    }
}
