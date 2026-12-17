package com.openmemo.glasses.ai

import android.util.Log
import com.openmemo.glasses.data.SecretStore
import com.openmemo.glasses.data.SettingsStore
import com.openmemo.glasses.service.RecordingManager
import com.openmemo.glasses.service.RecordingMeta
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What is remembered about calls with one person. */
data class CallContact(
    val name: String,
    val lastCallMs: Long,
    val lastSummary: String,
    val pending: List<String>
)

/**
 * Remembers what each phone call left open, per person: after a recorded call is transcribed, the day's AI
 * (Claude, or OpenAI) writes a short summary and the list of things still pending with that person. When
 * that person calls again (or is called), the pending list is shown on the lens.
 *
 * Who a call was with comes from the phone's own call notification (its title), so a call from an unknown
 * number is filed under that number.
 */
class CallMemory(
    dataRoot: File,
    private val settingsStore: SettingsStore,
    private val secrets: SecretStore,
    private val recordings: RecordingManager
) {
    private val file = File(dataRoot, "call-memory.json")
    private val contacts = LinkedHashMap<String, CallContact>()

    /** Call notifications seen lately (name, time), newest last; used to name a recorded call. */
    private val seenCalls = ArrayDeque<Pair<String, Long>>()
    private val shownAtMs = HashMap<String, Long>()

    /** Call notifications on screen right now (their keys): a call is ringing or going on. */
    private val liveCalls = HashMap<String, Long>()

    @Synchronized
    fun callInProgress(): Boolean {
        // If Android never told us the notification went away, do not believe in a call for hours.
        val oldest = System.currentTimeMillis() - LIVE_CALL_MAX_MS
        liveCalls.values.removeAll { it < oldest }
        return liveCalls.isNotEmpty()
    }

    @Synchronized
    fun onCallNotificationRemoved(notificationKey: String) {
        liveCalls.remove(notificationKey)
    }

    init {
        runCatching {
            if (file.exists()) {
                val arr = JSONArray(file.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val pending = o.optJSONArray("pending") ?: JSONArray()
                    val c = CallContact(
                        o.getString("name"), o.optLong("lastCallMs"), o.optString("lastSummary"),
                        (0 until pending.length()).map { pending.getString(it) }
                    )
                    contacts[keyOf(c.name)] = c
                }
            }
        }.onFailure { Log.w(TAG, "could not read call memory: ${it.message}") }
    }

    @Synchronized
    fun contact(name: String): CallContact? = contacts[keyOf(name)]

    /**
     * The phone shows a call with [name] (ringing, dialing or ongoing). Returns the text to show on the
     * lens when something is pending with them and it wasn't shown in the last couple of minutes.
     */
    @Synchronized
    fun onCallNotification(name: String, notificationKey: String = "", nowMs: Long = System.currentTimeMillis()): String? {
        if (notificationKey.isNotEmpty()) liveCalls[notificationKey] = nowMs
        if (name.isBlank()) return null
        seenCalls.addLast(name to nowMs)
        while (seenCalls.size > MAX_SEEN) seenCalls.removeFirst()
        if (!settingsStore.settings.value.callNotes) return null
        val c = contacts[keyOf(name)] ?: return null
        if (c.pending.isEmpty() && c.lastSummary.isBlank()) return null
        if (nowMs - (shownAtMs[keyOf(name)] ?: 0L) < SHOW_AGAIN_AFTER_MS) return null
        shownAtMs[keyOf(name)] = nowMs
        return lensText(c)
    }

    /** Who the call recorded from [startMs] for [durationMs] was with, from the call notifications seen around it. */
    @Synchronized
    fun callerAround(startMs: Long, durationMs: Long): String? =
        seenCalls.lastOrNull { (_, at) -> at in (startMs - BEFORE_MS)..(startMs + durationMs + AFTER_MS) }?.first

    /** A recorded call has its transcript: summarize it and update what is pending with that person. Blocking. */
    fun onCallTranscribed(meta: RecordingMeta, transcript: String) {
        if (!settingsStore.settings.value.callNotes) return
        val key = secrets.dayAiKey()
        if (key.isEmpty() || transcript.isBlank() || transcript.startsWith("(no speech")) return
        val who = callerAround(meta.startedAtMs, meta.durationMs) ?: UNKNOWN
        val before = synchronized(this) { contacts[keyOf(who)]?.pending.orEmpty() }
        runCatching { DayAssistant.callNotes(key, who, before, transcript) }
            .onSuccess { notes ->
                val day = SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(meta.startedAtMs))
                recordings.setNotes(
                    meta.id,
                    "Call with $who · $day\n\n${notes.summary}" +
                        (if (notes.pending.isNotEmpty()) "\n\nPending:\n" + notes.pending.joinToString("\n") { "- $it" } else "")
                )
                if (who != UNKNOWN) synchronized(this) {
                    contacts[keyOf(who)] = CallContact(who, meta.startedAtMs, notes.summary, notes.pending)
                    save()
                }
                Log.i(TAG, "call notes saved (${notes.pending.size} pending)")
            }
            .onFailure { Log.w(TAG, "call notes failed: ${it.message}") }
    }

    /** Lines for the in-app AI: what is pending with whom ("" when nothing is). */
    /** The people called since [sinceMs], newest first (for the daily email). */
    @Synchronized
    fun callsSince(sinceMs: Long): List<CallContact> =
        contacts.values.filter { it.lastCallMs >= sinceMs }.sortedByDescending { it.lastCallMs }

    /** Lines for the glasses' call screen about [name] (or their number), empty when nothing is known. */
    @Synchronized
    fun callScreenLines(name: String, number: String): List<String> {
        val c = contacts[keyOf(name)] ?: contacts[keyOf(number)] ?: return emptyList()
        val last = if (c.lastSummary.isBlank()) emptyList() else listOf(
            SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(c.lastCallMs)) + ": " + c.lastSummary.take(160)
        )
        return last + c.pending.take(4).map { "• $it" }
    }

    @Synchronized
    fun contextText(): String {
        val open = contacts.values.filter { it.pending.isNotEmpty() || it.lastSummary.isNotBlank() }
            .sortedByDescending { it.lastCallMs }.take(MAX_CONTEXT_CONTACTS)
        if (open.isEmpty()) return ""
        val day = SimpleDateFormat("d MMM", Locale.getDefault())
        return "PHONE CALLS (notes written from the user's recorded calls):\n" + open.joinToString("\n") { c ->
            "- ${c.name}, last call ${day.format(Date(c.lastCallMs))}: ${c.lastSummary.take(240)}" +
                (if (c.pending.isNotEmpty()) " Pending: " + c.pending.joinToString("; ") else "")
        }
    }

    private fun save() {
        val arr = JSONArray()
        contacts.values.forEach { c ->
            arr.put(JSONObject().put("name", c.name).put("lastCallMs", c.lastCallMs).put("lastSummary", c.lastSummary).put("pending", JSONArray(c.pending)))
        }
        runCatching { file.writeText(arr.toString()) }.onFailure { Log.w(TAG, "could not save call memory: ${it.message}") }
    }

    companion object {
        private const val TAG = "OpenMemoCalls"
        const val UNKNOWN = "unknown caller"
        private const val MAX_SEEN = 30
        private const val LIVE_CALL_MAX_MS = 3 * 3600_000L
        private const val MAX_CONTEXT_CONTACTS = 12
        private const val BEFORE_MS = 3 * 60_000L
        private const val AFTER_MS = 60_000L
        private const val SHOW_AGAIN_AFTER_MS = 2 * 60_000L

        /** Same person whatever the spacing, case or accents of the name; a phone number keeps only its digits. */
        fun keyOf(name: String): String {
            val digits = name.filter { it.isDigit() }
            if (digits.length >= 7 && name.none { it.isLetter() }) return digits.takeLast(10)
            return java.text.Normalizer.normalize(name.lowercase(), java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{Mn}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        }

        fun lensText(c: CallContact): String {
            val last = if (c.lastSummary.isBlank()) emptyList() else listOf(
                SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(c.lastCallMs)) + ": " + c.lastSummary.take(110)
            )
            return (last + c.pending.take(3).map { "• $it" }).joinToString("\n")
        }
    }
}
