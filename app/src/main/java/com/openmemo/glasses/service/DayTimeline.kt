package com.openmemo.glasses.service

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * One moment of the day: a calendar meeting, a recorded conversation, or one the user added. Its notes are
 * the day's AI notes in its time range. [suggestedPeople] come from the calendar invite.
 */
data class Moment(
    val id: String,
    val startMs: Long,
    val endMs: Long,
    val title: String,
    val people: List<String> = emptyList(),
    val suggestedPeople: List<String> = emptyList(),
    val details: String = "",
    /** true = important, false = not important, null = not marked. */
    val important: Boolean? = null,
    val source: Source
) {
    enum class Source { CALENDAR, RECORDING, MANUAL }
}

/**
 * The My day timeline: built from the day's calendar events and recorded transcript blocks, merged with what
 * the user edited (stored as timeline.json in the day's folder, next to notes.md, for a later storage sync).
 */
class DayTimeline(private val context: Context, private val recordings: RecordingManager) {

    /** The day's moments in time order. Blocks not inside a meeting are grouped into conversations. */
    fun moments(dayStartMs: Long): List<Moment> {
        val dayEnd = dayStartMs + DAY_MS
        val saved = load(dayStartMs).associateBy { it.id }.toMutableMap()
        // Blocks like "working 08:00–17:00" aren't moments; they would swallow the day's conversations.
        val events = runCatching { DayCalendar.events(context, dayStartMs, dayEnd) }.getOrDefault(emptyList())
            .filter { it.endMs - it.startMs <= MAX_EVENT_MS }
        for (e in events) {
            val old = saved[e.key]
            saved[e.key] = old?.copy(startMs = e.startMs, endMs = e.endMs, suggestedPeople = e.people)
                ?: Moment(e.key, e.startMs, e.endMs, e.title, suggestedPeople = e.people, source = Moment.Source.CALENDAR)
        }
        val covered = saved.values.filter { it.source != Moment.Source.RECORDING }
        for ((start, end) in conversations(blockStarts(dayStartMs), covered)) {
            val id = "rec-$start"
            val old = saved[id]
            saved[id] = old?.copy(endMs = maxOf(old.endMs, end)) ?: Moment(id, start, end, "Conversation", source = Moment.Source.RECORDING)
        }
        // A calendar event without any recording during it stays only if the user touched it.
        val starts = blockStarts(dayStartMs)
        return saved.values.filter { m ->
            m.source != Moment.Source.CALENDAR || m.edited() || starts.any { it in m.startMs - SLACK_MS until m.endMs } || m.endMs > System.currentTimeMillis()
        }.sortedBy { it.startMs }
    }

    /** Each moment's AI notes: a note goes to the shortest moment its time falls in (a talk inside a long meeting). */
    fun notesByMoment(moments: List<Moment>, dayStartMs: Long): Map<String, List<String>> =
        dayNotes(dayStartMs).mapNotNull { (t, line) ->
            moments.filter { t in it.startMs - SLACK_MS until it.endMs }.minByOrNull { it.endMs - it.startMs }?.let { it.id to line }
        }.groupBy({ it.first }, { it.second })

    /** Replaces the day's notes in a moment's time range with [lines] (rewritten with the user's context). */
    fun replaceNotes(moment: Moment, dayStartMs: Long, lines: List<String>) {
        val keep = dayNotes(dayStartMs).filter { (t, _) -> t !in moment.startMs - SLACK_MS until moment.endMs }.map { it.second }
        recordings.setNotes(dayId(dayStartMs), (keep + lines).sortedBy { it.take(10) }.joinToString("\n"))
    }

    /** The transcript blocks ("[HH:mm] …") recorded during a moment. */
    fun blocksOf(moment: Moment, dayStartMs: Long): List<String> =
        transcript(dayStartMs).filter { (t, _) -> t in moment.startMs - SLACK_MS until moment.endMs }.map { it.second }

    @Synchronized
    fun save(dayStartMs: Long, moment: Moment) {
        val others = load(dayStartMs).filter { it.id != moment.id }
        write(dayStartMs, others + moment)
    }

    @Synchronized
    fun delete(dayStartMs: Long, momentId: String) = write(dayStartMs, load(dayStartMs).filter { it.id != momentId })

    /** The day as text for the AI: each moment with its people, the user's details and importance. */
    fun contextText(dayStartMs: Long): String = moments(dayStartMs).joinToString("\n") { m ->
        buildString {
            append("${hm(m.startMs)}–${hm(m.endMs)} ${m.title}")
            if (m.people.isNotEmpty()) append(" · with ${m.people.joinToString()}")
            when (m.important) { true -> append(" · IMPORTANT"); false -> append(" · not important"); null -> Unit }
            if (m.details.isNotBlank()) append(" · user's details: ${m.details}")
        }
    }

    // --- day data ----------------------------------------------------------------------------------

    private fun dayMeta(dayStartMs: Long) = recordings.recordings.value.firstOrNull { it.id == dayId(dayStartMs) }

    private fun transcript(dayStartMs: Long): List<Pair<Long, String>> =
        dayMeta(dayStartMs)?.transcript.orEmpty().split("\n\n").filter { it.isNotBlank() }
            .mapNotNull { block -> timeOf(dayStartMs, block.removePrefix("["))?.let { it to block } }

    private fun dayNotes(dayStartMs: Long): List<Pair<Long, String>> =
        dayMeta(dayStartMs)?.notes.orEmpty().lines().filter { it.isNotBlank() }
            .mapNotNull { line -> timeOf(dayStartMs, line.removePrefix("- ["))?.let { it to line } }

    /** Start times of the recorded blocks; from the notes too, once the raw transcript is gone. */
    private fun blockStarts(dayStartMs: Long): List<Long> =
        (transcript(dayStartMs).map { it.first } + dayNotes(dayStartMs).map { it.first }).distinct().sorted()

    /** Groups block starts outside [covered] moments into conversations (a gap over 15 min starts a new one). */
    private fun conversations(starts: List<Long>, covered: List<Moment>): List<Pair<Long, Long>> {
        val free = starts.filter { t -> covered.none { t in it.startMs - SLACK_MS until it.endMs } }
        val groups = mutableListOf<Pair<Long, Long>>()
        for (t in free) {
            val last = groups.lastOrNull()
            if (last != null && t - last.second <= GAP_MS) groups[groups.lastIndex] = last.first to t + PART_MS
            else groups += t to t + PART_MS
        }
        return groups
    }

    // --- storage -----------------------------------------------------------------------------------

    private fun file(dayStartMs: Long) = File(recordings.dirOf(dayId(dayStartMs)).apply { mkdirs() }, "timeline.json")

    private fun load(dayStartMs: Long): List<Moment> {
        val f = file(dayStartMs)
        if (!f.exists()) return emptyList()
        val arr = JSONArray(f.readText())
        return (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }
    }

    private fun write(dayStartMs: Long, moments: List<Moment>) =
        file(dayStartMs).writeText(JSONArray(moments.sortedBy { it.startMs }.map(::toJson)).toString(1))

    private fun toJson(m: Moment) = JSONObject()
        .put("id", m.id).put("startMs", m.startMs).put("endMs", m.endMs).put("title", m.title)
        .put("people", JSONArray(m.people)).put("suggestedPeople", JSONArray(m.suggestedPeople))
        .put("details", m.details).put("important", m.important ?: JSONObject.NULL).put("source", m.source.name)

    private fun fromJson(o: JSONObject) = Moment(
        id = o.getString("id"), startMs = o.getLong("startMs"), endMs = o.getLong("endMs"), title = o.getString("title"),
        people = o.getJSONArray("people").strings(), suggestedPeople = o.getJSONArray("suggestedPeople").strings(),
        details = o.getString("details"), important = if (o.isNull("important")) null else o.getBoolean("important"),
        source = Moment.Source.valueOf(o.getString("source"))
    )

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }

    private fun Moment.edited() = people.isNotEmpty() || details.isNotBlank() || important != null

    companion object {
        private const val DAY_MS = 24 * 3600_000L
        private const val PART_MS = 10 * 60_000L
        private const val GAP_MS = 15 * 60_000L
        /** A part that starts a few minutes before a meeting belongs to it. */
        private const val SLACK_MS = 5 * 60_000L
        /** Longer calendar events (working hours, trips) are not moments of the day. */
        private const val MAX_EVENT_MS = 3 * 3600_000L

        fun dayId(dayStartMs: Long) = "allday-" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(dayStartMs))

        fun startOfDay(timeMs: Long): Long = Calendar.getInstance().apply {
            timeInMillis = timeMs
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        fun hm(timeMs: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timeMs))

        /** "HH:mm…" at the start of [text] as a time on that day, or null. */
        fun timeOf(dayStartMs: Long, text: String): Long? {
            val m = Regex("^(\\d{2}):(\\d{2})").find(text) ?: return null
            return dayStartMs + (m.groupValues[1].toLong() * 60 + m.groupValues[2].toLong()) * 60_000L
        }
    }
}
